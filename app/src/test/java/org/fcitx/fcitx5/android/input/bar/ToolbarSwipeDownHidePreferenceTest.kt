/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.bar

import android.content.Context
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceUi
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.behavior.KeyboardGroupFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.fcitx.fcitx5.android.ui.main.settings.search.SettingsSearchIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class ToolbarSwipeDownHidePreferenceTest {
    private val context = RuntimeEnvironment.getApplication()
    private val storage = context.getSharedPreferences("toolbar-swipe-down-hide-test", Context.MODE_PRIVATE)
    private val key = "toolbar_swipe_down_hide_keyboard"

    @Before fun clearStorage() {
        assertTrue(storage.edit().clear().commit())
    }

    @Test fun defaultEnabledWithoutWritingAndStaysInToolbarGroup() {
        val prefs = AppPrefs(storage).keyboard
        assertTrue(prefs.toolbarSwipeDownToHideKeyboard.getValue())
        assertFalse(storage.contains(key))

        val switch = prefs.managedPreferencesUi.single { it.key == key } as ManagedPreferenceUi.Switch
        assertEquals(R.string.toolbar_swipe_down_hide_keyboard, switch.title)
        assertEquals(R.string.toolbar_swipe_down_hide_keyboard_summary, switch.summary)
        assertTrue(switch.defaultValue)

        val ui = switch.createUi(context)
        assertEquals(context.getString(R.string.toolbar_swipe_down_hide_keyboard), ui.title)
        assertEquals(context.getString(R.string.toolbar_swipe_down_hide_keyboard_summary), ui.summary)
        assertTrue(key in KeyboardGroupFragment.KEYS_BY_GROUP.getValue(KeyboardGroupFragment.GROUP_TOOLBAR))
    }

    @Test fun togglingPersistsAndGateRequiresNonEditingMode() {
        val prefs = AppPrefs(storage).keyboard
        prefs.toolbarSwipeDownToHideKeyboard.setValue(false)
        assertFalse(AppPrefs(storage).keyboard.toolbarSwipeDownToHideKeyboard.getValue())

        assertFalse(shouldCloseKeyboardOnToolbarSwipe(toolbarEditing = false, preferenceEnabled = false))
        assertFalse(shouldCloseKeyboardOnToolbarSwipe(toolbarEditing = true, preferenceEnabled = true))
        assertFalse(shouldCloseKeyboardOnToolbarSwipe(toolbarEditing = true, preferenceEnabled = false))
        assertTrue(shouldCloseKeyboardOnToolbarSwipe(toolbarEditing = false, preferenceEnabled = true))

        prefs.toolbarSwipeDownToHideKeyboard.setValue(true)
        assertTrue(AppPrefs(storage).keyboard.toolbarSwipeDownToHideKeyboard.getValue())
    }

    @Test fun searchEntryRoutesBackToToolbarGroupPreference() {
        val entry = SettingsSearchIndex.entries(context).single {
            it.titleRes == R.string.toolbar_swipe_down_hide_keyboard
        }
        assertEquals(key, entry.preferenceKey)
        assertEquals(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_TOOLBAR), entry.route)
    }

    @Test fun hideKeyboardButtonDefaultsOffAndStaysInToolbarGroup() {
        val buttonKey = "toolbar_show_hide_keyboard_button"
        val prefs = AppPrefs(storage).keyboard
        assertFalse(prefs.toolbarShowHideKeyboardButton.getValue())
        assertFalse(storage.contains(buttonKey))

        val switch = prefs.managedPreferencesUi.single { it.key == buttonKey } as ManagedPreferenceUi.Switch
        assertEquals(R.string.toolbar_show_hide_keyboard_button, switch.title)
        assertEquals(R.string.toolbar_show_hide_keyboard_button_summary, switch.summary)
        assertFalse(switch.defaultValue)

        assertTrue(buttonKey in KeyboardGroupFragment.KEYS_BY_GROUP.getValue(KeyboardGroupFragment.GROUP_TOOLBAR))

        val entry = SettingsSearchIndex.entries(context).single {
            it.titleRes == R.string.toolbar_show_hide_keyboard_button
        }
        assertEquals(buttonKey, entry.preferenceKey)
        assertEquals(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_TOOLBAR), entry.route)

        prefs.toolbarShowHideKeyboardButton.setValue(true)
        assertTrue(AppPrefs(storage).keyboard.toolbarShowHideKeyboardButton.getValue())
    }
}
