/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.bar.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.annotation.ColorInt
import androidx.core.graphics.ColorUtils
import splitties.dimensions.dp

/**
 * Shared water-drop ripple hint drawn beneath editable toolbar and status-area items in edit mode.
 *
 * Plays slowly ([ACTIVE_DURATION_MS]) with a calm pause ([PAUSE_DURATION_MS]) between cycles,
 * and sleeps during the pause instead of invalidating every frame. Active (already accent-filled)
 * items expand from their outer edge with a bolder ring so the cue stays unmistakable.
 */
internal object EditHintRipple {
    const val ACTIVE_DURATION_MS = 1600L
    const val PAUSE_DURATION_MS = 1400L
    const val CYCLE_DURATION_MS = ACTIVE_DURATION_MS + PAUSE_DURATION_MS

    const val POP_SCALE = 1.14f
    const val POP_UP_DURATION_MS = 110L
    const val POP_DOWN_DURATION_MS = 170L

    private const val RING_TWO_DELAY = 0.24f
    private const val RING_TWO_DELAY_ACTIVE = 0.22f

    private const val INACTIVE_START_SCALE = 0.56f
    private const val INACTIVE_END_SCALE = 1.38f
    private const val INACTIVE_FILL_ALPHA = 0.24f
    private const val INACTIVE_STROKE_ALPHA = 0.78f
    private const val INACTIVE_RING_TWO_STROKE_ALPHA = 0.48f
    private const val INACTIVE_STROKE_WIDTH_DP = 1.8f

    private const val ACTIVE_START_SCALE = 0.94f
    private const val ACTIVE_END_SCALE = 1.50f
    private const val ACTIVE_FILL_ALPHA = 0.26f
    private const val ACTIVE_STROKE_ALPHA = 0.88f
    private const val ACTIVE_RING_TWO_STROKE_ALPHA = 0.58f
    private const val ACTIVE_STROKE_WIDTH_DP = 2.2f

    private const val STATIC_RING_SCALE = 0.96f
    private const val STATIC_RING_ALPHA = 0.42f
    private const val STATIC_ACTIVE_RING_SCALE = 1.18f
    private const val STATIC_ACTIVE_RING_ALPHA = 0.58f

    private val popInterpolator = DecelerateInterpolator()

    data class RingSample(
        val radiusScale: Float,
        val fillAlpha: Float,
        val strokeAlpha: Float,
    )

    fun isInActiveWindow(elapsedMs: Long): Boolean {
        if (elapsedMs < 0L) return false
        return (elapsedMs % CYCLE_DURATION_MS) < ACTIVE_DURATION_MS
    }

    fun nextDelayMs(elapsedMs: Long): Long {
        val phase = elapsedMs.coerceAtLeast(0L) % CYCLE_DURATION_MS
        return if (phase < ACTIVE_DURATION_MS) 0L else CYCLE_DURATION_MS - phase
    }

    fun strokeWidthDp(isActive: Boolean): Float =
        if (isActive) ACTIVE_STROKE_WIDTH_DP else INACTIVE_STROKE_WIDTH_DP

    fun sampleRings(elapsedMs: Long, isActive: Boolean = false): List<RingSample> {
        if (elapsedMs < 0L) return emptyList()
        val phase = elapsedMs % CYCLE_DURATION_MS
        if (phase >= ACTIVE_DURATION_MS) return emptyList()
        val progress = phase.toFloat() / ACTIVE_DURATION_MS.toFloat()
        val startScale = if (isActive) ACTIVE_START_SCALE else INACTIVE_START_SCALE
        val endScale = if (isActive) ACTIVE_END_SCALE else INACTIVE_END_SCALE
        val fillAlpha = if (isActive) ACTIVE_FILL_ALPHA else INACTIVE_FILL_ALPHA
        val strokeAlpha = if (isActive) ACTIVE_STROKE_ALPHA else INACTIVE_STROKE_ALPHA
        val ringTwoDelay = if (isActive) RING_TWO_DELAY_ACTIVE else RING_TWO_DELAY
        val ringTwoStrokeAlpha = if (isActive) ACTIVE_RING_TWO_STROKE_ALPHA else INACTIVE_RING_TWO_STROKE_ALPHA
        val result = ArrayList<RingSample>(2)
        sampleSingleRing(progress, startScale, endScale, fillAlpha, strokeAlpha)?.let(result::add)
        val ringTwoProgress = (progress - ringTwoDelay) / (1f - ringTwoDelay)
        if (ringTwoProgress in 0f..1f) {
            sampleSingleRing(ringTwoProgress, startScale, endScale, 0f, ringTwoStrokeAlpha)?.let(result::add)
        }
        return result
    }

    private fun sampleSingleRing(
        progress: Float,
        startScale: Float,
        endScale: Float,
        maxFillAlpha: Float,
        maxStrokeAlpha: Float,
    ): RingSample? {
        if (progress !in 0f..1f) return null
        val inv = 1f - progress
        // Smooth cubic ease-out expansion for a calm water-drop feel.
        val eased = 1f - inv * inv * inv
        val fade = inv * inv
        val scale = startScale + (endScale - startScale) * eased
        val fillAlpha = maxFillAlpha * fade
        val strokeAlpha = maxStrokeAlpha * fade
        if (fillAlpha <= 0.005f && strokeAlpha <= 0.005f) return null
        return RingSample(scale, fillAlpha, strokeAlpha)
    }

