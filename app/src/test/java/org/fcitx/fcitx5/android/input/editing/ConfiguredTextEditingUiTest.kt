/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.editing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.SwipeSymbolDirection
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class])
class ConfiguredTextEditingUiTest {
    private val context get() = RuntimeEnvironment.getApplication()


    private fun swipeEditor(): TextEditingLayout {
        val root = Json.parseToJsonElement("""
            {"rime":{"editor":[[{
              "type":"MacroKey","label":"swipe","tap":{"macro":[{"type":"edit","action":"copy"}]},
              "swipeUp":{"macro":[{"type":"edit","action":"cut"}]},
              "swipeDown":{"macro":[{"type":"edit","action":"paste"}]}
            }]]}}
        """).jsonObject
        return requireNotNull(TextEditingLayoutLoader.fromJson(root, "", listOf("rime")))
    }

    @Test
    fun configuredMacroKeyDispatchesPhysicalSwipeMacros() {
        val preference = AppPrefs.getInstance().keyboard.swipeSymbolDirection
        val previous = preference.getValue()
        try {
            preference.setValue(SwipeSymbolDirection.Auto)
            val layout = swipeEditor()
            val actions = mutableListOf<KeyAction>()
            val ui = ConfiguredTextEditingUi(
                context, ThemePreset.PixelLight, false, false, 0f, layout, { action -> actions.add(action) }
            )
            val button = ui.keyViews.single().view
            assertTrue(button.swipeEnabled)
            val listener = requireNotNull(button.onGestureListener)
            fun swipe(totalY: Int, cancelled: Boolean = false) = CustomGestureView.Event(
                CustomGestureView.GestureType.Up, consumed = true,
                x = 0f, y = totalY.toFloat(), countX = 0, countY = totalY,
                totalX = 0, totalY = totalY, cancelled = cancelled
            )
            assertTrue(listener.onGesture(button, swipe(-40)))
            assertEquals(layout.rows.single().single().swipeBehavior?.upMacro, actions.single())
            assertTrue(listener.onGesture(button, swipe(40)))
            assertEquals(layout.rows.single().single().swipeBehavior?.downMacro, actions[1])
            assertFalse(listener.onGesture(button, swipe(-40, cancelled = true)))
            assertEquals(2, actions.size)
        } finally {
            preference.setValue(previous)
        }
    }

}
