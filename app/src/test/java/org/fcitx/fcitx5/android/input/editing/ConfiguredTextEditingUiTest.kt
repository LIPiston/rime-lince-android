/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.editing

import android.graphics.drawable.BitmapDrawable
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.allViews
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.action.RimeSchemaMenuAction
import org.fcitx.fcitx5.android.input.keyboard.CustomGestureView
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.KeyRef
import org.fcitx.fcitx5.android.input.keyboard.MacroAction
import org.fcitx.fcitx5.android.input.keyboard.MacroStep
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class])
class ConfiguredTextEditingUiTest {
    private val context get() = RuntimeEnvironment.getApplication()


    private fun bundledRoot(profile: String) = run {
        // Robolectric AssetManager cannot reliably open Chinese asset filenames.
        val directory = File("src/main/assets/bundled/keyboard_layouts")
            .takeIf { it.isDirectory } ?: File("app/src/main/assets/bundled/keyboard_layouts")
        Json.parseToJsonElement(File(directory, "TextKeyboardLayout.$profile.json").readText()).jsonObject
    }

    private fun bundledEditor(profile: String): TextEditingLayout =
        requireNotNull(TextEditingLayoutLoader.fromJson(bundledRoot(profile), "", listOf("rime")))

    private fun configuredUi(layout: TextEditingLayout) = ConfiguredTextEditingUi(
        context, ThemePreset.PixelLight, ripple = false, border = false, radius = 0f, configuredLayout = layout
    )



    private fun selectionKey(layout: TextEditingLayout) = layout.rows.flatten().single { key ->
        (key.tapAction as? MacroAction)?.steps?.any {
            it is MacroStep.Edit && it.action in setOf("toggleSelection", "toggle_selection")
        } == true
    }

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

    private fun selectionButton(layout: TextEditingLayout, ui: ConfiguredTextEditingUi): TextEditingButton {
        val key = selectionKey(layout)
        return ui.keyViews.single { it.row == key.row && it.index == key.index }.view
    }





    @Test
    fun bundledEditorLayoutsRenderComplete26By4GridWithoutDuplicateTargets() {
        listOf("水彩", "普蓝").forEach { profile ->
            val layout = bundledEditor(profile)
            assertEquals("$profile row count", 4, layout.rows.size)
            assertEquals("$profile grid width", 26, layout.columnCount)
            assertEquals("$profile key count", 15, layout.rows.flatten().size)

            val directions = mapOf(
                KeyEvent.KEYCODE_DPAD_LEFT to "Left",
                KeyEvent.KEYCODE_DPAD_RIGHT to "Right"
            )
            directions.forEach { (keyCode, label) ->
                val matches = layout.rows.flatten().filter { key ->
                    (key.tapAction as? KeyAction.SymAction)?.sym?.keyCode == keyCode
                }
                assertEquals("$profile $label key count", 1, matches.size)
                assertEquals("$profile $label row span", 3, matches.single().gridCell?.rowSpan)
            }

            val ui = configuredUi(layout)
            val root = ui.root as ViewGroup
            val width = 1040
            val height = 800
            root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, width, height)
            assertEquals(15, ui.keyViews.size)
            assertEquals(15, root.childCount)
            assertEquals(15, ui.keyViews.map { it.view }.toSet().size)

            val occupied = Array(4) { BooleanArray(26) }
            ui.keyViews.forEach { rendered ->
                val cell = requireNotNull(layout.rows[rendered.row][rendered.index].gridCell)
                val expectedLeft = cell.column * width / layout.columnCount
                val expectedRight = (cell.column + cell.columnSpan) * width / layout.columnCount
                val expectedTop = cell.row * height / layout.rows.size
                val expectedBottom = (cell.row + cell.rowSpan) * height / layout.rows.size
                assertEquals("$profile left edge", expectedLeft, rendered.view.left)
                assertEquals("$profile right edge", expectedRight, rendered.view.right)
                assertEquals("$profile top edge", expectedTop, rendered.view.top)
                assertEquals("$profile bottom edge", expectedBottom, rendered.view.bottom)
                for (row in cell.row until cell.row + cell.rowSpan) {
                    for (column in cell.column until cell.column + cell.columnSpan) {
                        assertFalse("$profile duplicate target at $row,$column", occupied[row][column])
                        occupied[row][column] = true
                    }
                }
            }
            assertTrue("$profile grid has an uncovered cell", occupied.all { row -> row.all { it } })
        }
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

    @Test
    fun selectionLockAddsShiftToMacroNavigationWithoutDuplicatingExplicitShift() {
        val shift = KeyRef.Android(KeyEvent.KEYCODE_SHIFT_LEFT)
        val left = KeyRef.Android(KeyEvent.KEYCODE_DPAD_LEFT)
        val a = KeyRef.Android(KeyEvent.KEYCODE_A)
        val transformer = TextEditingMacroSelectionLock()
        val tap = MacroStep.Tap(listOf(a, left))
        assertEquals(
            listOf(
                MacroStep.Tap(listOf(a)), MacroStep.Down(listOf(shift)),
                MacroStep.Tap(listOf(left)), MacroStep.Up(listOf(shift))
            ),
            transformer.transform(tap, selectionLocked = true)
        )
        val shortcut = MacroStep.Shortcut(emptyList(), left)
        assertEquals(
            MacroStep.Shortcut(listOf(shift), left),
            transformer.transform(shortcut, selectionLocked = true).single()
        )

        val explicitShift = TextEditingMacroSelectionLock()
        val down = MacroStep.Down(listOf(shift))
        assertEquals(listOf(down), explicitShift.transform(down, selectionLocked = true))
        assertEquals(listOf(tap), explicitShift.transform(tap, selectionLocked = true))
        assertEquals(listOf(shortcut), explicitShift.transform(shortcut, selectionLocked = true))
        assertEquals(
            listOf(MacroStep.Up(listOf(shift))),
            explicitShift.transform(MacroStep.Up(listOf(shift)), selectionLocked = true)
        )
        assertEquals(
            transformer.transform(tap, selectionLocked = true),
            explicitShift.transform(tap, selectionLocked = true)
        )
        assertEquals(listOf(shortcut), explicitShift.transform(shortcut, selectionLocked = false))
    }

    @Test
    fun schemaMenuKeyActionMapsToTheCommonMenuButtonAction() {
        assertEquals(
            RimeSchemaMenuAction.id,
            textEditingButtonActionId(KeyAction.ShowRimeSchemaMenuAction)
        )
    }
    @Test fun selectionLockKeepsItsActionAndRestoresTheDefaultLabel() {
        val layout = bundledEditor("水彩")
        val ui = configuredUi(layout)
        val button = selectionButton(layout, ui)
        for ((hasSelection, userSelection) in listOf(true to false, false to true, false to false)) {
            ui.updateSelection(hasSelection, userSelection)
            assertEquals(hasSelection || userSelection, button.isActivated)
            assertTrue(button.isEnabled)
            assertTrue(button.imageView.drawable != null || button.textView.text.isNotBlank())
            assertEquals("选择", button.contentDescription.toString())
        }
    }

}
