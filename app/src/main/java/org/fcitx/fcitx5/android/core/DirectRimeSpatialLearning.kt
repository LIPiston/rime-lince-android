/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.input.keyboard.spatial.KeyHitGeometry
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialModel
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialProfileKey
import org.fcitx.fcitx5.android.input.keyboard.spatial.TouchOrigin
import timber.log.Timber

/**
 * Owner-confined evidence and aggregates; no native binding, snapshot or independent privacy gate.
 * The owner supplies its live permit for every operation, including immediately before aggregate IO.
 * Lifecycle invalidation may synchronously erase the small ledger/publication from another thread.
 */
internal class DirectRimeSpatialLearning(
    private val ownerScope: CoroutineScope,
    private val currentPermit: () -> SpatialLearningPermit,
    private val canErase: () -> Boolean,
    private val openStore: (SpatialModel) -> Storage,
    private val saveDelayMs: Long = 500,
) {
    internal interface Storage {
        fun load(): Boolean
        fun save(permit: SpatialLearningPermit, identity: SpatialSessionIdentity): Boolean
        fun clear()
    }

    private sealed interface Work {
        data class Load(val permit: SpatialLearningPermit, val revision: Long) : Work
        data class Save(val permit: SpatialLearningPermit, val revision: Long, val model: SpatialModel) : Work
        data class Clear(val result: CompletableDeferred<Boolean>) : Work
    }
    private data class Evidence(val origin: TouchOrigin, val profile: SpatialProfileKey,
                                val geometry: KeyHitGeometry, val permit: SpatialLearningPermit)

    // This lock only protects small in-memory updates. File IO never holds it or blocks the owner.
    private val lock = Any()
    private val aligner = SpatialSampleAligner()
    private val aggregate = SpatialModel()
    private val publishedModel = MutableStateFlow(aggregate.detachedCopy())
    val model = publishedModel.asStateFlow()
    private val work = Channel<Work>(4)
    private var ioJob: Job? = null
    private var saveJob: Job? = null
    private var workRevision = 0L
    private var loadedFor: SpatialLearningPermit? = null
    private var requestedLoad: SpatialLearningPermit? = null
    private var pending: Evidence? = null
    private var composition: SpatialCompositionContext? = null
    private var compositionSerial = 0L
    private var backspaceDown = false
    private var clearResult: CompletableDeferred<Boolean>? = null
    val clearing: Boolean get() = synchronized(lock) { clearResult?.isCompleted == false }
    val pendingTouchCount: Int get() = synchronized(lock) { aligner.pendingTouchCount + if (pending == null) 0 else 1 }

    /** Revoke publication and queued evidence immediately; existing disk data is retained. */
    fun invalidate() = synchronized(lock) {
        workRevision++
        saveJob?.cancel()
        saveJob = null
        loadedFor = null
        requestedLoad = null
        clearTransientLocked()
        aggregate.clear()
        publishedModel.value = aggregate.detachedCopy()
    }

    fun needsObservation(sym: Int, up: Boolean): Boolean = synchronized(lock) {
        if (up) return@synchronized sym == 0xff08 && backspaceDown
        pending != null || (sym == 0xff08 && composition != null)
    }

    fun clearTransient() = synchronized(lock) { clearTransientLocked() }
    private fun clearTransientLocked() {
        pending = null
        composition = null
        backspaceDown = false
        aligner.clear()
        compositionSerial++
    }

    private fun authorized(permit: SpatialLearningPermit, revision: Long): Boolean =
        synchronized(lock) { revision == workRevision && !clearing && permit.allowed && currentPermit() == permit }

    /** Called only after the owner has issued a current native-checked permit. */
    fun synchronizePermission(permit: SpatialLearningPermit) = synchronized(lock) {
        if (!permit.allowed || currentPermit() != permit || clearing) return@synchronized
        if (loadedFor == permit || requestedLoad == permit) return@synchronized
        ensureIo()
        if (work.trySend(Work.Load(permit, workRevision)).isSuccess) requestedLoad = permit
    }

    fun record(origin: TouchOrigin, profile: SpatialProfileKey, geometry: KeyHitGeometry,
               permit: SpatialLearningPermit) = synchronized(lock) {
        if (!authorized(permit, workRevision) || loadedFor != permit || origin.monotonicTimeMs < 0) {
            clearTransientLocked()
            return@synchronized
        }
        // Two records without the intervening native key are ambiguous, never a batch of taps.
        if (pending != null) clearTransientLocked()
        pending = Evidence(origin, profile, geometry.copy(neighborIds = geometry.neighborIds.toList()), permit)
    }

    /** Raw ASCII and caret snapshots must be obtained by the owner AFTER its privacy check. */
    fun observeKey(sym: Int, up: Boolean, unmodified: Boolean, handled: Boolean,
                   rawBefore: String?, rawAfter: String?, caretBefore: Int, caretAfter: Int,
                   timeMs: Long, permit: SpatialLearningPermit) = synchronized(lock) {
        if (!authorized(permit, workRevision) || loadedFor != permit) {
            clearTransientLocked(); return@synchronized
        }
        if (up) {
            if (sym == 0xff08) backspaceDown = false
            return@synchronized
        }
        if (!unmodified || !handled || rawBefore == null || rawAfter == null) {
            clearTransientLocked(); return@synchronized
        }
        if (sym == 0xff08) {
            pending = null
            val context = composition ?: return@synchronized
            aligner.observeBackspace(context, rawBefore, rawAfter, caretBefore, caretAfter,
                timeMs, handled, permit, repeated = backspaceDown)
            backspaceDown = true
            return@synchronized
        }
        val tap = pending
        pending = null
        backspaceDown = false
        if (sym !in 'a'.code..'z'.code || tap == null || tap.permit != permit ||
            tap.origin.resolvedChar.code != sym || timeMs < tap.origin.monotonicTimeMs ||
            timeMs - tap.origin.monotonicTimeMs > 500
        ) {
            clearTransientLocked(); return@synchronized
        }
        val identity = permit.identity()
        val context = SpatialCompositionContext(compositionSerial, tap.profile, tap.origin.geometryEpoch, identity)
        if (composition != context) aligner.clear()
        composition = context
        val samples = aligner.observeTap(context, tap.origin, tap.geometry, rawBefore, rawAfter,
            caretBefore, caretAfter, permit)
        var changed = false
        for (sample in samples) changed = aggregate.update(sample, context.geometryEpoch) || changed
        if (changed) {
            publishedModel.value = aggregate.detachedCopy()
            scheduleSave(permit)
        }
    }

    /**
     * Ephemeral normalized residuals for the current clean BASELINE composition matching [raw].
     * Read-only and never persisted or logged; any non-baseline, deletion, revocation or mismatch
     * returns null so correction scoring falls back to static geometry.
     */
    fun currentBaselineResiduals(raw: String, permit: SpatialLearningPermit): List<TapResidual>? =
        synchronized(lock) {
            if (!authorized(permit, workRevision) || loadedFor != permit) return@synchronized null
            val context = composition ?: return@synchronized null
            aligner.baselineResiduals(context, raw, permit)
        }

    /** True only when a permitted composition holds observed baseline taps for a clean commit. */
    fun hasCleanComposition(permit: SpatialLearningPermit): Boolean = synchronized(lock) {
        authorized(permit, workRevision) && loadedFor == permit && composition != null &&
            aligner.pendingTouchCount > 0
    }

    /**
     * Raw ASCII from the owner after its privacy check; never logged. Only a whole, deletion-free,
     * baseline-tap composition yields WEAK samples; every path consumes and clears the ledger.
     */
    fun observeCleanCommit(raw: String, permit: SpatialLearningPermit) = synchronized(lock) {
        if (!authorized(permit, workRevision) || loadedFor != permit) {
            clearTransientLocked(); return@synchronized
        }
        val context = composition
        if (context == null) {
            clearTransientLocked(); return@synchronized
        }
        val samples = aligner.collectCleanCommitWeakSamples(context, raw, permit)
        var changed = false
        for (sample in samples) changed = aggregate.update(sample, context.geometryEpoch) || changed
        if (changed) {
            publishedModel.value = aggregate.detachedCopy()
            scheduleSave(permit)
        }
        clearTransientLocked()
    }

    fun clear(): CompletableDeferred<Boolean> = synchronized(lock) {
        clearResult?.takeIf { !it.isCompleted }?.let { return@synchronized it }
        invalidate()
        val result = CompletableDeferred<Boolean>()
        clearResult = result
        ensureIo()
        ownerScope.launch { work.send(Work.Clear(result)) }
        result
    }

    private fun scheduleSave(permit: SpatialLearningPermit) {
        saveJob?.cancel()
        val revision = workRevision
        saveJob = ownerScope.launch {
            delay(saveDelayMs)
            val snapshot = synchronized(lock) {
                if (authorized(permit, revision)) aggregate.detachedCopy() else null
            } ?: return@launch
            work.send(Work.Save(permit, revision, snapshot))
        }
    }

    private fun ensureIo() {
        if (ioJob != null) return
        ioJob = ownerScope.launch(Dispatchers.IO) {
            for (request in work) {
                try {
                    when (request) {
                        is Work.Load -> {
                            val detached = SpatialModel()
                            val store = synchronized(lock) {
                                if (authorized(request.permit, request.revision)) openStore(detached) else null
                            } ?: continue
                            if (!authorized(request.permit, request.revision)) continue
                            store.load()
                            ownerScope.launch {
                                synchronized(lock) {
                                    if (authorized(request.permit, request.revision)) {
                                        check(aggregate.replaceRecords(detached.records()))
                                        loadedFor = request.permit
                                        publishedModel.value = aggregate.detachedCopy()
                                    }
                                }
                            }
                        }
                        is Work.Save -> {
                            val store = synchronized(lock) {
                                if (authorized(request.permit, request.revision)) openStore(request.model) else null
                            } ?: continue
                            if (authorized(request.permit, request.revision))
                                store.save(request.permit, request.permit.identity())
                        }
                        is Work.Clear -> {
                            val allowed = canErase()
                            if (allowed) {
                                val store = openStore(SpatialModel())
                                check(canErase()) { "Spatial erasure authorization changed" }
                                store.clear()
                            }
                            request.result.complete(allowed)
                        }
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    if (request is Work.Clear) request.result.cancel(cancelled)
                    throw cancelled
                } catch (failure: Exception) {
                    // No raw input, geometry, samples or editor identity enters logs.
                    Timber.w("Spatial aggregate IO failed: %s", failure.javaClass.simpleName)
                    if (request is Work.Clear) request.result.complete(false)
                    if (request is Work.Load) ownerScope.launch {
                        synchronized(lock) { if (requestedLoad == request.permit) requestedLoad = null }
                    }
                }
            }
        }
    }
}

internal fun SpatialLearningPermit.identity() = SpatialSessionIdentity(generation, inputEpoch, policyRevision, consentToken)
