/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.assertEquals
import org.junit.Test

class KeyDefPresetTest {
    @Test fun languageKeyLongPressOpensSystemInputMethodPicker() {
        val action = LanguageKey().behaviors.filterIsInstance<KeyDef.Behavior.LongPress>().single().action

        assertEquals(KeyAction.ShowInputMethodPickerAction, action)
    }
}
