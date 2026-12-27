/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates.expanded

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.PathInterpolator
import androidx.recyclerview.widget.RecyclerView

/**
 * Hardware-accelerated row entrance strictly inside the expanded panel's RecyclerView.
 *
 * No bitmap copies or host overlay layers are created: items stay clipped inside the panel
 * bounds so words can never stutter on first frame, drift mid-screen, or overlap the keyboard
 * on collapse. Only the first 2–4 visible rows animate; scrolling, input, or detach cancels
 * immediately and restores resting transforms.
 */
internal class CandidateRowAnimation(private val strip: RecyclerView, private val host: View) {
    private var animator: ValueAnimator? = null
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
        restore()
        restore = {}
    }

    fun start(panel: RecyclerView, expanding: Boolean, isCurrent: () -> Boolean) {
        cancel()
        // Never draw overlay ghosts over the keyboard during collapse; the panel's own
        // Fade.OUT window transition handles collapse cleanly inside its departing bounds.
        if (!expanding || !host.isAttachedToWindow || panel.width <= 0 || !isCurrent()) return
        val children = (0 until panel.childCount).map { panel.getChildAt(it) }
            .filter { panel.getChildAdapterPosition(it) != RecyclerView.NO_POSITION && it.width > 0 && it.height > 0 }
            .sortedBy { panel.getChildAdapterPosition(it) }
        if (children.firstOrNull()?.let(panel::getChildAdapterPosition) != 0) return

        val rowTops = children.map { it.top }.distinct().take(ANIMATED_ROWS)
        val moving = children.filter {
            it.top in rowTops && it.bottom > panel.paddingTop && it.top < panel.height - panel.paddingBottom
        }
        if (moving.isEmpty()) return

        val rowOf = moving.associateWith { rowTops.indexOf(it.top).coerceAtLeast(0) }
        val rtl = panel.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val direction = if (rtl) -1f else 1f
        val baseOffsetPx = 14f * panel.resources.displayMetrics.density

        val originalAlpha = moving.associateWith { it.alpha }
        val originalTx = moving.associateWith { it.translationX }
        val originalTy = moving.associateWith { it.translationY }

        moving.forEach { view ->
            val row = rowOf[view] ?: 0
            view.alpha = 0f
            view.translationX = direction * (baseOffsetPx + row * 4f * panel.resources.displayMetrics.density)
            view.translationY = 0f
        }

        restore = {
            moving.forEach { view ->
                view.alpha = originalAlpha[view] ?: 1f
                view.translationX = originalTx[view] ?: 0f
                view.translationY = originalTy[view] ?: 0f
            }
        }

        val rowCount = rowTops.size.coerceAtLeast(1)
        val staggerWindow = 0.24f
        val interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 190L
            addUpdateListener {
                if (!isCurrent()) {
                    this@CandidateRowAnimation.cancel()
                    return@addUpdateListener
                }
                val t = it.animatedValue as Float
                moving.forEach { view ->
                    val row = rowOf[view] ?: 0
                    val delay = if (rowCount <= 1) 0f else (row.toFloat() / (rowCount - 1)) * staggerWindow
                    val local = ((t - delay) / (1f - staggerWindow)).coerceIn(0f, 1f)
                    val eased = interpolator.getInterpolation(local)
                    val startTx = direction * (baseOffsetPx + row * 4f * panel.resources.displayMetrics.density)
                    view.translationX = startTx * (1f - eased)
                    view.alpha = (originalAlpha[view] ?: 1f) * eased
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    this@CandidateRowAnimation.cancel()
                }
            })
        }
        animator?.start()
    }

    private companion object {
        const val ANIMATED_ROWS = 3
    }
}
