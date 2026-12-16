/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior.editor

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.widget.NestedScrollView
import org.fcitx.fcitx5.android.R
import splitties.dimensions.dp

internal class KeyboardEditorWorkspace(
    context: Context,
    selectors: View,
    actions: View,
    private val preview: View,
    properties: View,
    private val tabs: View? = null,
    private val assistant: View? = null,
    private val assistantHeader: ViewGroup? = null,
) : LinearLayout(context) {
    internal var expandedTitleHeight = 0
        set(value) {
            if (field == value) return
            field = value
            previewViewport.requestLayout()
        }

    private var showingAssistant = false
    private var previewLimit = 0
    private val previewHost = object : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            val keyboard = getChildAt(0) ?: return
            // Preserve native key geometry. Only the assistant scales the whole board to fit.
            val scale = if (showingAssistant) (previewLimit.toFloat() / measuredHeight.coerceAtLeast(1)).coerceAtMost(1f) else 1f
            keyboard.pivotX = measuredWidth / 2f
            keyboard.pivotY = 0f
            keyboard.scaleX = scale
            keyboard.scaleY = scale
            if (showingAssistant) setMeasuredDimension(measuredWidth, minOf(measuredHeight, previewLimit))
        }

        override fun onInterceptTouchEvent(event: android.view.MotionEvent): Boolean =
            showingAssistant || super.onInterceptTouchEvent(event)
    }.apply { addView(preview, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }

    private val previewViewport = object : NestedScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                return
            }
            val available = (MeasureSpec.getSize(heightMeasureSpec) - expandedTitleHeight).coerceAtLeast(0)
            if (showingAssistant) {
                val limit = minOf(available * 2 / 5, (available - context.dp(236)).coerceAtLeast(available / 6))
                if (previewLimit != limit) {
                    previewLimit = limit
                    previewHost.forceLayout()
                }
            }
            val editorReserve = context.dp(144).coerceIn(available / 3, available - available / 3)
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(available - editorReserve, MeasureSpec.AT_MOST))
        }
    }.apply {
        id = R.id.layout_editor_preview_scroll
        addView(previewHost, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private val editorContent = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        listOf(selectors, actions, properties).forEach {
            addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }
    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        tabs?.let { addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        addView(editorContent, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private val propertiesScroll = NestedScrollView(context).apply {
        id = R.id.layout_editor_properties_scroll
        isFillViewport = true
        addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private var pendingPreviewScroll: Int? = null
    private var pendingPropertiesScroll: Int? = null

    init {
        orientation = VERTICAL
        addView(previewViewport, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(propertiesScroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        assistant?.let {
            it.visibility = View.GONE
            addView(it, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    /** Both pages scroll their own tabs below the same fixed keyboard. */
    fun showAssistantPanel(show: Boolean) {
        if (showingAssistant == show) return
        if (show && pendingPreviewScroll == null) pendingPreviewScroll = previewViewport.scrollY
        showingAssistant = show
        if (show) previewViewport.scrollTo(0, 0) else showProposalPreview(null)
        previewHost.requestLayout()
        val tabHost = if (show) requireNotNull(assistantHeader) else content
        tabs?.let {
            if (it.parent !== tabHost) {
                (it.parent as? ViewGroup)?.removeView(it)
                tabHost.addView(it, 0,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            }
        }
        editorContent.visibility = if (show) View.GONE else View.VISIBLE
        propertiesScroll.visibility = if (show) View.GONE else View.VISIBLE
        assistant?.visibility = if (show) View.VISIBLE else View.GONE
        requestLayout()
    }

    fun showProposalPreview(proposal: View?) {
        val next = proposal ?: preview
        if (previewHost.getChildAt(0) === next) return
        previewHost.removeAllViews()
        previewHost.addView(next, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    internal fun setVisibleTitleHeight(height: Int) {
        listOfNotNull(propertiesScroll, assistant).forEach { page ->
            val params = page.layoutParams as LayoutParams
            if (params.bottomMargin != height) {
                params.bottomMargin = height
                page.layoutParams = params
            }
        }
    }

    fun scrollPositions() = intArrayOf(pendingPreviewScroll ?: previewViewport.scrollY,
        pendingPropertiesScroll ?: propertiesScroll.scrollY)

    fun restoreScrollPositions(positions: IntArray?) {
        if (positions == null || positions.size != 2) return
        pendingPreviewScroll = positions[0]
        pendingPropertiesScroll = positions[1]
        requestLayout()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (!showingAssistant && previewViewport.height > 0) pendingPreviewScroll?.let {
            previewViewport.scrollTo(0, it)
            pendingPreviewScroll = null
        }
        if (propertiesScroll.visibility == View.VISIBLE && propertiesScroll.height > 0) pendingPropertiesScroll?.let {
            propertiesScroll.scrollTo(0, it)
            pendingPropertiesScroll = null
        }
    }

    fun revealProperties(properties: View) {
        post {
            if (!properties.isShown) return@post
            val rect = Rect(0, 0, properties.width, minOf(properties.height, context.dp(240), propertiesScroll.height))
            content.offsetDescendantRectToMyCoords(properties, rect)
            propertiesScroll.requestChildRectangleOnScreen(content, rect, true)
        }
    }
}
