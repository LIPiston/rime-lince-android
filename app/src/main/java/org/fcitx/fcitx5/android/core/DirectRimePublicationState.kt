/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.fcitx.directrime.Snapshot

/**
 * One coherent carrier for display caches published together. Arrays are shared with their events
 * by contract and must never be mutated after publication.
 */
data class FrontendPublicationFrame(
    val inputMethodEntry: InputMethodEntry,
    val statusAreaActions: Array<Action>,
    val clientPreedit: FormattedText,
    val inputPanel: FcitxEvent.InputPanelEvent.Data,
    val candidateEvent: FcitxEvent<*>? = null,
    val hostContextPermission: HostContextPermission = HostContextPermission(),
)

/**
 * Presentation state whose complete batches and candidate changes stay on the native owner. The
 * backend validates native results and delivers returned batches through its existing event queue.
 * Startup hints retain the lifecycle caller's volatile panel update; this class never calls native
 * or starts work. Frontend readers observe the volatile frame and candidate version; rare writers
 * serialize frame replacement without making hot immediate reads take a lock.
 */
internal class DirectRimePublicationState(
    initialEntry: InputMethodEntry,
    private val buildStatusActions: (Snapshot) -> Array<Action>,
    private val commitClock: CommitClock,
) {
    fun interface CommitClock {
        fun now(): Long
    }

    private var publishedGeneration = Long.MIN_VALUE
    val lastCandidateEvent get() = frontendFrame.candidateEvent
    private val frameLock = Any()
    private var settingsDisplayRevision = 0L

    /** Orders settings readbacks against queued status publications, independently of input versions. */
    fun nextSettingsDisplayRevision(): Long = synchronized(frameLock) { ++settingsDisplayRevision }
    @Volatile var candidateVersion = 0L
        private set
    private var beforeCorrection: Pair<CandidateActionContext, CandidateActionContext>? = null

    /** Only action 19 preserves the entire underlying Rime menu while inserting suggestions. */
    fun recordCorrectionTransition(before: CandidateActionContext, generation: Long) {
        beforeCorrection = before to CandidateActionContext(generation, candidateVersion)
    }

    fun isBeforeCorrection(context: CandidateActionContext, generation: Long): Boolean =
        beforeCorrection == (context to CandidateActionContext(generation, candidateVersion))

    fun clearCorrectionTransition() { beforeCorrection = null }
    @Volatile private var frontendFrame = FrontendPublicationFrame(
        initialEntry, emptyArray(), FormattedText.Empty, FcitxEvent.InputPanelEvent.Data(),
    )
    val inputMethodEntryCached get() = frontendFrame.inputMethodEntry
    val statusAreaActionsCached get() = frontendFrame.statusAreaActions
    val clientPreeditCached get() = frontendFrame.clientPreedit
    val inputPanelCached get() = frontendFrame.inputPanel
    val hostContextPermissionCached get() = frontendFrame.hostContextPermission

    fun publicationFrame() = frontendFrame

    fun isNewSession(generation: Long): Boolean = publishedGeneration != generation

    fun buildBatch(
        value: Snapshot,
        previous: Snapshot?,
        client: FormattedText,
        panel: FcitxEvent.InputPanelEvent.Data,
        ime: InputMethodEntry,
        pagingMode: Int,
        optionsChanged: Boolean,
        forceCandidates: Boolean = false,
        includeCommit: Boolean = true,
        candidatePermutation: IntArray? = null,
    ): List<FcitxEvent<*>> = synchronized(frameLock) {
        val newSession = isNewSession(value.generation)
        val currentFrame = frontendFrame
        val imeChanged = ime != currentFrame.inputMethodEntry
        val statusChanged = newSession || optionsChanged || imeChanged || currentFrame.statusAreaActions.isEmpty()
        val actions = if (statusChanged) buildStatusActions(value) else currentFrame.statusAreaActions
        val clientChanged = newSession || client != currentFrame.clientPreedit
        val panelChanged = newSession || panel != currentFrame.inputPanel

        val batch = mutableListOf<FcitxEvent<*>>()
        if (includeCommit && value.commit.isNotEmpty()) {
            batch += FcitxEvent.CommitStringEvent(FcitxEvent.CommitStringEvent.Data(value.commit, -1)).apply {
                commitProducedNanos = commitClock.now()
            }
        }
        if (clientChanged) batch += FcitxEvent.ClientPreeditEvent(client)
        if (panelChanged) batch += FcitxEvent.InputPanelEvent(panel)

        val candidates = DirectRimePresentation.candidates(value)
        val validPermutation = candidatePermutation?.takeIf { perm ->
            if (perm.size !in 2..candidates.size) return@takeIf false
            for (i in perm.indices) {
                val idx = perm[i]
                if (idx !in candidates.indices) return@takeIf false
                for (j in 0 until i) if (perm[j] == idx) return@takeIf false
            }
            true
        }
        val orderedCandidates = if (validPermutation != null) {
            Array(candidates.size) { displayIdx ->
                if (displayIdx < validPermutation.size) {
                    val moved = candidates[validPermutation[displayIdx]]
                    val slotLabel = candidates[displayIdx].label
                    if (moved.label == slotLabel) moved else CandidateWord(
                        slotLabel,
                        moved.text,
                        moved.comment,
                        moved.hideComment,
                    )
                } else candidates[displayIdx]
            }
        } else candidates
        val candidateEvent = DirectRimePresentation.candidateEvent(value, pagingMode, orderedCandidates)
        // The unchanged first page can still hide a changed lazy tail. Preserve invalidation for
        // handled operations and composition changes independently of visible candidate equality.
        val invalidateCandidates = newSession || value.handled || optionsChanged ||
            previous?.strokeSequence != value.strokeSequence || previous?.strokeEpoch != value.strokeEpoch ||
            previous?.strokeAvailable != value.strokeAvailable || previous?.strokeTruncated != value.strokeTruncated ||
            previous?.preedit != value.preedit || previous?.cursorBytes != value.cursorBytes ||
            candidateEvent != currentFrame.candidateEvent
        if (invalidateCandidates) candidateVersion++
        val candidateContext = CandidateActionContext(value.generation, candidateVersion)
        orderedCandidates.forEachIndexed { displayIdx, candidate ->
            if (validPermutation != null && displayIdx < validPermutation.size) {
                // Reordered page-0 items always carry their true original native global index.
                candidate.selectionTarget = CandidateSelectionTarget(candidateContext, validPermutation[displayIdx], global = true)
            } else {
                // Native snapshots always contain a local Rime page, regardless of frontend layout.
                candidate.selectionTarget = CandidateSelectionTarget(candidateContext, displayIdx, global = false)
            }
        }
        candidateEvent.candidateActionContext = candidateContext
        // A deduplicated page is still replayable even when it is absent from this batch.
        candidateEvent.inputSession = value.generation
        if (invalidateCandidates || forceCandidates) batch += candidateEvent
        if (imeChanged) batch += FcitxEvent.IMChangeEvent(ime)
        if (statusChanged) batch += FcitxEvent.StatusAreaEvent(
            FcitxEvent.StatusAreaEvent.Data(actions, ime, nextSettingsDisplayRevision()))
        batch.forEach { it.inputSession = value.generation }
        publishedGeneration = value.generation
        frontendFrame = FrontendPublicationFrame(
            ime, actions, client, panel, candidateEvent,
            HostContextPermission(value.generation, value.hostContextPolicyRevision, value.hostContextAllowed),
        )
        batch
    }

    fun clearBinding(generation: Long): List<FcitxEvent<*>> {
        clearCorrectionTransition()
        val clearedFrame = synchronized(frameLock) {
            frontendFrame = frontendFrame.copy(
                clientPreedit = FormattedText.Empty,
                inputPanel = FcitxEvent.InputPanelEvent.Data(),
                candidateEvent = null,
                hostContextPermission = HostContextPermission(generation),
            )
            candidateVersion++
            publishedGeneration = Long.MIN_VALUE
            frontendFrame
        }
        // Keep the menu and input-method entry until a new binding publishes their replacements.
        return listOf(
            FcitxEvent.ClientPreeditEvent(clearedFrame.clientPreedit),
            FcitxEvent.InputPanelEvent(clearedFrame.inputPanel),
            FcitxEvent.PagedCandidateEvent(FcitxEvent.PagedCandidateEvent.Data.Empty),
        ).onEach { it.inputSession = generation }
    }

    fun clearStatusActions() {
        synchronized(frameLock) {
            frontendFrame = frontendFrame.copy(statusAreaActions = emptyArray())
        }
    }

    /** Invalidate the permission synchronously when the editor epoch changes. */
    fun invalidateHostContext(generation: Long) {
        synchronized(frameLock) {
            frontendFrame = frontendFrame.copy(hostContextPermission = HostContextPermission(generation))
        }
    }

    fun updateT9SymbolMode(generation: Long, enabled: Boolean): List<FcitxEvent<*>> {
        if (isNewSession(generation)) return emptyList()
        val panel = synchronized(frameLock) {
            val current = frontendFrame.inputPanel
            if (current.wanxiangSymbolMode == enabled) return emptyList()
            val updated = current.copy(wanxiangSymbolMode = enabled)
            frontendFrame = frontendFrame.copy(inputPanel = updated)
            updated
        }
        return listOf(FcitxEvent.InputPanelEvent(panel).apply { inputSession = generation })
    }

    fun expireStatusHint(generation: Long): List<FcitxEvent<*>> {
        val panel = synchronized(frameLock) {
            val currentPanel = frontendFrame.inputPanel
            val updated = currentPanel.copy(auxUp = FormattedText.Empty, statusHintId = 0)
            if (updated == currentPanel) null else {
                frontendFrame = frontendFrame.copy(inputPanel = updated)
                updated
            }
        } ?: return emptyList()
        return listOf(FcitxEvent.InputPanelEvent(panel).apply { inputSession = generation })
    }

    fun showUnavailable(message: String, generation: Long): List<FcitxEvent<*>> {
        val hint = if (message.isEmpty()) FormattedText.Empty else {
            FormattedText(arrayOf(message), intArrayOf(0), message.length)
        }
        val panel = FcitxEvent.InputPanelEvent.Data(
            FormattedText.Empty, hint, FormattedText.Empty, emptyArray(),
        )
        synchronized(frameLock) {
            // On restart the hint is live even if the last composition belongs to a stopped engine.
            frontendFrame = if (isNewSession(generation)) {
                frontendFrame.copy(
                    clientPreedit = FormattedText.Empty,
                    inputPanel = panel,
                    candidateEvent = null,
                    hostContextPermission = HostContextPermission(generation),
                )
            } else {
                frontendFrame.copy(inputPanel = panel, hostContextPermission = HostContextPermission(generation))
            }
        }
        // Startup/lifecycle panels retain their existing unbound event semantics.
        return listOf(FcitxEvent.InputPanelEvent(panel))
    }
}
