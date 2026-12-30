/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.MotionEvent
import android.view.View
import android.widget.ViewAnimator
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.transition.Fade
import androidx.transition.TransitionManager
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardCategory
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.coordinatorlayout.coordinatorLayout
import splitties.views.dsl.coordinatorlayout.defaultLParams
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.horizontalLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.gravityCenter
import timber.log.Timber

class ClipboardUi(
    override val ctx: Context,
    private val theme: Theme,
    private val searchMode: Boolean = false,
    private val palette: ClipboardColors = if (searchMode) ClipboardColors.panel(ctx) else ClipboardColors.keyboard(theme),
    private val onListTouchFinished: (Boolean) -> Unit = {},
) : Ui {

    val recyclerView: RecyclerView = object : RecyclerView(ctx) {
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            val handled = super.dispatchTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_UP -> onListTouchFinished(event.flags and MotionEvent.FLAG_CANCELED == 0)
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> onListTouchFinished(false)
            }
            return handled
        }
    }.apply {
        addItemDecoration(SpacesItemDecoration(dp(4)))
    }

    val enableUi = ClipboardInstructionUi.Enable(ctx, theme, palette)

    val emptyUi = ClipboardInstructionUi.Empty(ctx, theme, palette)

    private val noResults = textView {
        text = ctx.getString(R.string.clipboard_search_no_results)
        textSize = 14f
        gravity = gravityCenter
        setTextColor(palette.muted)
    }

    val viewAnimator = view(::ViewAnimator) {
        add(recyclerView, lParams(matchParent, matchParent))
        add(if (searchMode) noResults else emptyUi.root, lParams(matchParent, matchParent))
        add(enableUi.root, lParams(matchParent, matchParent))
    }

    private val keyBorder by ThemeManager.prefs.keyBorder
    private val disableAnimation by AppPrefs.getInstance().advanced.disableAnimation

    override val root = coordinatorLayout {
        if (!keyBorder && !searchMode) {
            backgroundColor = palette.surface
        }
        add(viewAnimator, defaultLParams(matchParent, matchParent))
    }

    val deleteAllButton = ToolButton(ctx, R.drawable.ic_baseline_delete_sweep_24, theme).apply {
        contentDescription = ctx.getString(R.string.delete_all)
        setIconFromTheme(SLOT_DELETE, R.drawable.ic_baseline_delete_sweep_24)
    }

    val searchButton = ToolButton(ctx, R.drawable.ic_clipboard_history_search_24, theme).apply {
        contentDescription = ctx.getString(R.string.search)
        setIconFromTheme(SLOT_SEARCH, R.drawable.ic_clipboard_history_search_24)
    }

    private var selectedCategory = ClipboardCategory.All
    private var unpinnedCategory = ClipboardCategory.All
    private var onCategorySelected: (ClipboardCategory) -> Unit = {}

    val pinButton = ToolButton(ctx, R.drawable.ic_outline_push_pin_24, theme).apply {
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        setOnClickListener {
            val next = if (selectedCategory == ClipboardCategory.Favorites) unpinnedCategory else ClipboardCategory.Favorites
            setSelectedCategory(next)
            onCategorySelected(next)
        }
    }

    val extension by lazy { horizontalLayout {
        add(pinButton, lParams(dp(48), matchParent))
        add(deleteAllButton, lParams(dp(40), matchParent))
        add(searchButton, lParams(dp(40), matchParent))
    } }

    init { setSelectedCategory(ClipboardCategory.All) }

    private fun setDeleteButtonShown(enabled: Boolean) {
        deleteAllButton.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
        searchButton.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
    }

    fun setOnCategorySelectedListener(listener: (ClipboardCategory) -> Unit) {
        onCategorySelected = listener
    }

    fun setSelectedCategory(category: ClipboardCategory) {
        selectedCategory = category
        if (category != ClipboardCategory.Favorites) unpinnedCategory = category
        val pinned = category == ClipboardCategory.Favorites
        pinButton.isSelected = pinned
        pinButton.setIcon(if (pinned) R.drawable.ic_baseline_push_pin_24 else R.drawable.ic_outline_push_pin_24)
        pinButton.setActive(pinned)
        if (searchMode) {
            pinButton.image.imageTintList = ColorStateList.valueOf(if (pinned) palette.onPrimary else palette.text)
            pinButton.background = RippleDrawable(ColorStateList.valueOf(palette.ripple),
                GradientDrawable().apply {
                    cornerRadius = ctx.dp(24).toFloat()
                    setColor(if (pinned) palette.primary else android.graphics.Color.TRANSPARENT)
                }, null)
        }
        pinButton.contentDescription = ctx.getString(if (pinned)
            R.string.clipboard_show_all else R.string.clipboard_show_pinned)
        ViewCompat.setStateDescription(pinButton, ctx.getString(if (pinned)
            R.string.clipboard_showing_pinned else R.string.clipboard_showing_all))
    }

    fun switchUiByState(state: ClipboardStateMachine.State) {
        Timber.d("Switch clipboard to $state")
        if (!disableAnimation)
            TransitionManager.beginDelayedTransition(root, Fade().apply { duration = 100L })
        when (state) {
            ClipboardStateMachine.State.Normal -> {
                viewAnimator.displayedChild = 0
                setDeleteButtonShown(true)
            }

            ClipboardStateMachine.State.AddMore -> {
                viewAnimator.displayedChild = 1
                setDeleteButtonShown(false)
            }

            ClipboardStateMachine.State.EnableListening -> {
                viewAnimator.displayedChild = 2
                setDeleteButtonShown(false)
            }
        }
    }

    companion object {
        /** 图标主题槽位：剪贴板标题栏的清空按钮。 */
        const val SLOT_DELETE = "system.clipboard_delete"

        /** 图标主题槽位：剪贴板标题栏的搜索按钮。 */
        const val SLOT_SEARCH = "system.clipboard_search"
    }
}
