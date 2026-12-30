/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.allViews
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.test.platform.app.InstrumentationRegistry
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.clipboardsync.ui.ClipboardSyncSettingsActivity
import org.fcitx.fcitx5.android.clipboardsync.ui.SettingsActivity
import org.fcitx.fcitx5.android.data.prefs.SettingsUiPreferences
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.editing.TextEditingWindow
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.group.SettingsGroupSpecs
import org.fcitx.fcitx5.android.ui.main.update.UpdateMirrorListActivity
import org.junit.Assert.*
import org.junit.Test
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.wrapToUniqueComponent
import org.mechdancer.dependency.plusAssign
import java.io.File

/** Never toggles synchronization, opens an account dialog, or reads clipboard contents. */
class SyncClipboardToolsDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private fun onMain(block: () -> Unit) {
        var failure: Throwable? = null
        instrumentation.runOnMainSync { try { block() } catch (error: Throwable) { failure = error } }
        failure?.let { throw it }
    }

    private fun PreferenceGroup.rows(): List<Preference> = (0 until preferenceCount).map(::getPreference)
    private fun PreferenceGroup.findTitle(title: CharSequence): Preference? = rows().firstOrNull { it.title == title }
        ?: rows().filterIsInstance<PreferenceGroup>().firstNotNullOfOrNull { it.findTitle(title) }

    @Test fun directEfficiencyEntryReturnsToItsGroupAndKeyboardToolsStayHidden() {
        val main = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            action = Intent.ACTION_RUN
            putExtra(MainActivity.EXTRA_SETTINGS_ROUTE, SettingsRoute.SettingsGroup(SettingsGroupSpecs.ID_CONVENIENCE))
        }) as MainActivity
        instrumentation.waitForIdleSync()
        val monitor = instrumentation.addMonitor(ClipboardSyncSettingsActivity::class.java.name, null, false)
        var sync: ClipboardSyncSettingsActivity? = null
        try {
            fun current(): PreferenceFragmentCompat {
                val host = main.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
                host.childFragmentManager.executePendingTransactions()
                return host.childFragmentManager.primaryNavigationFragment as PreferenceFragmentCompat
            }
            onMain {
                val group = current().preferenceScreen
                assertEquals(listOf(R.string.clipboard, R.string.clipboard_sync_settings,
                    R.string.text_editing, R.string.emoji_and_symbols).map(main::getString),
                    group.rows().filterNot { it is PreferenceGroup }.map { it.title })
                checkNotNull(group.findTitle(main.getString(R.string.clipboard_sync_settings))).performClick()
            }
            sync = instrumentation.waitForMonitorWithTimeout(monitor, 5000) as? ClipboardSyncSettingsActivity
            assertNotNull("The efficiency entry must launch the standalone sync page", sync)
            instrumentation.waitForIdleSync()
            val activity = checkNotNull(sync)
            onMain {
                val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
                    as SettingsActivity.SettingsFragment
                assertNotNull(fragment.findPreference<Preference>("server_address"))
                assertNull(fragment.findPreference<Preference>("server_profile"))
                assertNull(fragment.findPreference<Preference>("server_profile_type"))
                // Enable only the view row when synchronization is paused; do not change storage.
                fragment.findPreference<Preference>("sync_filter")!!.apply { isEnabled = true; performClick() }
                activity.supportFragmentManager.executePendingTransactions()
                assertTrue(activity.supportFragmentManager.findFragmentById(R.id.settings_container)
                    is SettingsActivity.SyncFilterSettingsFragment)
                activity.onSupportNavigateUp()
                activity.supportFragmentManager.executePendingTransactions()
                assertTrue(activity.supportFragmentManager.findFragmentById(R.id.settings_container)
                    is SettingsActivity.SettingsFragment)
                activity.onSupportNavigateUp()
            }
            instrumentation.waitForIdleSync()
            onMain {
                val host = main.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment
                assertNotNull(current().preferenceScreen.findTitle(main.getString(R.string.clipboard_sync_settings)))
                current().preferenceScreen.findTitle(main.getString(R.string.clipboard))!!.performClick()
                assertNull(current().findPreference<Preference>("clipboard_sync_settings"))
                host.navController.popBackStack()
                current().preferenceScreen.findTitle(main.getString(R.string.text_editing))!!.performClick()
                val text = current()
                assertNotNull(text.findPreference<Preference>("text_editing_builtin"))
                assertNull(text.findPreference<Preference>("text_editing_layout_override"))
                host.navController.navigate(SettingsRoute.VirtualKeyboard)
                assertNull(current().preferenceScreen.findTitle(main.getString(R.string.keyboard_category_editors)))
            }
        } finally {
            instrumentation.removeMonitor(monitor)
            onMain { sync?.finish(); main.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    @Test fun nativeTextPanelAndSingleAddressFormFitNarrowRtlLargeFontFixtures() {
        val activity = instrumentation.startActivitySync(Intent(context, UpdateMirrorListActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        instrumentation.waitForIdleSync()
        try {
            onMain {
                val host = FrameLayout(activity)
                activity.setContentView(host)
                for (dark in listOf(false, true)) for (rtl in listOf(false, true)) {
                    val config = Configuration(activity.resources.configuration).apply { fontScale = 2f }
                    val themed = SettingsUiPreferences.themedContext(activity.createConfigurationContext(config),
                        SettingsUiPreferences.read(activity).copy(followKeyboardTheme = false,
                            mode = if (dark) SettingsUiPreferences.MODE_DARK else SettingsUiPreferences.MODE_LIGHT))
                    val wrapper = ContextThemeWrapper(themed, 0)
                    val window = TextEditingWindow()
                    val scope = DynamicScope().apply {
                        this += wrapper.wrapToUniqueComponent()
                        this += ((if (dark) ThemePreset.PixelDark else ThemePreset.PixelLight) as Theme).wrapToUniqueComponent()
                        this += window
                    }
                    try {
                        val density = themed.resources.displayMetrics.density
                        fun dp(value: Int) = (value * density).toInt()
                        val fixture = LinearLayout(themed).apply {
                            orientation = LinearLayout.VERTICAL
                            layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                            addView(window.onCreateBarExtension(), LinearLayout.LayoutParams(-1, dp(48)))
                            addView(window.onCreateView(), LinearLayout.LayoutParams(-1, dp(208)))
                            addView(activity.layoutInflater.cloneInContext(themed).inflate(R.layout.dialog_sync_server, this, false))
                        }
                        host.addView(fixture, FrameLayout.LayoutParams(dp(280), ViewGroup.LayoutParams.WRAP_CONTENT))
                        fixture.measure(View.MeasureSpec.makeMeasureSpec(dp(280), View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(dp(560), View.MeasureSpec.AT_MOST))
                        fixture.layout(0, 0, fixture.measuredWidth, fixture.measuredHeight)
                        val views = fixture.allViews.toList()
                        assertTrue(views.any { it.contentDescription == themed.getString(R.string.move_cursor_left) && it.isShown })
                        assertTrue(views.any { it.contentDescription == themed.getString(R.string.redo) && it.isShown })
                        assertEquals(1, views.count { it is android.widget.EditText })
                        assertFalse(views.any { it is org.fcitx.fcitx5.android.ui.common.MaterialSpinner })
                        window.onSelectionUpdate(1, 2)
                        window.onSelectionUpdate(2, 2)
                        val bitmap = Bitmap.createBitmap(fixture.width, fixture.height, Bitmap.Config.ARGB_8888)
                        fixture.draw(Canvas(bitmap))
                        File(context.cacheDir, "sync-native-${if (dark) "dark" else "light"}-$rtl.png")
                            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        bitmap.recycle()
                        host.removeView(fixture)
                    } finally { scope.clear() }
                }
            }
        } finally { onMain { activity.finish() }; instrumentation.waitForIdleSync() }
    }
}
