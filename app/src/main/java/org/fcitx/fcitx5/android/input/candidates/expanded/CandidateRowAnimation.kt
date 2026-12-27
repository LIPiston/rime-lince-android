/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates.expanded

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.PathInterpolator
import androidx.recyclerview.widget.RecyclerView

/**
 * A bounded visual layer lets words cross the strip/panel boundary without escaping under
 * buttons. The same precomputed path runs backwards after the panel is removed on collapse;
 * switching windows and delivering input never wait for an animation's completion.
 */
internal class CandidateRowAnimation(private val strip: RecyclerView, private val host: View) {
    private var animator: ValueAnimator? = null
    private var layer: Drawable? = null
    private var restore: () -> Unit = {}

    init {
        host.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) = cancel()
        })
        host.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            val widthChanged = (r - l) != (oldR - oldL)
            val heightChanged = (b - t) != (oldB - oldT)
            if (oldR > oldL && (widthChanged || heightChanged)) cancel()
        }
    }

    fun cancel() {
        animator?.removeAllListeners()
        animator?.removeAllUpdateListeners()
        animator?.cancel()
        animator = null
        layer?.let { host.overlay.remove(it) }
        layer = null
        restore()
        restore = {}
    }

    fun start(panel: RecyclerView, expanding: Boolean, isCurrent: () -> Boolean) {
        cancel()
        if (!host.isAttachedToWindow || strip.width <= 0 || panel.width <= 0 || !isCurrent()) return
        val hostLocation = IntArray(2).also(host::getLocationInWindow)
        fun bounds(view: View): RectF {
            val location = IntArray(2).also(view::getLocationInWindow)
            val x = (location[0] - hostLocation[0]).toFloat()
            val y = (location[1] - hostLocation[1]).toFloat()
            return RectF(x, y, x + view.width, y + view.height)
        }
        val stripBounds = bounds(strip).apply {
            left += strip.paddingLeft
            right -= strip.paddingRight
        }
        // Retained strip words stay still. Only its unused trailing space belongs to
        // the motion layer, so an entering word can never draw over a retained word.
        val stripClip = RectF(stripBounds)
        val occupied = (0 until strip.childCount).map { bounds(strip.getChildAt(it)) }
        if (strip.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            stripClip.right = minOf(stripClip.right, occupied.minOfOrNull { it.left } ?: stripClip.right)
        } else {
            stripClip.left = maxOf(stripClip.left, occupied.maxOfOrNull { it.right } ?: stripClip.left)
        }
        val panelBounds = bounds(panel).apply {
            left += panel.paddingLeft
            right -= panel.paddingRight
            top += panel.paddingTop
            bottom -= panel.paddingBottom
        }
        val children = (0 until panel.childCount).map { panel.getChildAt(it) }
            .filter { panel.getChildAdapterPosition(it) != RecyclerView.NO_POSITION && it.width > 0 && it.height > 0 }
            .sortedBy { panel.getChildAdapterPosition(it) }
        // A scrolled or not-yet-loaded page must not replay an entrance for its new holders.
        if (children.firstOrNull()?.let(panel::getChildAdapterPosition) != 0) return
        val rowTops = children.map { it.top }.distinct().take(ANIMATED_ROWS)
        val moving = children.filter { it.top in rowTops && it.bottom > panel.paddingTop && it.top < panel.height - panel.paddingBottom }
        if (moving.isEmpty()) return
        val rectangles = moving.map(::bounds)
        val rows = listOf(CandidateMotionRow(stripBounds.left, stripBounds.top, stripBounds.width())) +
            rowTops.map { top ->
                CandidateMotionRow(panelBounds.left, bounds(panel).top + top, panelBounds.width())
            }
        val rowClips = listOf(stripClip) + rowTops.map { top ->
            val child = moving.firstOrNull { it.top == top }
            val rowTop = bounds(panel).top + top
            RectF(panelBounds.left, maxOf(panelBounds.top, rowTop), panelBounds.right,
                minOf(panelBounds.bottom, rowTop + (child?.height ?: 0)))
        }
        val items = moving.mapIndexed { index, child ->
            CandidateMotionItem(index, rowTops.indexOf(child.top) + 1, rectangles[index].left, child.width.toFloat())
        }
        val motions = candidateRowMotionPlans(
            rows, items, minOf(moving.first().width.toFloat(), panelBounds.width() / 2),
            panelRows = ANIMATED_ROWS, rtl = panel.layoutDirection == View.LAYOUT_DIRECTION_RTL,
        )
        if (motions.isEmpty()) return
        val bitmaps = moving.map { child ->
            Bitmap.createBitmap(child.width, child.height, Bitmap.Config.ARGB_8888).also {
                child.draw(Canvas(it))
            }
        }
        val originalAlphas = moving.map { it.alpha }
        if (expanding) moving.forEach { it.alpha = 0f }
        restore = {
            if (expanding) moving.forEachIndexed { index, child -> child.alpha = originalAlphas[index] }
            // Drop the bitmap references with the drawable. Explicit recycle could race a
            // hardware display list still using the previous frame's bitmap.
        }
        val clip = Path().apply {
            if (stripClip.width() > 0) addRect(stripClip, Path.Direction.CW)
            addRect(panelBounds, Path.Direction.CW)
        }
        var fraction = if (expanding) 1f else 0f
        var layerAlpha = if (expanding) 0.15f else 1f
        val drawable = object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            override fun draw(canvas: Canvas) {
                paint.alpha = (layerAlpha * 255f).toInt().coerceIn(0, 255)
                val save = canvas.save()
                canvas.clipPath(clip)
                motions.forEach { motion ->
                    motion.slices.forEach { slice ->
                        val rowSave = canvas.save()
                        canvas.clipRect(rowClips[slice.row])
                        canvas.drawBitmap(bitmaps[motion.index], slice.left + slice.dx * fraction, slice.top, paint)
                        canvas.restoreToCount(rowSave)
                    }
                }
                canvas.restoreToCount(save)
            }
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
            @Deprecated("Deprecated in Android")
            override fun getOpacity() = PixelFormat.TRANSLUCENT
        }.apply { setBounds(0, 0, host.width, host.height) }
        layer = drawable
        host.overlay.add(drawable)
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (expanding) 200L else 160L
            interpolator = if (expanding) {
                PathInterpolator(0.2f, 0f, 0f, 1f)
            } else {
                PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
            }
            addUpdateListener {
                if (!isCurrent()) {
                    this@CandidateRowAnimation.cancel()
                } else {
                    val progress = it.animatedValue as Float
                    fraction = if (expanding) 1f - progress else progress
                    layerAlpha = if (expanding) 0.15f + 0.85f * progress else 1f - progress
                    drawable.invalidateSelf()
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { this@CandidateRowAnimation.cancel() }
            })
        }
        animator?.start()
    }

    private companion object { const val ANIMATED_ROWS = 3 }
}
