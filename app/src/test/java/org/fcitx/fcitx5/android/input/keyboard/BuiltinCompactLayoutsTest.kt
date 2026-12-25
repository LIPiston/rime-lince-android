/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.core.view.allViews
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.InputMethodSubMode
import org.fcitx.fcitx5.android.core.KeySym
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
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class BuiltinCompactLayoutsTest {
    private fun ime(schema: String) = InputMethodEntry("rime", "猞猁拼音", "fcitx-rime", "", "中", "zh", "rime", false,
        InputMethodSubMode(schema, schema, "fcitx-rime:$schema"))
    private fun label(key: KeyDef) = (key.appearance as? KeyDef.Appearance.Text)?.displayText

    @Test fun nineKeySidebarSpansFullHeightAndBottomControlsUseTwoThirdsOfLetterWidth() {
        val context = RuntimeEnvironment.getApplication()
        SplitKeyboardStateManager.init(context)
        TextKeyboard.withPreviewLayout(JsonObject(emptyMap())) {
            val state = TextKeyboardLayoutState(ime("lince_9"))
            val rows = state.getLayout(LayoutVariant.Docked)
            assertEquals(listOf("分词", "ABC", "DEF"), rows[0].take(3).map(::label))
            assertTrue(rows[0].last() is BackspaceKey)
            assertEquals("重输", label(rows[1].last()))
            assertEquals(KeyAction.ClearCompositionAction,
                rows[1].last().behaviors.filterIsInstance<KeyDef.Behavior.Press>().single().action)
            assertEquals("0", label(rows[2].last()))
            assertEquals(listOf("1", "2", "3"), rows[0].take(3).map {
                (it.appearance as KeyDef.Appearance.AltText).altText
            })
            assertTrue(state.getAuxBarKeyDefs().isEmpty())
            assertTrue(rows.last().first() is LanguageKey)
            assertTrue(rows.last()[1] is SpaceKey)
            assertEquals("?123", label(rows.last()[2]))
            assertTrue(rows.last().last() is ReturnKey)
            val keyboard = TextKeyboard(context, ThemePreset.PixelLight, initialIme = ime("lince_9"), isPreview = true)
            try {
                keyboard.setLayoutVariantOverride(LayoutVariant.Docked)
                keyboard.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY))
                keyboard.layout(0, 0, 1000, 500)
                fun origin(view: View): Pair<Int, Int> {
                    var x = 0
                    var y = 0
                    var current = view
                    while (current !== keyboard) {
                        x += current.left
                        y += current.top
                        current = current.parent as View
                    }
                    return x to y
                }
                val views = keyboard.allViews.filterIsInstance<KeyView>().toList()
                val language = views.single { it.def.viewId == org.fcitx.fcitx5.android.R.id.button_lang }
                val panel = views.single { (it.def as? KeyDef.Appearance.Text)?.displayText == "?123" }
                val returnKey = views.single { it.def.viewId == org.fcitx.fcitx5.android.R.id.button_return }
                val space = views.single { it.def.viewId == org.fcitx.fcitx5.android.R.id.button_space }
                val pqrs = views.single { (it.def as? KeyDef.Appearance.Text)?.displayText == "PQRS" }
                assertEquals(170, origin(language).first)
                assertEquals(pqrs.width * 2f / 3f, language.width.toFloat(), 1f)
                assertEquals(pqrs.width * 2f / 3f, panel.width.toFloat(), 1f)
                assertEquals(origin(language).first + language.width, origin(space).first)
                assertEquals(origin(space).first + space.width, origin(panel).first)
                assertEquals(500, origin(language).second + language.height)
                assertEquals(origin(language).second, origin(panel).second)
                assertEquals(origin(returnKey).first, origin(panel).first + panel.width)
                val sidebar = ReflectionHelpers.getField<androidx.recyclerview.widget.RecyclerView>(keyboard, "auxBarScrollableRv")
                assertEquals(0, origin(sidebar).second)
                assertEquals(500, sidebar.height)
            } finally { keyboard.onDetach() }
        }
    }

    @Test fun fourteenKeyRowsFollowCyimeGeometryWithCapsAndNoSemicolon() {
        assertFalse(BuiltinCompactLayouts.supports("double_pinyin_mspy_14"))
        for (schema in listOf("lince_14", "double_pinyin_14", "double_pinyin_flypy_14")) {
            val layout = BuiltinCompactLayouts.layout(schema, showLanguage = false)
            val layoutRow = layout[1]
            assertTrue(layoutRow.first() is PlaceholderKey)
            assertEquals(0.05f, layoutRow.first().appearance.percentWidth, 0.0001f)
            val row = layoutRow.filterNot { it is PlaceholderKey }
            assertEquals(schema, listOf("as", "df", "gh", "jk", "l"), row.map(::label))
            for ((key, width) in row.zip(listOf(0.2f, 0.2f, 0.2f, 0.2f, 0.15f))) {
                assertEquals(schema, width, key.appearance.percentWidth, 0.0001f)
            }
            assertEquals(KeyAction.SymAction(KeySym('l'.code)),
                row.last().behaviors.filterIsInstance<KeyDef.Behavior.Press>().single().action)
            assertFalse(row[4].behaviors.any { it is KeyDef.Behavior.LongPress })
            assertTrue(layout[2].first() is CapsKey)
            assertTrue(layout[2].last() is BackspaceKey)
            assertEquals(listOf(0.15f, 0.2f, 0.2f, 0.2f, 0.1f, 0.15f), layout[2].map { it.appearance.percentWidth })
            assertEquals(listOf("、", "……", "：", "～", "！", "《", "？", "》"),
                layout[2].drop(1).dropLast(1).flatMap { def ->
                    val appearance = def.appearance as KeyDef.Appearance.AltText
                    listOf(appearance.altText, appearance.altText1.orEmpty())
                })
            assertFalse(layout.flatten().any { label(it) == ";" })
            val bottom = layout.last()
            assertEquals("?123", label(bottom.first()))
            assertEquals(KeyAction.LayoutSwitchAction(""),
                bottom.first().behaviors.filterIsInstance<KeyDef.Behavior.Press>().single().action)
            assertTrue(bottom.any { it is CommaKey })
            assertTrue(bottom.any { it is SpaceKey })
            assertTrue(bottom.any { it is SymbolKey })
            assertTrue(bottom.last() is ReturnKey)
            for (showLanguage in listOf(false, true)) {
                fun signature(rows: List<List<KeyDef>>) = rows.last().map { key ->
                    listOf(key::class, label(key), key.appearance.percentWidth,
                        key.behaviors.filterIsInstance<KeyDef.Behavior.Press>().singleOrNull()?.action)
                }
                assertEquals(schema,
                    signature(TextKeyboard.getDefaultLayout(showLanguage)),
                    signature(BuiltinCompactLayouts.layout(schema, showLanguage)))
            }
        }
    }

    @Test fun compactPrecedesGenericFallbackButPreservesExplicitImeRowsAndPasswords() {
        val fallback = Json.parseToJsonElement("""{"default":[[{"type":"AlphabetKey","main":"X","alt":"1"}]]}""") as JsonObject
        TextKeyboard.withPreviewLayout(fallback) {
            val state = TextKeyboardLayoutState(ime("lince_14"))
            assertEquals("qw", label(state.getLayout(LayoutVariant.Docked)[0][0]))
            assertNull(state.auxBarConfig)
            TextKeyboard.setPasswordDefaultLayout(true)
            try {
                assertNotEquals("qw", label(state.getLayout(LayoutVariant.Docked)[0][0]))
            } finally { TextKeyboard.setPasswordDefaultLayout(false) }
        }
        val custom = Json.parseToJsonElement("""{"rime":[[{"type":"AlphabetKey","main":"X","alt":"1"}]]}""") as JsonObject
        TextKeyboard.withPreviewLayout(custom) {
            val rows = TextKeyboardLayoutState(ime("lince_14")).getLayout(LayoutVariant.Docked)
            assertEquals(1, rows.size)
            assertEquals(1, rows[0].size)
        }
    }

    @Test fun compactAsciiAndQwertyTransitionsRebuildWithoutLeakingPreviewState() {
        val context = RuntimeEnvironment.getApplication()
        SplitKeyboardStateManager.init(context)
        TextKeyboard.withPreviewLayout(JsonObject(emptyMap())) {
            val keyboard = TextKeyboard(context, ThemePreset.PixelLight, initialIme = ime("lince_14"), isPreview = true)
            try {
                keyboard.setLayoutVariantOverride(LayoutVariant.Docked)
                fun signature() = ReflectionHelpers.callInstanceMethod<String>(keyboard, "currentLayoutSignature")
                fun rowWidth(label: String): Int {
                    keyboard.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY))
                    keyboard.layout(0, 0, 1000, 500)
                    val key = keyboard.allViews.filterIsInstance<KeyView>().single {
                        (it.def as? KeyDef.Appearance.Text)?.displayText == label
                    }
                    return (key.parent as View).width
                }
                keyboard.onInputMethodUpdate(ime("lince_14"))
                val compact = signature()
                assertNull(keyboard.auxBarPosition())
                assertEquals(1000, rowWidth("qw"))
                val homeKeys = keyboard.allViews.filterIsInstance<KeyView>().filter {
                    (it.def as? KeyDef.Appearance.Text)?.displayText in listOf("as", "df", "gh", "jk", "l")
                }.toList()
                assertEquals(5, homeKeys.size)
                for ((key, center) in homeKeys.zip(listOf(150f, 350f, 550f, 750f, 925f))) {
                    assertEquals(center, key.left + key.width / 2f, 1f)
                }
                assertEquals(150, homeKeys.last().width)
                TextKeyboardLayoutState(ime("lince_9")).getLayout(LayoutVariant.Docked)
                assertEquals(compact, signature())
                keyboard.onInputMethodUpdate(ime("lince_9"))
                assertNotEquals(compact, signature())
                assertEquals(AuxBarPosition.Left, keyboard.auxBarPosition())
                assertEquals(830, rowWidth("ABC"))
                keyboard.onInputMethodUpdate(ime("lince_14"))
                assertEquals(compact, signature())
                assertNull(keyboard.auxBarPosition())
                assertEquals(1000, rowWidth("qw"))
                keyboard.onInputMethodUpdate(ime("ascii"))
                assertNull(keyboard.auxBarPosition())
                assertFalse(keyboard.allViews.filterIsInstance<KeyView>().any { (it.def as? KeyDef.Appearance.Text)?.displayText == "qw" })
                assertNotEquals(compact, signature())
            } finally { keyboard.onDetach() }
        }
    }

    @Test fun mergedTapAndPhysicalSwipesSendOneExactCodeAndCancellationSendsNothing() {
        val context = RuntimeEnvironment.getApplication()
        SplitKeyboardStateManager.init(context)
        TextKeyboard.withPreviewLayout(JsonObject(emptyMap())) {
            val keyboard = TextKeyboard(context, ThemePreset.PixelLight, initialIme = ime("lince_14"), isPreview = true)
            try {
                keyboard.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY))
                keyboard.layout(0, 0, 1000, 500)
                val key = keyboard.allViews.filterIsInstance<KeyView>().single { (it.def as? KeyDef.Appearance.Text)?.displayText == "qw" }
                val actions = mutableListOf<KeyAction>()
                keyboard.keyActionListener = KeyActionListener { action, _ -> actions += action }
                fun gesture(direction: Int, vertical: Int = 0, cancel: Boolean = false): List<Int> {
                    actions.clear()
                    val start = SystemClock.uptimeMillis()
                    fun touch(action: Int, x: Float, y: Float, elapsed: Long) {
                        val event = MotionEvent.obtain(start, start + elapsed, action, x, y, 0)
                        try { key.onTouchEvent(event) } finally { event.recycle() }
                    }
                    val x = key.width / 2f
                    val y = key.height / 2f
                    val endX = x + direction * key.swipeThresholdX * 1.2f
                    val endY = y + vertical * key.swipeThresholdY * 1.2f
                    touch(MotionEvent.ACTION_DOWN, x, y, 0)
                    if (direction != 0 || vertical != 0) touch(MotionEvent.ACTION_MOVE, endX, endY, 30)
                    touch(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, endX, endY, 60)
                    return actions.filterIsInstance<KeyAction.SymAction>().filterNot { it.up }.map { it.sym.sym }
                }
                assertEquals(listOf('Q'.code), gesture(0))
                assertEquals(listOf('q'.code), gesture(-1))
                assertEquals(listOf('w'.code), gesture(1))
                gesture(0, vertical = -1)
                assertEquals(listOf(KeyAction.CommitAction("1")), actions)
                gesture(0, vertical = 1)
                assertEquals(listOf(KeyAction.CommitAction("+")), actions)
                assertTrue(gesture(-1, cancel = true).isEmpty())
                assertTrue(gesture(1, cancel = true).isEmpty())
                gesture(0, vertical = -1, cancel = true)
                assertTrue(actions.isEmpty())
                fun lockCaps() = ReflectionHelpers.callInstanceMethod<Unit>(keyboard, "onAction",
                    ReflectionHelpers.ClassParameter.from(KeyAction::class.java, KeyAction.CapsAction(true)),
                    ReflectionHelpers.ClassParameter.from(KeyActionListener.Source::class.java, KeyActionListener.Source.Keyboard))
                lockCaps()
                assertTrue(keyboard.isDisplayCapsOn())
                assertEquals(listOf('Q'.code), gesture(0))
                assertEquals(listOf('w'.code), gesture(1))
                lockCaps()
                assertFalse(keyboard.isDisplayCapsOn())
            } finally { keyboard.onDetach() }
        }
    }
}
