/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard.spatial

import org.fcitx.fcitx5.android.core.SpatialLearningPermit
import org.fcitx.fcitx5.android.core.SpatialSessionIdentity

/** Ephemeral action provenance only; never pass to persistence or include in diagnostic logs. */
data class TouchOrigin(
    val touchId: Long,
    val pointerId: Int,
    val monotonicTimeMs: Long,
    val rawX: Float,
    val rawY: Float,
    val geometryEpoch: Long,
    val physicalKeyId: SpatialKeyId,
    val baselineChar: Char,
    val resolvedChar: Char,
    val modelVersion: Long,
    val decisionSource: SpatialDecisionSource,
) {
    override fun toString(): String = "TouchOrigin(redacted)"
}

internal enum class SpatialTouchKind { TAP, LONG_PRESS, REPEAT, POPUP, STROKE }

/**
 * UI-thread lifecycle helper, not a MotionEvent dispatcher. The caller applies a DOWN decision and
 * preserves native View gesture behavior (including an appropriate derived receiving area). Once a
 * second pointer appears, discard evidence immediately; never retarget an already dispatched DOWN.
 */
internal class SpatialTouchController(private val resolver: SpatialHitResolver, private val model: SpatialModel) {
    private var locked: SpatialHitDecision? = null
    private var pointerId: Int = -1
    private var origin: TouchOrigin? = null
    private var profile: SpatialProfileKey? = null
    private var identity: SpatialSessionIdentity? = null
    private var blocked = false
    private var lastEventTimeMs: Long = -1

    val hasPendingOrigin: Boolean get() = origin != null
    fun lockedTarget(pointerId: Int): SpatialKeyId? = if (pointerId == this.pointerId) locked?.keyId else null

    fun onDown(
        touchId: Long,
        pointerId: Int,
        monotonicTimeMs: Long,
        rawX: Float,
        rawY: Float,
        geometryEpoch: Long,
        profile: SpatialProfileKey,
        baselineKeyId: SpatialKeyId?,
        permit: SpatialLearningPermit,
        identity: SpatialSessionIdentity,
        pointerCount: Int = 1,
        kind: SpatialTouchKind = SpatialTouchKind.TAP,
        nextValidLetterMask: Int = 0,
        priorRevision: Long = -1,
        currentRevision: Long = -1,
        allowRetarget: Boolean = true,
    ): SpatialHitDecision {
        val baseline = resolver.baseline(baselineKeyId, model.version)
        if (pointerCount != 1 || kind != SpatialTouchKind.TAP) {
            disqualify()
            return baseline
        }
        if (locked != null) {
            disqualify()
            return baseline
        }
        if (blocked || pointerCount != 1 || kind != SpatialTouchKind.TAP || !permit.matches(identity) ||
            touchId < 0 || pointerId < 0 || monotonicTimeMs < 0 || geometryEpoch < 0 ||
            !rawX.isFinite() || !rawY.isFinite()
        ) return baseline
        val geometry = resolver.geometry(baselineKeyId) ?: return baseline
        if (!geometry.isLetter || !geometry.contains(rawX, rawY)) return baseline
        val decision = if (allowRetarget) {
            resolver.resolve(profile, model, baselineKeyId, rawX, rawY,
                nextValidLetterMask, priorRevision, currentRevision)
        } else {
            baseline
        }
        val target = decision.keyId ?: return baseline
        val resolved = decision.character ?: return baseline
        locked = decision
        this.pointerId = pointerId
        this.profile = profile
        this.identity = identity
        lastEventTimeMs = monotonicTimeMs
        origin = TouchOrigin(touchId, pointerId, monotonicTimeMs, rawX, rawY, geometryEpoch,
            target, geometry.character!!, resolved, model.version, decision.decisionSource)
        return decision
    }

    /** Must also be called for POINTER_DOWN even if that event does not enter onDown. */
    fun onPointerCountChanged(pointerCount: Int) {
        if (pointerCount > 1) disqualify()
        if (pointerCount == 0) onCancel()
    }

    /** Long press, repeat, popup, stroke, slop escape or revoked permission invalidate evidence. */
    fun disqualify() {
        origin = null
        identity = null
        profile = null
        blocked = true
    }

    fun onMove(
        pointerId: Int,
        monotonicTimeMs: Long,
        geometryEpoch: Long,
        profile: SpatialProfileKey,
        permit: SpatialLearningPermit,
        identity: SpatialSessionIdentity,
        withinTapSlop: Boolean,
        pointerCount: Int = 1,
        kind: SpatialTouchKind = SpatialTouchKind.TAP,
    ) {
        val pending = origin ?: return
        if (pointerId != this.pointerId || pointerCount != 1 || kind != SpatialTouchKind.TAP ||
            !withinTapSlop || monotonicTimeMs < lastEventTimeMs ||
            pending.geometryEpoch != geometryEpoch || this.profile != profile ||
            this.identity != identity || !permit.matches(identity)
        ) disqualify() else lastEventTimeMs = monotonicTimeMs
    }

    fun onUp(
        pointerId: Int,
        monotonicTimeMs: Long,
        geometryEpoch: Long,
        profile: SpatialProfileKey,
        permit: SpatialLearningPermit,
        identity: SpatialSessionIdentity,
        withinTapSlop: Boolean = true,
        pointerCount: Int = 1,
        kind: SpatialTouchKind = SpatialTouchKind.TAP,
    ): TouchOrigin? {
        if (pointerId != this.pointerId) {
            if (pointerCount != 1) disqualify()
            return null
        }
        onMove(pointerId, monotonicTimeMs, geometryEpoch, profile, permit, identity, withinTapSlop, pointerCount, kind)
        val result = origin
        onCancel()
        return result
    }

    /** Call on editor/geometry replacement, maintenance, gesture cancellation and permission revoke. */
    fun onCancel() {
        origin = null
        locked = null
        identity = null
        profile = null
        pointerId = -1
        blocked = false
        lastEventTimeMs = -1
    }
}
