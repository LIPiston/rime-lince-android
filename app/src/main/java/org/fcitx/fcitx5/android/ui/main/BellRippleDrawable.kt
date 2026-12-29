/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import org.fcitx.fcitx5.android.utils.settingsColor
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.PI
import kotlin.math.cos

/** A softly breathing bell with two paired ripple arcs, drawn in the permission card's icon slot. */
internal class BellRippleDrawable(context: Context) : Drawable() {
    private val color = context.settingsColor(com.google.android.material.R.attr.colorOnPrimaryContainer)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = this@BellRippleDrawable.color
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bellPath = Path().apply {
        moveTo(-11f, 9f)
        cubicTo(-8.5f, 7f, -8f, 3f, -7.5f, -3f)
        cubicTo(-7f, -9f, -4f, -12f, 0f, -12f)
        cubicTo(4f, -12f, 7f, -9f, 7.5f, -3f)
        cubicTo(8f, 3f, 8.5f, 7f, 11f, 9f)
        lineTo(13f, 11f)
        lineTo(13f, 13f)
        lineTo(-13f, 13f)
        lineTo(-13f, 11f)
        close()
    }
    private val rippleBounds = RectF()
    private var animationEnabled = true
    private var frameScheduled = false
    private var drawableAlpha = 255
    private var colorFilter: ColorFilter? = null
    private val frameTask = Runnable {
        frameScheduled = false
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val bounds = bounds
        if (bounds.isEmpty) return
        val save = canvas.save()
        val side = min(bounds.width(), bounds.height()).toFloat()
        canvas.translate(bounds.exactCenterX(), bounds.exactCenterY())
        canvas.scale(side / VIEWBOX_SIZE, side / VIEWBOX_SIZE)

        val elapsed = SystemClock.uptimeMillis() % RIPPLE_PERIOD_MS
        for (layer in 0..1) {
            val phase = if (animationEnabled) {
                val shifted = elapsed.toFloat() / RIPPLE_PERIOD_MS + layer * 0.5f
                shifted - floor(shifted.toDouble()).toFloat()
            } else {
                0.5f
            }
            val radius = if (animationEnabled) 13f + phase * 9f else 16f + layer * 5f
            val alpha = if (animationEnabled) {
                (drawableAlpha * (0.5f - 0.5f * cos(phase * 2f * PI.toFloat())) * 0.52f).toInt()
            } else {
                (drawableAlpha * (if (layer == 0) 0.34f else 0.23f)).toInt()
            }
            paint.color = color
            paint.alpha = alpha
            paint.colorFilter = colorFilter
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = if (layer == 0) 1.45f else 1.25f
            rippleBounds.set(-radius, -radius, radius, radius)
            canvas.drawArc(rippleBounds, -59f, 118f, false, paint)
            canvas.drawArc(rippleBounds, 121f, 118f, false, paint)
        }

        paint.color = color
        paint.alpha = drawableAlpha
        paint.colorFilter = colorFilter
        paint.style = Paint.Style.FILL
        canvas.drawPath(bellPath, paint)
        canvas.drawCircle(0f, 15f, 2.2f, paint)
        canvas.restoreToCount(save)
        if (animationEnabled && isVisible && !frameScheduled && callback != null) {
            frameScheduled = true
            scheduleSelf(frameTask, SystemClock.uptimeMillis() + FRAME_INTERVAL_MS)
        }
    }

    fun setAnimationEnabled(enabled: Boolean) {
        if (animationEnabled == enabled) return
        animationEnabled = enabled
        if (enabled) {
            invalidateSelf()
        } else {
            unscheduleSelf(frameTask)
            frameScheduled = false
            invalidateSelf()
        }
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (visible) {
            invalidateSelf()
        } else {
            unscheduleSelf(frameTask)
            frameScheduled = false
        }
        return changed
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        this.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Drawable opacity is deprecated by Android", ReplaceWith("PixelFormat.TRANSLUCENT"))
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    private companion object {
        const val VIEWBOX_SIZE = 52f
        const val RIPPLE_PERIOD_MS = 2_600L
        const val FRAME_INTERVAL_MS = 16L
    }
}
