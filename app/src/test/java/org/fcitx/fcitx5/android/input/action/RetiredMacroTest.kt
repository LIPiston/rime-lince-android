/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.action

import android.view.View
import android.view.inputmethod.BaseInputConnection
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.keyboard.MacroStep
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class RetiredMacroTest {
    @Test fun oldScriptChainsHaveNoSelectionOrCommitSideEffectsAndNormalMacrosStillWork() {
        val service = Robolectric.buildService(FcitxInputMethodService::class.java).get()
        val calls = mutableListOf<String>()
        service.panelInputConnection = object : BaseInputConnection(View(service), true) {
            override fun performContextMenuAction(id: Int): Boolean { calls += "edit:$id"; return true }
            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                calls += text.toString(); return true
            }
        }
        for (target in listOf("js.calc", "js_app:js:calc/calc", "js_service:calc", "text_processing", "edit_fontset",
            "edit_text_keyboard_layout", "text_keyboard_layout_file_select", "text_keyboard_layout_profiles", "web_editor_bridge")) {
            executeMacroSteps(listOf(MacroStep.Edit("selectAll"), MacroStep.Text("prefix"),
                MacroStep.AppAction(target)), service)
            assertTrue(target, calls.isEmpty())
        }
        executeMacroSteps(listOf(MacroStep.Edit("selectAll"), MacroStep.Text("normal")), service)
        assertEquals(listOf("edit:${android.R.id.selectAll}", "normal"), calls)
    }

    @Test fun customKeyboardEntrancesAreRetiredButTheirImplementationsRemain() {
        for (id in listOf("edit_text_keyboard_layout", "text_keyboard_layout_file_select", "text_keyboard_layout_profiles", "web_editor_bridge")) {
            assertNull(ButtonAction.fromId(id))
            assertTrue(org.fcitx.fcitx5.android.input.config.isRetiredButtonId(id))
            assertFalse(org.fcitx.fcitx5.android.ui.main.settings.behavior.dialog.MacroEditorDialogFragment.APP_ACTION_IDS.contains(id))
        }
    }

    @Test fun fontEditorIsNoLongerOfferedAsAnAction() {
        assertNull(ButtonAction.fromId("edit_fontset"))
        assertFalse(org.fcitx.fcitx5.android.ui.main.settings.behavior.dialog.MacroEditorDialogFragment.APP_ACTION_IDS.contains("edit_fontset"))
    }
}
