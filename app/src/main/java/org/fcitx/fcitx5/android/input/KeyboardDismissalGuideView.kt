/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import splitties.dimensions.dp

/** A non-modal hint: only the explicit close action acknowledges it. */
internal class KeyboardDismissalGuideView(
    context: Context,
    theme: Theme,
    private val animationsEnabled: Boolean,
    onClose: () -> Unit
) : LinearLayout(context) {
    var maximumHeight = Int.MAX_VALUE
    private var closeAction: (() -> Unit)? = onClose
    private var entrance: AnimatorSet? = null
    private var movement: ObjectAnimator? = null

    internal val message = TextView(context).apply {
        text = context.getString(R.string.hide_keyboard_guide)
        setTextColor(theme.keyTextColor)
        textSize = 14f
        setPadding(dp(12), dp(8), dp(4), dp(8))
    }
    internal val closeButton = ImageButton(context).apply {
        contentDescription = context.getString(R.string.hide_keyboard_guide_close)
        setImageResource(R.drawable.ic_settings_close)
        imageTintList = ColorStateList.valueOf(theme.accentKeyTextColor)
        background = GradientDrawable().apply {
            setColor(theme.accentKeyBackgroundColor)
            cornerRadius = dp(12).toFloat()
        }
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        isFocusable = false // Keep the editor's input focus; accessibility focus still works.
        setOnClickListener {
            if (isAttachedToWindow && isShown) {
                val action = closeAction
                closeAction = null
                stopAnimations()
                action?.invoke()
            }
        }
    }
    internal val arrow = TextView(context).apply {
        text = "↓"
        textSize = 26f
        setTextColor(theme.keyTextColor)
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        orientation = VERTICAL
        isFocusable = false
        background = GradientDrawable().apply {
            setColor(theme.keyBackgroundColor)
            cornerRadius = dp(18).toFloat()
        }
        elevation = dp(4).toFloat()
        setPadding(dp(4), dp(4), dp(4), 0)
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.TOP
            addView(ScrollView(context).apply { addView(message) }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(closeButton, LayoutParams(dp(48), dp(48)))
        }
        // Text can scroll on a short window or at a large font scale; close stays visible.
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(arrow, LayoutParams(LayoutParams.MATCH_PARENT, dp(52)))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // First measure the wrapping message, then cap the card to the host's available height.
        val width = MeasureSpec.getSize(widthMeasureSpec)
        message.measure(
            MeasureSpec.makeMeasureSpec((width - paddingLeft - paddingRight - dp(48)).coerceAtLeast(1), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        val desired = maxOf(dp(48), message.measuredHeight) + dp(56)
        val available = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) desired
            else MeasureSpec.getSize(heightMeasureSpec)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(minOf(desired, available, maximumHeight), MeasureSpec.EXACTLY))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val animate = animationsEnabled && (Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled())
        if (animate) {
            message.alpha = 0f
            message.translationY = -dp(8).toFloat()
            entrance = AnimatorSet().apply {
                playTogether(
                    ObjectAnimator.ofFloat(message, View.ALPHA, 0f, 1f),
                    ObjectAnimator.ofFloat(message, View.TRANSLATION_Y, -dp(8).toFloat(), 0f)
                )
                duration = 450L
                start()
            }
            movement = ObjectAnimator.ofFloat(arrow, View.TRANSLATION_Y, 0f, dp(18).toFloat(), dp(18).toFloat(), 0f, 0f).apply {
                duration = 2_800L
                startDelay = 500L
                repeatCount = ValueAnimator.INFINITE
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                start()
            }
        }
        announceForAccessibility(message.text)
    }

    internal fun dispose() {
        closeAction = null
        stopAnimations()
    }

    private fun stopAnimations() {
        entrance?.cancel()
        entrance = null
        movement?.cancel()
        movement = null
        message.alpha = 1f
        message.translationY = 0f
        arrow.translationY = 0f
    }

    override fun onDetachedFromWindow() {
        dispose()
        super.onDetachedFromWindow()
    }
}
