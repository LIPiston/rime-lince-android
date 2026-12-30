/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard.spatial

import android.content.res.Configuration
import android.view.View
import android.view.ViewConfiguration
import org.fcitx.fcitx5.android.core.CorrectionKeyGeometry
import org.fcitx.fcitx5.android.core.CorrectionKeyLayout
import org.fcitx.fcitx5.android.core.SpatialLearningPermit
import org.fcitx.fcitx5.android.core.SpatialSessionIdentity
import org.fcitx.fcitx5.android.input.keyboard.KeyView
import org.fcitx.fcitx5.android.input.keyboard.LayoutVariant
import java.security.MessageDigest
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class SpatialTouchRecord(
    val origin: TouchOrigin,
    val profile: SpatialProfileKey,
    val neighbors: List<SpatialKeyId>,
    val width: Float,
    val height: Float,
    val centerX: Float,
    val centerY: Float,
    val permit: SpatialLearningPermit,
)

/** UI-thread adapter for detached owner publications; all geometry comes from current actual Views. */
internal class KeyboardSpatialRuntime {
    var enabled = true
        set(value) { if (!value) cancel(); field = value }
    var model = SpatialModel()
        set(value) {
            cancel()
            field = value
            controller = resolver?.let { SpatialTouchController(it, value) }
        }
    var permit = SpatialLearningPermit.DENIED
        set(value) { if (field != value) cancel(); field = value }

    /** Last four arguments: centerX, centerY, width, height in keyboard-local coordinates. */
    var onSpatialTouch: ((TouchOrigin, SpatialProfileKey, List<SpatialKeyId>, Float, Float, Float, Float) -> Unit)? = null
    /** Static numeric geometry only; never touch coordinates or editor identity. */
    var onCorrectionLayoutChanged: ((CorrectionKeyLayout?) -> Unit)? = null
    var geometryEpoch = 0L
        private set
    val hasPendingOrigin: Boolean get() = controller?.hasPendingOrigin == true
    var profile: SpatialProfileKey? = null
        private set
    var geometries: List<KeyHitGeometry> = emptyList()
        private set

    private var views = emptyMap<SpatialKeyId, KeyView>()
    private var ids = emptyMap<KeyView, SpatialKeyId>()
    private var resolver: SpatialHitResolver? = null
    private var controller: SpatialTouchController? = null
    private var sampledTarget: KeyView? = null
    private var downX = 0f
    private var downY = 0f
    private var slop = 0f
    private var touchSequence = 0L
    private var controllerPointerId = -1

    fun invalidateGeometry() {
        geometryEpoch = if (geometryEpoch == Long.MAX_VALUE) 1 else geometryEpoch + 1
        cancel()
        resolver = null
        controller = null
        geometries = emptyList()
        views = emptyMap()
        ids = emptyMap()
        profile = null
        onCorrectionLayoutChanged?.invoke(null)
    }

    /** Current static 26-key letter geometry; null when invalidated or incomplete. */
    fun correctionLayout(): CorrectionKeyLayout? = CorrectionKeyLayout.fromGeometries(
        geometryEpoch,
        geometries.filter { it.isLetter }.map { geometry ->
            CorrectionKeyGeometry(
                geometry.character!!,
                geometry.keyId.side.ordinal,
                geometry.centerX,
                geometry.centerY,
                geometry.width,
                geometry.height,
            )
        },
    )

