/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.TextView
import kotlin.math.sin
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference

/** Reusable three-dot animation, retained for future use; not attached to candidate views. */
internal class CorrectionLoadingView(context: Context) : TextView(context) {
    private val disableAnimation = AppPrefs.getInstance().advanced.disableAnimation
    private val density = resources.displayMetrics.density
    private val radius = 2f * density
    private val gap = 5f * density
    private val travel = 4f * density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var phase = 0f
    private var animator: ValueAnimator? = null
    private var loading = false
    private val animationPreferenceListener = ManagedPreference.OnChangeListener<Boolean> { _, _ ->
        post(::syncAnimation)
    }

    init {
        isClickable = false
        isFocusable = false
        paint.style = Paint.Style.FILL
        paint.color = 0xff777777.toInt()
    }

    fun setDotColor(color: Int) {
        if (paint.color == color) return
        paint.color = color
        invalidate()
    }

    fun setLoading(value: Boolean) {
        if (loading == value) return
        loading = value
        syncAnimation()
        requestLayout()
        invalidate()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView === this) syncAnimation()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncAnimation()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (!loading) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val preferredWidth = paddingLeft + paddingRight + (radius * 2f + gap * 2f + 12f * density).toInt()
        val preferredHeight = paddingTop + paddingBottom + (radius * 2f + travel * 2f + 8f * density).toInt()
        setMeasuredDimension(
            resolveSize(preferredWidth, widthMeasureSpec),
            resolveSize(preferredHeight, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (!loading) {
            super.onDraw(canvas)
            return
        }
        val centerX = (paddingLeft + width - paddingRight) / 2f
        val centerY = (paddingTop + height - paddingBottom) / 2f
        for (index in 0..2) {
            val wave = sin((phase + index / 3f) * (Math.PI * 2.0)).toFloat()
            canvas.drawCircle(centerX + (index - 1) * (radius * 2f + gap), centerY - wave * travel, radius, paint)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        disableAnimation.registerOnChangeListener(animationPreferenceListener)
        syncAnimation()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        disableAnimation.unregisterOnChangeListener(animationPreferenceListener)
        super.onDetachedFromWindow()
    }

    private fun startAnimation() {
        if (animator != null) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopAnimation() {
        animator?.cancel()
        animator = null
    }

    private fun syncAnimation() {
        if (loading && !disableAnimation.getValue() && isAttachedToWindow && isShown) {
            startAnimation()
        } else {
            stopAnimation()
        }
    }
}
