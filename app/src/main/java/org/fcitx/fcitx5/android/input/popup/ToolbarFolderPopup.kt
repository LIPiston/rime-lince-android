/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.popup

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.setViewTreeLifecycleOwner
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.action.ButtonAction
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.bar.ui.idle.bindFolderMemberIcon
import org.fcitx.fcitx5.android.input.config.ConfigurableButton
import splitties.dimensions.dp

/** A single non-focusable menu shared by the idle row and status area. */
internal class ToolbarFolderPopup(private val service: FcitxInputMethodService) {
    private var window: PopupWindow? = null
    val isShowing get() = window?.isShowing == true

    fun dismiss() {
        window?.dismiss()
        window = null
    }

    fun show(
        anchor: View,
        theme: Theme,
        folder: ConfigurableButton,
        asciiMode: Boolean = false,
        select: (ConfigurableButton, Boolean) -> Unit
    ) {
        dismiss()
        val session = service.editorSession.capture() ?: return
        if (!anchor.isAttachedToWindow || !anchor.isShown || !folder.isFolder) return
        val context = anchor.context
        val root = anchor.rootView
        val insets = ViewCompat.getRootWindowInsets(root)?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val location = IntArray(2).also(anchor::getLocationInWindow)
        val margin = context.dp(4)
        val left = (insets?.left ?: 0) + margin
        val right = root.width - (insets?.right ?: 0) - margin
        val top = (insets?.top ?: 0) + margin
        val bottom = root.height - (insets?.bottom ?: 0) - margin
        val cell = context.dp(48)
        val padding = context.dp(6)
        val columns = minOf(5, folder.members.size, ((right - left - padding * 2) / cell).coerceAtLeast(1))
        val rows = (folder.members.size + columns - 1) / columns
        val width = columns * cell + padding * 2
        val above = location[1] - top - margin
        val below = bottom - location[1] - anchor.height - margin
        val showAbove = above >= cell + padding * 2 || above >= below
        val height = minOf(rows.coerceAtMost(5) * cell + padding * 2, if (showAbove) above else below)
        if (height <= padding * 2) return
        val x = (location[0] + (anchor.width - width) / 2).coerceIn(left, maxOf(left, right - width))
        val y = if (showAbove) location[1] - height - margin else location[1] + anchor.height + margin
        val grid = GridLayout(context).apply {
            columnCount = columns
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val content = ScrollView(context).apply {
            setViewTreeLifecycleOwner(service)
            setPadding(padding, padding, padding, padding)
            addView(grid)
        }
        content.apply {
            background = GradientDrawable().apply {
                cornerRadius = context.dp(18).toFloat()
                setColor(ColorUtils.setAlphaComponent(theme.barColor, 255))
            }
            clipToOutline = true
            elevation = context.dp(8).toFloat()
            isClickable = true
        }
        // ACTION_OUTSIDE fires on DOWN, including a system back swipe which may still be cancelled.
        // A normal outside click completes on UP and the system can cancel it during a gesture.
        val backdrop = FrameLayout(context).apply {
            val outsideTap = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true
                override fun onSingleTapUp(e: MotionEvent): Boolean {
                    dismiss()
                    return true
                }
            })
            setOnTouchListener { _, event -> outsideTap.onTouchEvent(event) }
            addView(content, FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.LEFT).apply {
                leftMargin = x
                topMargin = y
            })
        }
        val menu = PopupWindow(backdrop, root.width, root.height, false).apply {
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
        }
        fun dispatch(member: ConfigurableButton, longPress: Boolean) {
            if (window !== menu || !menu.isShowing) return
            dismiss()
            if (anchor.isAttachedToWindow && anchor.isShown && session.isCurrent()) select(member, longPress)
        }
        for (member in folder.members) {
            val action = ButtonAction.fromId(member.id)
            val button = ToolButton(context, 0, theme, barStyle = true).apply {
                contentDescription = member.label ?: action?.let { context.getString(it.defaultLabelRes) } ?: member.id
                val active = action?.isActive(service) == true
                bindFolderMemberIcon(member, action, active, asciiMode)
                setActive(active)
                setOnClickListener { dispatch(member, false) }
                if (action?.hasLongPress == true && member.macroSteps.isNullOrEmpty()) {
                    setOnLongClickListener {
                        dispatch(member, true)
                        true
                    }
                }
            }
            grid.addView(button, cell, cell)
        }
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) = menu.dismiss()
        }
        menu.setOnDismissListener {
            anchor.removeOnAttachStateChangeListener(listener)
            if (window === menu) window = null
        }
        menu.showAtLocation(anchor, Gravity.TOP or Gravity.LEFT, 0, 0)
        anchor.addOnAttachStateChangeListener(listener)
        window = menu
    }
}
