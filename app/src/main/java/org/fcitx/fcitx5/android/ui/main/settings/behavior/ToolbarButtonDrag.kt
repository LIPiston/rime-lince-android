/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.content.ClipData
import android.graphics.drawable.GradientDrawable
import android.view.DragEvent
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.main.settings.behavior.ButtonsCustomizerActivity.ListItem
import org.fcitx.fcitx5.android.ui.main.settings.behavior.ButtonsCustomizerActivity.Section
import org.fcitx.fcitx5.android.utils.settingsColor
import splitties.dimensions.dp

/** Only a completed local drop changes the draft. Moving across cells just changes the highlight. */
internal class ToolbarButtonDrag(
    private val scroll: NestedScrollView,
    private val grid: RecyclerView,
    private val items: List<ListItem>,
    private val drop: (ListItem.ButtonItem, ListItem, Boolean, Boolean) -> Unit
) {
    private var source: ListItem.ButtonItem? = null
    private var origin: View? = null
    private var target: View? = null
    private var targetLabel: CharSequence? = null
    private var combine = false
    private var dragBefore = true
    private var pointerX = 0f
    private var pointerY = 0f
    private val highlightColor = grid.context.settingsColor(androidx.appcompat.R.attr.colorPrimary)
    private val arm = Runnable {
        val view = target ?: return@Runnable
        combine = true
        highlight(view)
        val hint = grid.context.getString(R.string.toolbar_folder_release)
        (view.tag as? ButtonEntryUi)?.labelView?.let {
            targetLabel = it.text
            it.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            it.text = hint
        }
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
    private val autoScroll = object : Runnable {
        override fun run() {
            if (source == null) return
            val edge = scroll.dp(40)
            val dy = when {
                pointerY < edge -> -scroll.dp(6)
                pointerY > scroll.height - edge -> scroll.dp(6)
                else -> return
            }
            if (scroll.canScrollVertically(dy)) {
                scroll.scrollBy(0, dy)
                updateTarget()
                scroll.postOnAnimation(this)
            }
        }
    }

    init {
        scroll.setOnDragListener { _, event ->
            if (event.localState !== this) return@setOnDragListener false
            when (event.action) {
                DragEvent.ACTION_DRAG_LOCATION, DragEvent.ACTION_DROP -> {
                    pointerX = event.x
                    pointerY = event.y
                    updateTarget()
                    scroll.removeCallbacks(autoScroll)
                    if (event.action == DragEvent.ACTION_DROP) {
                        val item = source
                        val destination = target?.let { items.getOrNull(grid.getChildAdapterPosition(it)) }
                        val group = combine
                        finish()
                        if (item != null && destination != null) drop(item, destination, group, dragBefore)
                    } else scroll.postOnAnimation(autoScroll)
                }
                DragEvent.ACTION_DRAG_EXITED -> clearTarget()
                DragEvent.ACTION_DRAG_ENDED -> finish()
            }
            true
        }
    }

    fun start(view: View, item: ListItem.ButtonItem): Boolean {
        if (item.section == Section.SystemBar) return false
        source = item
        origin = view
        val started = ViewCompat.startDragAndDrop(view, ClipData.newPlainText("", ""),
            View.DragShadowBuilder(view), this, 0)
        if (started) view.alpha = 0.4f else finish()
        return started
    }

    private fun updateTarget() {
        val originInWindow = IntArray(2).also(scroll::getLocationInWindow)
        val gridInWindow = IntArray(2).also(grid::getLocationInWindow)
        val x = pointerX + originInWindow[0] - gridInWindow[0]
        val y = pointerY + originInWindow[1] - gridInWindow[1]
        val child = grid.findChildViewUnder(x, y)
        if (child != null) dragBefore = x < child.left + child.width / 2f
        if (child === target) return
        clearTarget()
        if (child == null || child === origin) return
        val item = items.getOrNull(grid.getChildAdapterPosition(child))
        when (item) {
            is ListItem.ButtonItem -> if (item.section == Section.SystemBar) return
            is ListItem.AddButtonItem -> if (source?.button?.isFolder == true) return
            ListItem.AddButtonPlaceholder, ListItem.StatusAreaAddButtonPlaceholder -> Unit
            else -> return
        }
        target = child
        highlight(child)
        if (item is ListItem.ButtonItem && source?.button?.isFolder == false) {
            scroll.postDelayed(arm, if (item.button.isFolder) 500L else 1000L)
        }
    }

    private fun highlight(view: View) {
        view.foreground = GradientDrawable().apply {
            cornerRadius = view.dp(16).toFloat()
            setStroke(view.dp(if (combine) 3 else 1), highlightColor)
            if (combine) setColor(androidx.core.graphics.ColorUtils.setAlphaComponent(highlightColor, 54))
        }
    }

    private fun clearTarget() {
        scroll.removeCallbacks(arm)
        scroll.removeCallbacks(autoScroll)
        targetLabel?.let { label ->
            (target?.tag as? ButtonEntryUi)?.labelView?.apply {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
                text = label
            }
        }
        targetLabel = null
        target?.foreground = null
        target = null
        combine = false
    }

    private fun finish() {
        clearTarget()
        origin?.alpha = 1f
        origin = null
        source = null
    }
}
