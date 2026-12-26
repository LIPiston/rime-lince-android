/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.bar.ui

import android.content.Context
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import androidx.core.view.updateLayoutParams
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import splitties.dimensions.dp
import splitties.views.dsl.constraintlayout.before
import splitties.views.dsl.constraintlayout.centerVertically
import splitties.views.dsl.constraintlayout.constraintLayout
import splitties.views.dsl.constraintlayout.endOfParent
import splitties.views.dsl.constraintlayout.lParams
import splitties.views.dsl.constraintlayout.startOfParent
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.matchParent

class CandidateUi(override val ctx: Context, theme: Theme, private val horizontalView: View) : Ui {

    val expandButton = ToolButton(ctx, R.drawable.ic_baseline_keyboard_arrow_right_24, theme, barStyle = true).apply {
        id = R.id.expand_candidate_btn
        visibility = View.GONE
    }

    val dismissSuggestionsButton = ToolButton(ctx, R.drawable.ic_settings_close, theme, barStyle = true).apply {
        id = R.id.dismiss_suggestions_btn
        contentDescription = ctx.getString(R.string.dismiss_suggestions)
        visibility = View.GONE
        alpha = 0f
    }

    private var dismissSuggestionsVisible = false

    // Draw order: horizontalView < dismissSuggestionsButton < expandButton, so the X button
    // emerges smoothly from behind the expand button as it slides out to the left.
    override val root = ctx.constraintLayout {
        add(horizontalView, lParams(0, matchParent) {
            centerVertically()
            startOfParent()
            before(dismissSuggestionsButton)
        })
        add(dismissSuggestionsButton, lParams(dp(40)) {
            centerVertically()
            before(expandButton)
        })
        add(expandButton, lParams(dp(40)) {
            centerVertically()
            endOfParent()
        })
    }

    fun setDismissSuggestionsVisible(visible: Boolean, animate: Boolean) {
        if (dismissSuggestionsVisible == visible) return
        dismissSuggestionsVisible = visible
        dismissSuggestionsButton.animate().cancel()
        val distance = (if (dismissSuggestionsButton.width > 0) {
            dismissSuggestionsButton.width
        } else {
            KawaiiBarComponent.resolveHeightPx(ctx)
        }).toFloat()
        val hiddenOffset = if (root.layoutDirection == View.LAYOUT_DIRECTION_RTL) -distance else distance
        if (visible) {
            dismissSuggestionsButton.visibility = View.VISIBLE
            if (!animate) {
                dismissSuggestionsButton.translationX = 0f
                dismissSuggestionsButton.alpha = 1f
                return
            }
            dismissSuggestionsButton.translationX = hiddenOffset
            dismissSuggestionsButton.alpha = 0f
            dismissSuggestionsButton.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(DISMISS_SHOW_DURATION_MS)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            if (!animate || dismissSuggestionsButton.visibility != View.VISIBLE) {
                dismissSuggestionsButton.alpha = 0f
                dismissSuggestionsButton.translationX = 0f
                dismissSuggestionsButton.visibility = View.GONE
                return
            }
            dismissSuggestionsButton.animate()
                .translationX(hiddenOffset)
                .alpha(0f)
                .setDuration(DISMISS_HIDE_DURATION_MS)
                .setInterpolator(AccelerateInterpolator())
                .withEndAction {
                    if (!dismissSuggestionsVisible) {
                        dismissSuggestionsButton.visibility = View.GONE
                        dismissSuggestionsButton.translationX = 0f
                    }
                }
                .start()
        }
    }

    /**
     * 展开按钮的边长与图标跟随「工具栏大小」。
     *
     * 原来写死 40dp/24dp：工具栏放大到 200% 后，候选项字变大了，最右侧的展开箭头却还是
     * 原来那么小，视觉上明显不匹配、点击热区也偏小。
     */
    fun applyToolbarScale() {
        val scale = KawaiiBarComponent.resolveScale()
        val size = KawaiiBarComponent.resolveHeightPx(ctx)
        val iconHeightDp = KawaiiBarComponent.resolveHeightDp()
        expandButton.updateLayoutParams<androidx.constraintlayout.widget.ConstraintLayout.LayoutParams> {
            width = size
            height = size
        }
        dismissSuggestionsButton.updateLayoutParams<androidx.constraintlayout.widget.ConstraintLayout.LayoutParams> {
            width = size
            height = size
        }
        // 正方形按钮（边长 = 栏高）：图标上限跟着栏高走，栏调高它才长得大。
        expandButton.applyToolbarScale(scale, iconHeightDp)
        dismissSuggestionsButton.applyToolbarScale(scale, iconHeightDp)
    }

    companion object {
        const val DISMISS_SHOW_DURATION_MS = 180L
        const val DISMISS_HIDE_DURATION_MS = 140L
    }
}
