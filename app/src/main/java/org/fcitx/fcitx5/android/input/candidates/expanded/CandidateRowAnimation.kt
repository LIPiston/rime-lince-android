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
 * on collapse. Flat primitive arrays keep per-frame updates allocation-free, and temporary
 * hardware layers turn alpha + translationX into pure GPU composition.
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
        // hardware-layered Fade.OUT window transition handles collapse cleanly.
        if (!expanding || !host.isAttachedToWindow || panel.width <= 0 || !isCurrent()) return
        val childCount = panel.childCount
        if (childCount == 0) return

        val eligible = ArrayList<View>(childCount)
        var firstAdapterPos = Int.MAX_VALUE
        for (i in 0 until childCount) {
            val child = panel.getChildAt(i)
            val pos = panel.getChildAdapterPosition(child)
            if (pos != RecyclerView.NO_POSITION && child.width > 0 && child.height > 0) {
                if (pos < firstAdapterPos) firstAdapterPos = pos
                eligible.add(child)
            }
        }
        if (eligible.isEmpty() || firstAdapterPos != 0) return

        val rowTops = IntArray(ANIMATED_ROWS)
        var rowCount = 0
        val padTop = panel.paddingTop
        val padBottom = panel.height - panel.paddingBottom
        for (i in 0 until eligible.size) {
            val child = eligible[i]
            if (child.bottom <= padTop || child.top >= padBottom) continue
            val top = child.top
            var seen = false
            for (r in 0 until rowCount) {
                if (rowTops[r] == top) { seen = true; break }
            }
            if (!seen && rowCount < ANIMATED_ROWS) {
                rowTops[rowCount++] = top
            }
        }
        if (rowCount == 0) return
        // Keep row tops ordered top-to-bottom so stagger always flows downward.
        if (rowCount > 1) rowTops.sort(0, rowCount)

        val movingList = ArrayList<View>(eligible.size)
        for (i in 0 until eligible.size) {
            val child = eligible[i]
            if (child.bottom <= padTop || child.top >= padBottom) continue
            for (r in 0 until rowCount) {
                if (child.top == rowTops[r]) {
                    movingList.add(child)
                    break
                }
            }
        }
        val count = movingList.size
        if (count == 0) return

        val density = panel.resources.displayMetrics.density
        val direction = if (panel.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1f else 1f
        val baseOffsetPx = 14f * density
        val rowStepPx = 4f * density
        val staggerWindow = 0.24f
        val invWindow = 1f / (1f - staggerWindow)

        val views = movingList.toTypedArray()
        val originalAlpha = FloatArray(count)
        val originalTx = FloatArray(count)
        val originalTy = FloatArray(count)
        val originalLayers = IntArray(count)
        val startTx = FloatArray(count)
        val delays = FloatArray(count)

        for (i in 0 until count) {
            val view = views[i]
            var row = 0
            for (r in 0 until rowCount) {
                if (view.top == rowTops[r]) { row = r; break }
            }
            originalAlpha[i] = view.alpha
            originalTx[i] = view.translationX
            originalTy[i] = view.translationY
            originalLayers[i] = view.layerType
            startTx[i] = direction * (baseOffsetPx + row * rowStepPx)
            delays[i] = if (rowCount <= 1) 0f else (row.toFloat() / (rowCount - 1)) * staggerWindow
            view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            view.alpha = 0f
            view.translationX = startTx[i]
            view.translationY = 0f
        }

        restore = {
            for (i in 0 until count) {
                val view = views[i]
                view.alpha = originalAlpha[i]
                view.translationX = originalTx[i]
                view.translationY = originalTy[i]
                view.setLayerType(originalLayers[i], null)
            }
        }

        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 190L
            addUpdateListener {
                if (!isCurrent()) {
                    this@CandidateRowAnimation.cancel()
                    return@addUpdateListener
                }
                val t = it.animatedValue as Float
                for (i in 0 until count) {
                    val raw = (t - delays[i]) * invWindow
                    val local = if (raw <= 0f) 0f else if (raw >= 1f) 1f else raw
                    val eased = EXPAND_INTERPOLATOR.getInterpolation(local)
                    val view = views[i]
                    view.translationX = startTx[i] * (1f - eased)
                    view.alpha = originalAlpha[i] * eased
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
        val EXPAND_INTERPOLATOR = PathInterpolator(0.2f, 0f, 0f, 1f)
    }
}
