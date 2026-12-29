/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import com.google.android.material.color.MaterialColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference

/** A compact MD3E-style wavy ring used for update download and verification progress. */
internal class WavyCircularProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private enum class Mode { IDLE, DOWNLOADING, VERIFYING }

    private val density = resources.displayMetrics.density
    private val disableAnimation = AppPrefs.getInstance().advanced.disableAnimation
    private val wavePath = Path()
    private val segmentPath = Path()
    private val pathMeasure = PathMeasure()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 3f * density
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOutlineVariant, 0xff888888.toInt())
        alpha = 155
    }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 3f * density
        color = MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, 0xff6750a4.toInt())
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 12f * resources.displayMetrics.scaledDensity
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        color = MaterialColors.getColor(context, com.google.android.material.R.attr.colorOnSurface, 0xff1c1b1f.toInt())
    }

    private var mode = Mode.IDLE
    private var percent: Int? = null
    private var animatedFraction = 0f
    private var animator: ValueAnimator? = null
    private val animationPreferenceListener = ManagedPreference.OnChangeListener<Boolean> { _, _ ->
        post(::syncAnimation)
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun showDownloadProgress(downloadedBytes: Long, totalBytes: Long) {
        mode = Mode.DOWNLOADING
        percent = if (totalBytes > 0L) {
            ((downloadedBytes.coerceAtLeast(0L) * 100L) / totalBytes).coerceIn(0L, 100L).toInt()
        } else null
        contentDescription = percent?.let { context.getString(R.string.update_card_progress_accessibility, it) }
            ?: context.getString(R.string.update_card_progress_unknown_accessibility)
        syncAnimation()
        invalidate()
    }

    fun showVerifying() {
        mode = Mode.VERIFYING
        percent = null
        contentDescription = context.getString(R.string.update_card_verifying_accessibility)
        syncAnimation()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = min(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom).toFloat()
        if (side <= 0f) return
        val scale = side / 68f
        val centerX = (paddingLeft + width - paddingRight) / 2f
        val centerY = (paddingTop + height - paddingBottom) / 2f
        val wavePhase = if (mode == Mode.VERIFYING || percent == null) animatedFraction * TWO_PI else 0.0
        buildWavePath(centerX, centerY, scale, wavePhase)
        pathMeasure.setPath(wavePath, false)
        val length = pathMeasure.length
        if (length <= 0f) return

        canvas.drawPath(wavePath, trackPaint)
        when (mode) {
            Mode.DOWNLOADING -> {
                val progress = percent
                if (progress != null && progress > 0) {
                    if (progress == 100) {
                        canvas.drawPath(wavePath, progressPaint)
                    } else {
                        segmentPath.reset()
                        if (pathMeasure.getSegment(0f, length * progress / 100f, segmentPath, true)) {
                            canvas.drawPath(segmentPath, progressPaint)
                        }
                    }
                } else if (progress == null) {
                    drawRotatingSegment(canvas, length, animatedFraction * length)
                }
            }
            Mode.VERIFYING -> drawRotatingSegment(canvas, length, animatedFraction * length)
            Mode.IDLE -> Unit
        }

        val label = when (mode) {
            Mode.VERIFYING -> "校验"
            Mode.DOWNLOADING -> percent?.let { "$it%" } ?: "···%"
            Mode.IDLE -> ""
        }
        if (label.isNotEmpty()) {
            val metrics = labelPaint.fontMetrics
            canvas.drawText(label, centerX, centerY - (metrics.ascent + metrics.descent) / 2f, labelPaint)
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = android.widget.ProgressBar::class.java.name
        val currentPercent = percent
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && mode == Mode.DOWNLOADING && currentPercent != null) {
            info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_PERCENT,
                0f,
                100f,
                currentPercent.toFloat(),
            )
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

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (changedView === this) syncAnimation()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncAnimation()
    }

    private fun buildWavePath(centerX: Float, centerY: Float, scale: Float, phase: Double) {
        wavePath.reset()
        val baseRadius = 26.2f * scale
        val amplitude = 2f * scale
        val steps = PETALS * STEPS_PER_PETAL
        for (index in 0..steps) {
            val angle = -PI / 2.0 + TWO_PI * index / steps
            val radius = baseRadius + amplitude * sin(PETALS * angle + phase).toFloat()
            val x = centerX + radius * cos(angle).toFloat()
            val y = centerY + radius * sin(angle).toFloat()
            if (index == 0) wavePath.moveTo(x, y) else wavePath.lineTo(x, y)
        }
        wavePath.close()
    }

    private fun drawRotatingSegment(canvas: Canvas, length: Float, start: Float) {
        val segmentLength = length * VERIFYING_SEGMENT_FRACTION
        val normalizedStart = start % length
        segmentPath.reset()
        val firstEnd = min(normalizedStart + segmentLength, length)
        pathMeasure.getSegment(normalizedStart, firstEnd, segmentPath, true)
        val remaining = segmentLength - (firstEnd - normalizedStart)
        if (remaining > 0f) pathMeasure.getSegment(0f, remaining, segmentPath, true)
        canvas.drawPath(segmentPath, progressPaint)
    }

    private fun syncAnimation() {
        val animate = mode == Mode.VERIFYING || (mode == Mode.DOWNLOADING && percent == null)
        val systemAnimationsEnabled = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ValueAnimator.areAnimatorsEnabled()
        if (animate && !disableAnimation.getValue() && systemAnimationsEnabled && isAttachedToWindow && isShown) {
            if (animator == null) {
                animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1_400L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        this@WavyCircularProgressView.animatedFraction = it.animatedValue as Float
                        this@WavyCircularProgressView.invalidate()
                    }
                    start()
                }
            }
        } else {
            stopAnimation()
        }
    }

    private fun stopAnimation() {
        animator?.cancel()
        animator = null
        animatedFraction = 0f
    }

    companion object {
        private const val PETALS = 12
        private const val STEPS_PER_PETAL = 48
        private const val VERIFYING_SEGMENT_FRACTION = 0.23f
        private const val TWO_PI = PI * 2.0
    }
}
