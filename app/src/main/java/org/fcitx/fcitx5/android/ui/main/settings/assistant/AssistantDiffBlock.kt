/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant

import android.content.Context
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.widget.NestedScrollView
import com.google.android.material.button.MaterialButton
import org.fcitx.fcitx5.android.R

/** Clip only the preview. Selection, horizontal scrolling and the reviewed proposal keep the full source. */
internal class AssistantDiffBlock(context: Context, content: View) : FrameLayout(context) {
    private var expanded = false
    private val visible = Rect()
    private val toggle = MaterialButton(context).apply {
        setText(R.string.assistant_expand_diff)
        setOnClickListener { toggleExpansion() }
    }
    private val followScroll = ViewTreeObserver.OnScrollChangedListener { pinToggle() }

    init {
        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(toggle, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.END))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val halfWindow = (resources.configuration.screenHeightDp * resources.displayMetrics.density / 2).toInt()
            .coerceAtLeast(toggle.measuredHeight)
        val overflow = measuredHeight > halfWindow
        toggle.visibility = if (overflow) VISIBLE else INVISIBLE
        val desired = if (expanded || !overflow) measuredHeight else halfWindow
        setMeasuredDimension(measuredWidth, resolveSize(desired, heightMeasureSpec))
    }

    private fun toggleExpansion() {
        if (expanded && getLocalVisibleRect(visible) && visible.top > 0) {
            // Restore the start of this block before reducing the scroll range.
            val viewport = generateSequence(parent) { it.parent }.filterIsInstance<NestedScrollView>().firstOrNull()
            viewport?.scrollBy(0, -visible.top)
        }
        expanded = !expanded
        toggle.setText(if (expanded) R.string.assistant_collapse_diff else R.string.assistant_expand_diff)
        toggle.translationY = 0f
        requestLayout()
    }

    private fun pinToggle() {
        if (expanded && getLocalVisibleRect(visible)) {
            toggle.translationY = visible.top.coerceAtMost((height - toggle.height).coerceAtLeast(0)).toFloat()
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        pinToggle()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(followScroll)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(followScroll)
        super.onDetachedFromWindow()
    }
}
