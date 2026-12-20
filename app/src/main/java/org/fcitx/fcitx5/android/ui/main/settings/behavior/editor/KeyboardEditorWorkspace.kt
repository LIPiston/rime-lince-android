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
) : LinearLayout(context) {
    internal var expandedTitleHeight = 0
        set(value) {
            if (field == value) return
            field = value
            previewViewport.requestLayout()
        }

    private val previewHost = FrameLayout(context).apply {
        addView(preview, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private val previewViewport = object : NestedScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
                return
            }
            val available = (MeasureSpec.getSize(heightMeasureSpec) - expandedTitleHeight).coerceAtLeast(0)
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
    }

    internal fun setVisibleTitleHeight(height: Int) {
        val params = propertiesScroll.layoutParams as LayoutParams
        if (params.bottomMargin != height) {
            params.bottomMargin = height
            propertiesScroll.layoutParams = params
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
        if (previewViewport.height > 0) pendingPreviewScroll?.let {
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
