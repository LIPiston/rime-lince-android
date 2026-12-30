/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import androidx.core.view.allViews
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.InputMethodSubMode
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager
import org.fcitx.fcitx5.android.data.theme.ThemePreset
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
}