    /** Called after layout, never during ACTION_DOWN; duplicated split letters remain distinct. */
    fun rebuild(keyboard: View, rows: List<List<KeyView>>, variant: LayoutVariant,
        oneHandMode: SpatialOneHandMode, floating: Boolean) {
        invalidateGeometry()
        if (keyboard.width <= 0 || keyboard.height <= 0 || rows.size > 32) return
        val location = IntArray(2).also { keyboard.getLocationInWindow(it) }
        val entries = ArrayList<Pair<KeyView, KeyHitGeometry>>()
        rows.forEachIndexed { rowIndex, row ->
            if (row.size > 512) return
            val occurrences = HashMap<Char?, Int>()
            row.forEachIndexed keyLoop@ { columnIndex, key ->
                if (key.visibility != View.VISIBLE || key.width <= 0 || key.height <= 0) return@keyLoop
                key.updateBounds()
                val bounds = key.bounds
                if (bounds.isEmpty) return@keyLoop
                val letter = key.spatialLetter
                val side = if (!variant.isSplit) SpatialSide.NONE else
                    if (bounds.exactCenterX() - location[0] < keyboard.width / 2f) SpatialSide.LEFT else SpatialSide.RIGHT
                val occurrence = occurrences.getOrDefault(letter, 0)
                occurrences[letter] = occurrence + 1
                if (occurrence > 31) return@keyLoop
                val id = SpatialKeyId(rowIndex, columnIndex, side, occurrence)
                entries += key to KeyHitGeometry(id, letter, bounds.exactCenterX() - location[0],
                    bounds.exactCenterY() - location[1], bounds.width().toFloat(), bounds.height().toFloat(),
                    key.isEnabled && letter != null)
            }
        }
        if (entries.size > 512) return
        if (entries.mapNotNull { it.second.character }.toSet() != ('a'..'z').toSet()) return
        geometries = entries.map { (_, geometry) ->
            geometry.copy(neighborIds = if (!geometry.isLetter) emptyList() else entries.asSequence()
                .map { it.second }.filter { other ->
                    other.isLetter && other.keyId != geometry.keyId && other.keyId.side == geometry.keyId.side &&
                        neighboring(geometry, other) && !hasBarrier(geometry, other, entries)
                }.sortedBy { distance(geometry, it) }.take(8).map { it.keyId }.toList())
        }
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(buildString {
            geometries.forEach { append(it.keyId).append(':').append(it.character).append(':')
                append(it.centerX).append(',').append(it.centerY).append(',').append(it.width).append(',').append(it.height).append(';') }
        }.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        profile = SpatialProfileKey(
            if (keyboard.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                SpatialOrientation.LANDSCAPE else SpatialOrientation.PORTRAIT,
            if (variant.isSplit) SpatialLayoutVariant.SPLIT else SpatialLayoutVariant.DOCKED,
            oneHandMode, floating, fingerprint,
        )
        views = entries.associate { it.second.keyId to it.first }
        ids = entries.associate { it.first to it.second.keyId }
        slop = ViewConfiguration.get(keyboard.context).scaledTouchSlop.toFloat()
        resolver = SpatialHitResolver(geometries)
        controller = SpatialTouchController(resolver!!, model)
        onCorrectionLayoutChanged?.invoke(correctionLayout())
    }

    fun down(baseline: KeyView?, eventTime: Long, pointerId: Int, x: Float, y: Float, eligible: Boolean,
        allowRetarget: Boolean = true): KeyView? {
        cancel()
        if (!eligible || !enabled || !permit.matches(identity())) return baseline
        val id = ids[baseline] ?: return baseline
        val p = profile ?: return baseline
        val g = resolver?.geometry(id) ?: return baseline
        if (!g.isLetter || !g.contains(x, y)) return baseline
        touchSequence = if (touchSequence == Long.MAX_VALUE) 1 else touchSequence + 1
        val decision = controller?.onDown(touchSequence, pointerId, eventTime, x, y, geometryEpoch,
            p, id, permit, identity(), allowRetarget = allowRetarget) ?: return baseline
        val target = views[decision.keyId] ?: return baseline
        controllerPointerId = pointerId
        sampledTarget = target
        downX = x
        downY = y
        return target
    }

    fun move(pointerId: Int, time: Long, x: Float, y: Float, eligible: Boolean) {
        if (!eligible || !enabled) disqualify()
        controller?.onMove(pointerId, time, geometryEpoch, profile ?: return, permit, identity(), withinSlop(x, y))
    }

    /** Prepare before delivery; emit only from the actual UP click, never a repeat or swipe. */
    fun up(pointerId: Int, time: Long, x: Float, y: Float, eligible: Boolean): TouchOrigin? {
        if (!eligible || !enabled || sampledTarget?.spatialClickEligible != true) disqualify()
        val origin = controller?.onUp(pointerId, time, geometryEpoch, profile ?: return null,
            permit, identity(), withinSlop(x, y))
        sampledTarget = null
        return origin
    }

    fun captureRecord(origin: TouchOrigin): SpatialTouchRecord? {
        if (!enabled || !permit.matches(identity()) || origin.geometryEpoch != geometryEpoch) return null
        val p = profile ?: return null
        val g = resolver?.geometry(origin.physicalKeyId) ?: return null
        return SpatialTouchRecord(origin, p, g.neighborIds, g.width, g.height, g.centerX, g.centerY, permit)
    }

    fun emit(origin: TouchOrigin) {
        val record = captureRecord(origin) ?: return
        onSpatialTouch?.invoke(
            record.origin, record.profile, record.neighbors,
            record.centerX, record.centerY, record.width, record.height,
        )
    }

    fun disqualify() { controller?.disqualify(); sampledTarget = null }
    fun cancel() { controller?.onCancel(); sampledTarget = null; controllerPointerId = -1 }
    fun lockedTarget(): KeyView? = controller?.lockedTarget(controllerPointerId)?.let(views::get)
    private fun withinSlop(x: Float, y: Float) = abs(x - downX) <= slop && abs(y - downY) <= slop
    private fun identity() = SpatialSessionIdentity(permit.generation, permit.inputEpoch, permit.policyRevision, permit.consentToken)

    private fun neighboring(a: KeyHitGeometry, b: KeyHitGeometry): Boolean {
        val gapX = abs(a.centerX - b.centerX) - (a.width + b.width) / 2
        val gapY = abs(a.centerY - b.centerY) - (a.height + b.height) / 2
        return gapX <= 0.12f * min(a.width, b.width) && gapY <= 0.12f * min(a.height, b.height)
    }
    private fun distance(a: KeyHitGeometry, b: KeyHitGeometry): Float {
        val dx = (a.centerX - b.centerX) / max(a.width, b.width)
        val dy = (a.centerY - b.centerY) / max(a.height, b.height)
        return dx * dx + dy * dy
    }
    private fun hasBarrier(a: KeyHitGeometry, b: KeyHitGeometry, entries: List<Pair<KeyView, KeyHitGeometry>>): Boolean {
        val x = (a.centerX + b.centerX) / 2
        val y = (a.centerY + b.centerY) / 2
        return entries.any { (_, g) -> !g.isLetter && g.contains(x, y) }
    }
}
