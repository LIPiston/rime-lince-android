/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.fcitx.fcitx5.android.input.keyboard.spatial.KeyHitGeometry
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialDecisionSource
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialModel
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialProfileKey
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialSample
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialSampleStrength
import org.fcitx.fcitx5.android.input.keyboard.spatial.TouchOrigin
import java.util.ArrayDeque

internal data class SpatialCompositionContext(
    val compositionId: Long,
    val profile: SpatialProfileKey,
    val geometryEpoch: Long,
    val identity: SpatialSessionIdentity,
)

/**
 * Caller-confined ephemeral ledger, intended for the existing owner, with no engine or IO dependency.
 * Callers check current privacy permission BEFORE obtaining raw input, then pass the current identity
 * here for another fail-closed check. No pinyin strings are retained; a complete observed ASCII tap
 * sequence is required. Unsupported actions must call clear(), even if they produce no input change.
 */
internal class SpatialSampleAligner(
    private val correctionWindowMs: Long = 500,
    private val maximumPendingTouches: Int = 64,
    private val maximumInputLength: Int = 64,
) {
    private data class Tap(val origin: TouchOrigin, val geometry: KeyHitGeometry)
    private data class Deletion(val tap: Tap, val timeMs: Long)
    private val taps = ArrayDeque<Tap>()
    private var context: SpatialCompositionContext? = null
    private var deletion: Deletion? = null
    private var hadDeletion = false
    private var lastEventTimeMs: Long = -1

    init {
        require(correctionWindowMs in 1..5_000)
        require(maximumPendingTouches in 1..128 && maximumInputLength in 1..64)
    }

    val pendingTouchCount: Int get() = taps.size + if (deletion == null) 0 else 1

    fun observeTap(
        context: SpatialCompositionContext,
        origin: TouchOrigin,
        geometry: KeyHitGeometry,
        rawBefore: String,
        rawAfter: String,
        caretBefore: Int,
        caretAfter: Int,
        permit: SpatialLearningPermit,
    ): List<SpatialSample> {
        if (!authorize(context, permit)) return emptyList()
        if (!validRaw(rawBefore) || !validRaw(rawAfter) || !matchesLedger(rawBefore) ||
            rawAfter.length != rawBefore.length + 1 || !rawAfter.startsWith(rawBefore) ||
            rawAfter.lastOrNull() != origin.resolvedChar || caretBefore != rawBefore.length || caretAfter != rawAfter.length ||
            origin.geometryEpoch != context.geometryEpoch || origin.physicalKeyId != geometry.keyId ||
            !geometry.isLetter || geometry.character != origin.resolvedChar ||
            origin.baselineChar != origin.resolvedChar || origin.decisionSource != SpatialDecisionSource.BASELINE ||
            origin.touchId < 0 || origin.pointerId < 0 || origin.modelVersion < 0 ||
            !origin.rawX.isFinite() || !origin.rawY.isFinite() ||
            origin.monotonicTimeMs < 0 || origin.monotonicTimeMs <= lastEventTimeMs ||
            deletion?.tap?.origin?.touchId == origin.touchId ||
            taps.any { it.origin.touchId == origin.touchId } ||
            taps.size >= maximumPendingTouches
        ) return reject()
        val removed = deletion
        deletion = null
        lastEventTimeMs = origin.monotonicTimeMs
        val sample = if (removed != null && withinWindow(removed.timeMs, origin.monotonicTimeMs) &&
            removed.tap.origin.resolvedChar != origin.resolvedChar &&
            geometry.keyId in removed.tap.geometry.neighborIds
        ) sample(removed.tap, geometry, context) else null
        taps.addLast(Tap(origin, geometry.copy(neighborIds = geometry.neighborIds.toList())))
        return if (sample == null) emptyList() else listOf(sample)
    }

    /** True only for one handled native deletion of the final observed ASCII letter. */
    fun observeBackspace(
        context: SpatialCompositionContext,
        rawBefore: String,
        rawAfter: String,
        caretBefore: Int,
        caretAfter: Int,
        monotonicTimeMs: Long,
        engineHandled: Boolean,
        permit: SpatialLearningPermit,
        repeated: Boolean = false,
        sliding: Boolean = false,
    ): Boolean {
        if (!authorize(context, permit)) return false
        val last = taps.peekLast()
        if (!engineHandled || repeated || sliding || deletion != null || last == null ||
            !validRaw(rawBefore) || !validRaw(rawAfter) || !matchesLedger(rawBefore) ||
            rawBefore.isEmpty() || rawAfter != rawBefore.dropLast(1) ||
            caretBefore != rawBefore.length || caretAfter != rawAfter.length ||
            !withinWindow(last.origin.monotonicTimeMs, monotonicTimeMs) || monotonicTimeMs < lastEventTimeMs
        ) {
            clear()
            return false
        }
        taps.removeLast()
        deletion = Deletion(last, monotonicTimeMs)
        hadDeletion = true
        lastEventTimeMs = monotonicTimeMs
        return true
    }

    /**
     * Explicit, accepted, whole-commit substitution only. Length-changing edits have no unambiguous
     * corrected touch target, so insertion/deletion and transposition produce no positive sample.
     * Consume the ledger on every commit attempt to prevent duplicate learning or late retry.
     */
    fun alignCorrection(
        context: SpatialCompositionContext,
        raw: String,
        corrected: String,
        caret: Int,
        geometries: List<KeyHitGeometry>,
        permit: SpatialLearningPermit,
        explicitSelection: Boolean = false,
        wholeCommit: Boolean = false,
        commitAccepted: Boolean = false,
    ): List<SpatialSample> {
        if (!authorize(context, permit)) return emptyList()
        try {
            if (!explicitSelection || !wholeCommit || !commitAccepted || deletion != null ||
                !validRaw(raw) || !validRaw(corrected) || raw.isEmpty() || caret != raw.length ||
                raw.length != corrected.length || !matchesLedger(raw) || geometries.size > 512
            ) return emptyList()
            var position = -1
            for (index in raw.indices) {
                if (raw[index] == corrected[index]) continue
                if (position != -1) return emptyList()
                position = index
            }
            if (position < 0) return emptyList()
            val tap = taps.elementAt(position)
            var target: KeyHitGeometry? = null
            for (geometry in geometries) {
                if (!geometry.isLetter || geometry.character != corrected[position] ||
                    geometry.keyId !in tap.geometry.neighborIds
                ) continue
                if (target != null) return emptyList() // Duplicate physical instances are ambiguous.
                target = geometry
            }
            val result = sample(tap, target ?: return emptyList(), context) ?: return emptyList()
            return listOf(result)
        } finally {
            clear()
        }
    }

    /**
     * Emits one WEAK clean-tap sample per observed baseline letter tap of an unmodified commit.
     * Any deletion history, redirection, unobserved input or invalid residual rejects the whole commit.
     * The ledger is always consumed so repeated or late commits cannot learn twice.
     */
    fun collectCleanCommitWeakSamples(
        context: SpatialCompositionContext,
        raw: String,
        permit: SpatialLearningPermit,
    ): List<SpatialSample> {
        try {
            if (!authorize(context, permit)) return emptyList()
            if (deletion != null || hadDeletion || !validRaw(raw) || raw.isEmpty() || !matchesLedger(raw)) {
                return emptyList()
            }
            val result = ArrayList<SpatialSample>(taps.size)
            for (tap in taps) {
                val origin = tap.origin
                val geometry = tap.geometry
                if (origin.decisionSource != SpatialDecisionSource.BASELINE ||
                    origin.baselineChar != origin.resolvedChar ||
                    origin.geometryEpoch != context.geometryEpoch ||
                    origin.physicalKeyId != geometry.keyId ||
                    !geometry.isLetter
                ) return emptyList()
                val dx = (origin.rawX - geometry.centerX) / geometry.width
                val dy = (origin.rawY - geometry.centerY) / geometry.height
                if (!SpatialModel.validResidual(dx, dy)) return emptyList()
                result.add(SpatialSample(context.profile, context.geometryEpoch, geometry.keyId, geometry.keyId,
                    dx, dy, geometry.neighborIds.toList(), SpatialSampleStrength.WEAK))
            }
            return result
        } finally {
            clear()
        }
    }

    /**
     * Read-only snapshot of normalized residuals for a clean, deletion-free, all-BASELINE
     * composition matching [raw]. Never consumes or clears the ledger; any mismatch returns null.
     */
    fun baselineResiduals(
        context: SpatialCompositionContext,
        raw: String,
        permit: SpatialLearningPermit,
    ): List<TapResidual>? {
        if (!permit.matches(context.identity) || this.context != context) return null
        if (deletion != null || hadDeletion || !validRaw(raw) || raw.isEmpty() || !matchesLedger(raw)) return null
        val result = ArrayList<TapResidual>(taps.size)
        for (tap in taps) {
            val origin = tap.origin
            val geometry = tap.geometry
            if (origin.decisionSource != SpatialDecisionSource.BASELINE ||
                origin.baselineChar != origin.resolvedChar ||
                origin.geometryEpoch != context.geometryEpoch ||
                origin.physicalKeyId != geometry.keyId ||
                !geometry.isLetter
            ) return null
            val letter = geometry.character ?: return null
            if (letter != origin.resolvedChar) return null
            val dx = (origin.rawX - geometry.centerX) / geometry.width
            val dy = (origin.rawY - geometry.centerY) / geometry.height
            if (!SpatialModel.validResidual(dx, dy)) return null
            result.add(TapResidual(letter, dx, dy))
        }
        return result
    }

    fun clear() {
        taps.clear()
        deletion = null
        hadDeletion = false
        context = null
        lastEventTimeMs = -1
    }

    private fun authorize(current: SpatialCompositionContext, permit: SpatialLearningPermit): Boolean {
        if (current.compositionId < 0 || current.geometryEpoch < 0 || !permit.matches(current.identity)) {
            clear()
            return false
        }
        if (context != current) {
            clear()
            context = current
        }
        return true
    }

    private fun reject(): List<SpatialSample> {
        clear()
        return emptyList()
    }

    private fun validRaw(raw: String): Boolean = raw.length <= maximumInputLength && raw.all { it in 'a'..'z' }
    private fun matchesLedger(raw: String): Boolean =
        taps.size == raw.length && taps.withIndex().all { (index, tap) -> tap.origin.resolvedChar == raw[index] }
    private fun withinWindow(earlier: Long, later: Long): Boolean =
        earlier >= 0 && later >= earlier && later - earlier <= correctionWindowMs

    private fun sample(tap: Tap, target: KeyHitGeometry, current: SpatialCompositionContext): SpatialSample? {
        val dx = (tap.origin.rawX - target.centerX) / target.width
        val dy = (tap.origin.rawY - target.centerY) / target.height
        if (!SpatialModel.validResidual(dx, dy)) return null
        return SpatialSample(current.profile, current.geometryEpoch, tap.geometry.keyId, target.keyId,
            dx, dy, tap.geometry.neighborIds.toList(), SpatialSampleStrength.STRONG)
    }
}
