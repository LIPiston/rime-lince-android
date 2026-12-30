/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.editing

import android.view.KeyEvent
import android.view.View
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.InputFeedbacks
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePrefs.KeyRippleMode
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.clipboard.ClipboardWindow
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp

class TextEditingWindow : InputWindow.ExtendedInputWindow<TextEditingWindow>(TextEditingWindow::class),
    InputBroadcastReceiver {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val windowManager: InputWindowManager by manager.must()
    private val theme by manager.theme()

    private val hapticOnRepeat by AppPrefs.getInstance().keyboard.hapticOnRepeat

    private val buttonRipple get() = ThemeManager.prefs.keyRippleMode.getValue() != KeyRippleMode.None
    private val buttonBorder by ThemeManager.prefs.keyBorder
    private val buttonRadius by ThemeManager.prefs.textEditingButtonRadius

    private var hasSelection = false
    private var userSelection = false

    private fun sendDirectionKey(
        keyEventCode: Int,
        forceSelection: Boolean = false,
        preserveExistingSelection: Boolean = true
    ) {
        service.sendCombinationKeyEvents(
            keyEventCode,
            shift = forceSelection ||
                (preserveExistingSelection && (hasSelection || userSelection))
        )
    }

    private fun bindCommonActions(ui: TextEditingUi) {
        fun CustomGestureView.onClickWithRepeating(block: () -> Unit) {
            setOnClickListener { block() }
            repeatEnabled = true
            onRepeatListener = {
                block()
                if (hapticOnRepeat) InputFeedbacks.hapticFeedback(this)
            }
        }

        ui.selectButton.setOnClickListener { toggleSelection() }
        ui.selectAllButton.setOnClickListener {
            userSelection = true
            service.currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
        }
        ui.cutButton.setOnClickListener {
            userSelection = false
            service.currentInputConnection?.performContextMenuAction(android.R.id.cut)
        }
        ui.copyButton.setOnClickListener {
            userSelection = false
            service.currentInputConnection?.performContextMenuAction(android.R.id.copy)
        }
        ui.pasteButton.setOnClickListener {
            userSelection = false
            service.currentInputConnection?.performContextMenuAction(android.R.id.paste)
        }
        ui.backspaceButton.onClickWithRepeating {
            userSelection = false
            service.sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        }
        ui.undoButton.setOnClickListener {
            service.currentInputConnection?.performContextMenuAction(android.R.id.undo)
        }
        ui.redoButton.setOnClickListener {
            service.currentInputConnection?.performContextMenuAction(android.R.id.redo)
        }
        ui.clipboardButton.setOnClickListener {
            windowManager.attachWindow(ClipboardWindow())
        }
    }

    private fun bindDefaultActions(ui: TextEditingUi) {
        fun CustomGestureView.onClickWithRepeating(block: () -> Unit) {
            setOnClickListener { block() }
            repeatEnabled = true
            onRepeatListener = {
                block()
                if (hapticOnRepeat) InputFeedbacks.hapticFeedback(this)
            }
        }

        ui.leftButton.onClickWithRepeating { sendDirectionKey(KeyEvent.KEYCODE_DPAD_LEFT) }
        ui.upButton.onClickWithRepeating { sendDirectionKey(KeyEvent.KEYCODE_DPAD_UP) }
        ui.downButton.onClickWithRepeating { sendDirectionKey(KeyEvent.KEYCODE_DPAD_DOWN) }
        ui.rightButton.onClickWithRepeating { sendDirectionKey(KeyEvent.KEYCODE_DPAD_RIGHT) }
        ui.homeButton.setOnClickListener { sendDirectionKey(KeyEvent.KEYCODE_MOVE_HOME) }
        ui.endButton.setOnClickListener { sendDirectionKey(KeyEvent.KEYCODE_MOVE_END) }
    }

    private fun toggleSelection() {
        if (hasSelection) {
            userSelection = false
            service.cancelSelection()
        } else {
            userSelection = !userSelection
        }
        ui.updateSelection(hasSelection && userSelection, userSelection)
    }

    // The panel always uses the native Fcitx5 Android controls. Saved custom layout
    // preferences and files remain available to the retained generic layout tools.
    private val ui: TextEditingUi by lazy {
        TextEditingUi(context, theme, buttonRipple, buttonBorder, context.dp(buttonRadius.toFloat())).also {
            bindCommonActions(it)
            bindDefaultActions(it)
        }
    }

    override fun onCreateView(): View = ui.root

    override fun onAttached() {
        val range = service.currentInputSelection
        onSelectionUpdate(range.start, range.end)
    }

    override fun onDetached() {
    }

    override fun onSelectionUpdate(start: Int, end: Int) {
        hasSelection = start != end
        ui.updateSelection(hasSelection, userSelection)
    }

    override val title by lazy {
        context.getString(R.string.text_editing)
    }

    override fun onCreateBarExtension(): View = ui.extension
}
