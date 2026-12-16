/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.os.Bundle
import android.widget.FrameLayout
import androidx.preference.ListPreference
import androidx.preference.SwitchPreferenceCompat
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.SettingsUiMotionPreferences
import org.fcitx.fcitx5.android.data.prefs.SettingsUiMotionPreferences.Style
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class SettingsUiMotionResetTest {
    private class Host : SettingsUiActivity() {
        var recreations = 0
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(FrameLayout(this).apply { id = 1234 })
        }
        override fun recreate() { recreations++ }
    }

    @Test fun resettingEnabledPreviewRecreatesTheHost() = resetFrom(true, 1)
    @Test fun resettingDisabledPreviewDoesNotRecreateTheHost() = resetFrom(false, 0)

    private fun resetFrom(enabled: Boolean, expectedRecreations: Int) {
        val context = RuntimeEnvironment.getApplication()
        val original = SettingsUiMotionPreferences.read(context)
        SettingsUiMotionPreferences.save(context, original.copy(predictiveBack = enabled))
        val controller = Robolectric.buildActivity(Host::class.java).setup()
        try {
            val page = SettingsUiMotionFragment()
            controller.get().supportFragmentManager.beginTransaction().replace(1234, page).commitNow()
            controller.get().recreations = 0
            val screen = page.preferenceScreen
            val enter = checkNotNull(page.findPreference<ListPreference>(SettingsUiMotionPreferences.KEY_ENTER))
            val returning = checkNotNull(page.findPreference<ListPreference>(SettingsUiMotionPreferences.KEY_RETURN))
            val preview = checkNotNull(page.findPreference<SwitchPreferenceCompat>(SettingsUiMotionPreferences.KEY_PREDICTIVE))
            assertEquals(Style.MD3_HORIZONTAL.value, enter.entryValues.first())
            assertEquals(Style.FOLLOW.value, returning.entryValues.first())
            for (style in listOf(Style.HORIZONTAL, Style.VERTICAL)) {
                assertTrue(enter.findIndexOfValue(style.value) >= 0)
                assertTrue(enter.callChangeListener(style.value))
                assertTrue(returning.callChangeListener(Style.FOLLOW.value))
                assertEquals(style, SettingsUiMotionPreferences.read(context).returnStyle)
            }
            assertTrue(returning.callChangeListener(Style.NONE.value))
            assertNull(page.returnTransition)
            assertNull(page.reenterTransition)
            assertFalse(preview.isEnabled)
            val reset = (0 until screen.preferenceCount).map(screen::getPreference)
                .first { it.title == context.getString(R.string.settings_ui_motion_reset) }
            reset.onPreferenceClickListener!!.onPreferenceClick(reset)
            assertEquals(SettingsUiMotionPreferences.Selection(), SettingsUiMotionPreferences.read(context))
            assertEquals(Style.MD3_HORIZONTAL.value, enter.value)
            assertEquals(Style.FOLLOW.value, returning.value)
            assertTrue(preview.isEnabled)
            assertEquals(expectedRecreations, controller.get().recreations)
        } finally {
            controller.pause().stop().destroy()
            SettingsUiMotionPreferences.save(context, original)
        }
    }
}
