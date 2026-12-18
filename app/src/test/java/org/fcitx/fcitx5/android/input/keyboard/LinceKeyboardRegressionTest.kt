/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import androidx.core.view.allViews
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.InputMethodSubMode
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.editing.TextEditingDefaults
import org.fcitx.fcitx5.android.input.editing.TextEditingLayoutLoader
import org.fcitx.fcitx5.android.ui.main.settings.behavior.data.LayoutDataManager
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class LinceKeyboardRegressionTest {
    @Test fun builtinLanguageToggleKeepsKeyViewsAndBackspaceHasNoClearGesture() {
        val context = RuntimeEnvironment.getApplication()
        SplitKeyboardStateManager.init(context)
        val chinese = InputMethodEntry("rime", "猞猁拼音", "fcitx-rime", "", "中", "zh", "rime", false,
            InputMethodSubMode("lince", "猞猁拼音", "fcitx-rime:lince"))
        TextKeyboard.withPreviewLayout(kotlinx.serialization.json.JsonObject(emptyMap())) {
            val keyboard = TextKeyboard(context, ThemePreset.PixelLight, initialIme = chinese, isPreview = true)
            try {
                keyboard.onInputMethodUpdate(chinese)
                val original = keyboard.allViews.filterIsInstance<KeyView>().toList()
                val signature = ReflectionHelpers.callInstanceMethod<String>(keyboard, "currentLayoutSignature")
                keyboard.onInputMethodUpdate(chinese.copy(subMode = InputMethodSubMode("ascii", "英文", "fcitx-rime:ascii")))
                assertEquals(signature, ReflectionHelpers.callInstanceMethod<String>(keyboard, "currentLayoutSignature"))
                assertEquals(original, keyboard.allViews.filterIsInstance<KeyView>().toList())
                val backspace = original.single { it.tag == R.id.button_backspace }
                assertTrue(backspace.repeatEnabled)
                assertNull(backspace.onRepeatStartListener)
                assertNull(backspace.onRepeatMoveListener)
            } finally { keyboard.onDetach() }
        }
    }
    @Test fun completeEditorDefaultParsesAndSurvivesSaveRoundTrip() {
        val context = RuntimeEnvironment.getApplication()
        val manager = LayoutDataManager(context)
        manager.entries[TextEditingDefaults.NAME] = manager.copyLayout(TextEditingDefaults.rows())
        val before = TextEditingLayoutLoader.fromRows(manager.entries.getValue("editor"))!!
        assertEquals(4, before.rows.size)
        assertEquals(5, before.columnCount)
        val file = java.io.File(context.cacheDir, "complete-editor.json")
        try {
            assertTrue(manager.saveToFile(file))
            val after = TextEditingLayoutLoader.fromJson(kotlinx.serialization.json.Json.parseToJsonElement(file.readText()) as kotlinx.serialization.json.JsonObject,
                "editor", listOf("rime", "default"))!!
            assertEquals(before.rows.map { it.size }, after.rows.map { it.size })
            assertEquals(before.columnCount, after.columnCount)
        } finally { file.delete() }
    }
    @Test fun editorTargetHonorsBuiltinWithoutOverwritingCustomPanel() {
        assertEquals("rime:__layer__:editor", TextEditingDefaults.editorTarget(listOf("default", "rime:__layer__:editor"), ""))
        assertEquals("文本编辑", TextEditingDefaults.editorTarget(listOf("default", "editor"), "@builtin"))
        assertEquals("text_editor", TextEditingDefaults.editorTarget(listOf("text_editor", "editor"), "text_editor"))
        assertEquals("editor", TextEditingDefaults.editorTarget(listOf("default", "text_editor"), ""))
    }
}
