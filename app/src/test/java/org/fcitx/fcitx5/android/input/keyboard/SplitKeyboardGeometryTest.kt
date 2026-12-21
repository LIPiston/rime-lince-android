/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.core.view.allViews
import androidx.lifecycle.setViewTreeLifecycleOwner
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxKeyMapping
import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], qualifiers = "w1000dp-h600dp-mdpi",
    application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class SplitKeyboardGeometryTest {
    private fun letters(text: String) = text.map { AlphabetKey(it.toString(), "!") }
    private fun fixed(label: String, width: Float) = AlphabetKey(label, "!", weight = width)
    private fun qwertyRows() = listOf(
        letters("qwertyuiop"),
        letters("asdfghjkl"),
        listOf(fixed("Shift", 0.15f)) + letters("zxcvbnm") + fixed("Backspace", 0.15f)
    )

    private fun withKeyboard(rows: List<List<KeyDef>>, block: (BaseKeyboard, MutableList<KeyAction>) -> Unit) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val prefs = AppPrefs.getInstance()
        val bools = listOf(prefs.keyboard.splitKeyboardEnabled, prefs.keyboard.splitKeyboardAlignHalves,
            prefs.keyboard.splitKeyboardDuplicateMiddleKey, prefs.keyboard.popupOnKeyPress,
            prefs.keyboard.expandKeypressArea, prefs.advanced.vivoKeypressWorkaround)
        val ints = listOf(prefs.keyboard.splitKeyboardGapPercentPortrait, prefs.keyboard.splitKeyboardGapPercentLandscape)
        val restore = bools.map { pref ->
            val saved = pref.getValue()
            val existed = pref.sharedPreferences.contains(pref.key)
            val restoreValue: () -> Unit = {
                if (existed) pref.setValue(saved) else pref.sharedPreferences.edit().remove(pref.key).apply()
            }
            restoreValue
        } + ints.map { pref ->
            val saved = pref.getValue()
            val existed = pref.sharedPreferences.contains(pref.key)
            val restoreValue: () -> Unit = {
                if (existed) pref.setValue(saved) else pref.sharedPreferences.edit().remove(pref.key).apply()
            }
            restoreValue
        }
        val oldManager = ReflectionHelpers.getStaticField<SplitKeyboardStateManager?>(
            SplitKeyboardStateManager::class.java, "instance")
        try {
            bools.forEach { it.setValue(false) }
            ints.forEach { it.setValue(20) }
            ReflectionHelpers.setStaticField(SplitKeyboardStateManager::class.java, "instance", null)
            SplitKeyboardStateManager.init(controller.get())
            val keyboard = object : BaseKeyboard(controller.get(), ThemePreset.PixelLight, { rows }) {
                override fun currentLayoutSignature() = "split-geometry-test"
            }
            val actions = mutableListOf<KeyAction>()
            keyboard.keyActionListener = KeyActionListener { action, _ -> actions += action }
            try {
                controller.get().setContentView(keyboard)
                keyboard.setViewTreeLifecycleOwner(controller.get())
                keyboard.setLayoutVariantOverride(LayoutVariant.Split)
                keyboard.onAttach()
                layout(keyboard)
                block(keyboard, actions)
            } finally {
                keyboard.onDetach()
            }
        } finally {
            controller.get().finish()
            controller.pause().stop().destroy()
            restore.forEach { it() }
            ReflectionHelpers.setStaticField(SplitKeyboardStateManager::class.java, "instance", oldManager)
        }
    }

    private fun layout(keyboard: BaseKeyboard) = repeat(3) {
        keyboard.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        keyboard.layout(0, 0, 1000, 400)
    }

    private fun keys(keyboard: BaseKeyboard) = keyboard.allViews.filterIsInstance<KeyView>().toList()
    private fun key(keyboard: BaseKeyboard, label: String) = keys(keyboard).single {
        (it.def as? KeyDef.Appearance.Text)?.displayText == label
    }
    private fun bounds(keyboard: BaseKeyboard, key: KeyView) = Rect(0, 0, key.width, key.height).also {
        keyboard.offsetDescendantRectToMyCoords(key, it)
        assertFalse("key must have a real touch rectangle", it.isEmpty)
    }
    private fun tap(keyboard: BaseKeyboard, x: Float, y: Float) {
        val time = SystemClock.uptimeMillis()
        for ((action, offset) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 30L)) {
            val event = MotionEvent.obtain(time, time + offset, action, x, y, 0)
            try { keyboard.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun defaultsKeepOneOfEachLetterAndPreserveStaggeredRows() {
        val prefs = AppPrefs.getInstance().keyboard
        assertFalse(prefs.splitKeyboardAlignHalves.defaultValue)
        assertFalse(prefs.splitKeyboardDuplicateMiddleKey.defaultValue)
        withKeyboard(qwertyRows()) { keyboard, actions ->
            assertEquals(28, keys(keyboard).size)
            for (letter in "qwertyuiopasdfghjklzxcvbnm") assertEquals(80, key(keyboard, "$letter").width)
            for ((left, right) in listOf("t" to "y", "g" to "h", "v" to "b")) {
                val l = bounds(keyboard, key(keyboard, left))
                val r = bounds(keyboard, key(keyboard, right))
                assertEquals("$left/$right: $l -> $r", 200, r.left - l.right)
                tap(keyboard, (l.right + r.left) / 2f, l.exactCenterY())
            }
            assertTrue("the gaps cannot submit a neighboring key", actions.isEmpty())
            assertEquals(40, bounds(keyboard, key(keyboard, "a")).left)
            assertEquals(960, bounds(keyboard, key(keyboard, "l")).right)
            assertEquals(440, bounds(keyboard, key(keyboard, "g")).right)
            assertEquals(440, bounds(keyboard, key(keyboard, "v")).right)
            assertEquals(120, key(keyboard, "Shift").width)
        }
    }

    @Test fun explicitOuterPlaceholdersMatchTheCenteredShortRow() {
        val letters = letters("asdfghjkl")
        val rows = listOf(letters, listOf(PlaceholderKey(percentWidth = 0.05f)) + letters +
            PlaceholderKey(percentWidth = 0.05f))
        withKeyboard(rows) { keyboard, _ ->
            for (index in letters.indices) {
                val plain = keys(keyboard).single { it.themeKeyAddress == "text/1/${index + 1}" }
                val padded = keys(keyboard).single { it.themeKeyAddress == "text/2/${index + 2}" }
                val a = bounds(keyboard, plain)
                val b = bounds(keyboard, padded)
                assertEquals(a.left, b.left)
                assertEquals(a.right, b.right)
            }
        }
    }

    @Test fun bothSpacesUseTheirOriginalActionsWidthsAndThemeAddressesAcrossCompositionAndReloads() {
        for (width in listOf(0f, 0.3f)) {
            val space = SpaceKey(percentWidth = width).apply {
                composeOverride = SpaceKey(swipeLabel = "选字")
            }
            // 空格故意不放在行的几何中点，覆盖额外视图的源下标映射。
            val row = letters("abcd") + space + fixed(".", 0.1f) + fixed("Enter", 0.2f)
            withKeyboard(listOf(row)) { keyboard, actions ->
                fun spaces() = keys(keyboard).filter { it.tag == R.id.button_space }
                assertEquals(2, spaces().size)
                assertEquals(listOf("text/1/5", "text/1/5"), spaces().map { it.themeKeyAddress })
                assertEquals("text/1/6", key(keyboard, ".").themeKeyAddress)
                assertEquals("text/1/7", key(keyboard, "Enter").themeKeyAddress)
                fun checkSpaces() {
                    val rects = spaces().map { bounds(keyboard, it) }
                    assertEquals(listOf(120, 120), rects.map { it.width() })
                    assertEquals(200, rects[1].left - rects[0].right)
                    actions.clear()
                    rects.forEach { tap(keyboard, it.exactCenterX(), it.exactCenterY()) }
                    assertEquals(List(2) { listOf(KeyAction.VoiceInputHoldEnd,
                        KeyAction.SymAction(KeySym(FcitxKeyMapping.FcitxKey_space))) }.flatten(), actions)
                    actions.clear()
                    tap(keyboard, (rects[0].right + rects[1].left) / 2f, rects[0].exactCenterY())
                    assertTrue(actions.isEmpty())
                }
                checkSpaces()
                keyboard.onCompositionStateChanged(true)
                layout(keyboard)
                assertTrue(spaces().all { it is AltTextKeyView })
                checkSpaces()
                keyboard.onCompositionStateChanged(false)
                keyboard.setLayoutVariantOverride(LayoutVariant.Docked)
                assertEquals(1, spaces().size)
                keyboard.setLayoutVariantOverride(LayoutVariant.Split)
                layout(keyboard)
                checkSpaces()
            }
        }
    }

    @Test fun manualBoundariesDisabledRowsAndExistingTwoSpacesKeepTheirDefinitions() {
        val manual = letters("abcde").apply { this[1].splitAfter = true }
        val disabled = listOf(fixed("f", 0.1f).apply { splitRowDisabled = true }, SpaceKey(), fixed("g", 0.1f))
        val manualSpace = listOf(fixed("h", 0.1f).apply { splitAfter = true }, SpaceKey(), fixed("i", 0.1f))
        val twoSpaces = listOf(fixed("j", 0.1f), SpaceKey(), SpaceKey(), fixed("k", 0.1f))
        withKeyboard(listOf(manual, disabled, manualSpace, twoSpaces)) { keyboard, _ ->
            assertEquals(15, keys(keyboard).size)
            val b = bounds(keyboard, key(keyboard, "b"))
            val c = bounds(keyboard, key(keyboard, "c"))
            assertEquals(200, c.left - b.right)
            val f = bounds(keyboard, key(keyboard, "f"))
            assertEquals(0, f.left)
            assertEquals(100, f.width())
            assertEquals(4, keys(keyboard).count { it.tag == R.id.button_space })
        }
    }

    @Test fun optionalLetterDuplicationAndEqualHalvesStillApplyWhenSelected() {
        withKeyboard(qwertyRows()) { keyboard, _ ->
            AppPrefs.getInstance().keyboard.splitKeyboardDuplicateMiddleKey.setValue(true)
            AppPrefs.getInstance().keyboard.splitKeyboardAlignHalves.setValue(true)
            keyboard.setLayoutVariantOverride(LayoutVariant.Docked)
            keyboard.setLayoutVariantOverride(LayoutVariant.Split)
            layout(keyboard)
            assertEquals(30, keys(keyboard).size)
            for (row in listOf(2, 3)) {
                val middle = keys(keyboard).filter { it.themeKeyAddress == "text/$row/5" }
                assertEquals(2, middle.size)
                assertEquals(400, bounds(keyboard, middle[0]).right)
                assertEquals(600, bounds(keyboard, middle[1]).left)
            }
        }
    }
}