    fun staticRing(isActive: Boolean = false): RingSample = RingSample(
        radiusScale = if (isActive) STATIC_ACTIVE_RING_SCALE else STATIC_RING_SCALE,
        fillAlpha = 0f,
        strokeAlpha = if (isActive) STATIC_ACTIVE_RING_ALPHA else STATIC_RING_ALPHA,
    )

    fun playPopAnimation(view: View) {
        if (ToolButton.disableAnimation) return
        view.animate().cancel()
        view.scaleX = 1f
        view.scaleY = 1f
        view.animate()
            .scaleX(POP_SCALE)
            .scaleY(POP_SCALE)
            .setDuration(POP_UP_DURATION_MS)
            .setInterpolator(popInterpolator)
            .withEndAction {
                view.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(POP_DOWN_DURATION_MS)
                    .setInterpolator(popInterpolator)
                    .start()
            }
            .start()
    }

    fun resetPopAnimation(view: View) {
        view.animate().cancel()
        view.scaleX = 1f
        view.scaleY = 1f
    }

    class Renderer {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }

        fun draw(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            baseRadius: Float,
            @ColorInt accentColor: Int,
            strokeWidthPx: Float,
            rings: List<RingSample>,
        ) {
            if (baseRadius <= 0f || accentColor == Color.TRANSPARENT || rings.isEmpty()) return
            val baseAlpha = Color.alpha(accentColor)
            if (baseAlpha == 0) return
            strokePaint.strokeWidth = strokeWidthPx
            for (i in rings.indices) {
                val ring = rings[i]
                val radius = baseRadius * ring.radiusScale
                if (ring.fillAlpha > 0f) {
                    fillPaint.color = ColorUtils.setAlphaComponent(
                        accentColor,
                        (baseAlpha * ring.fillAlpha).toInt().coerceIn(0, 255)
                    )
                    canvas.drawCircle(cx, cy, radius, fillPaint)
                }
                if (ring.strokeAlpha > 0f) {
                    strokePaint.color = ColorUtils.setAlphaComponent(
                        accentColor,
                        (baseAlpha * ring.strokeAlpha).toInt().coerceIn(0, 255)
                    )
                    canvas.drawCircle(cx, cy, radius, strokePaint)
                }
            }
        }
    }

    class Controller(
        private val host: View,
        private val animateEnabled: () -> Boolean = { !ToolButton.disableAnimation },
        private val nowMs: () -> Long = { SystemClock.uptimeMillis() },
        private val postFrame: (Runnable) -> Unit = { host.postOnAnimation(it) },
    ) {
        private val renderer = Renderer()
        private var active = false
        private var paused = false
        private var waitingForResume = false
        private var startTimeMs = 0L

        private val ticker = object : Runnable {
            override fun run() {
                if (!active || !animateEnabled() || waitingForResume) return
                val elapsed = nowMs() - startTimeMs
                val delay = nextDelayMs(elapsed)
                if (delay <= 0L) {
                    host.invalidate()
                    postFrame(this)
                } else {
                    // Current cycle finished. Clear the last frame, then either sleep until the
                    // next cycle or stay completely paused until the drag finishes.
                    host.invalidate()
                    if (paused) {
                        waitingForResume = true
                    } else {
                        host.postDelayed(this, delay)
                    }
                }
            }
        }

        fun start(sharedStartMs: Long? = null) {
            val start = sharedStartMs ?: nowMs()
            if (active && sharedStartMs == null) return
            active = true
            paused = false
            waitingForResume = false
            startTimeMs = start
            host.removeCallbacks(ticker)
            if (animateEnabled()) {
                postFrame(ticker)
            }
            host.invalidate()
        }

        fun setPaused(paused: Boolean) {
            if (this.paused == paused) return
            this.paused = paused
            if (!active || !animateEnabled()) return
            if (paused) {
                val elapsed = nowMs() - startTimeMs
                if (nextDelayMs(elapsed) > 0L) {
                    // Already in the quiet interval: cancel the next cycle immediately.
                    host.removeCallbacks(ticker)
                    waitingForResume = true
                    host.invalidate()
                }
                // If still in the active wave, let it finish naturally; ticker will stop at the end.
            } else if (waitingForResume) {
                waitingForResume = false
                startTimeMs = nowMs()
                host.removeCallbacks(ticker)
                postFrame(ticker)
                host.invalidate()
            }
        }

        fun stop() {
            if (!active) return
            active = false
            paused = false
            waitingForResume = false
            host.removeCallbacks(ticker)
            host.invalidate()
        }

        fun isActiveFrame(): Boolean = active

        fun isWaitingForResume(): Boolean = waitingForResume

        fun currentRings(isActive: Boolean = false): List<RingSample> {
            if (!active || waitingForResume) return emptyList()
            if (!animateEnabled()) return listOf(staticRing(isActive))
            val elapsed = nowMs() - startTimeMs
            return sampleRings(elapsed, isActive)
        }

        fun drawAt(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            baseRadius: Float,
            @ColorInt accentColor: Int,
            rings: List<RingSample>,
            isActive: Boolean = false,
        ) {
            renderer.draw(
                canvas = canvas,
                cx = cx,
                cy = cy,
                baseRadius = baseRadius,
                accentColor = accentColor,
                strokeWidthPx = host.context.dp(strokeWidthDp(isActive)),
                rings = rings,
            )
        }
    }
}
