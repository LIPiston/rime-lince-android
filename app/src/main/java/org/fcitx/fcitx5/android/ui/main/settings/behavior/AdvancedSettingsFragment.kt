/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addNavigationPreference
import org.fcitx.fcitx5.android.utils.navigateWithAnim

/** Rime engine entry points, Android compatibility options and developer diagnostics. */
class AdvancedSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().advanced) {
    override fun populatePreferenceScreen(screen: PreferenceScreen) {
        screen.addCategory(R.string.rime_settings_group) {
            key = "rime_settings_group"
            isIconSpaceReserved = false
            isSingleLineTitle = false
            shouldDisableView = false
            layoutResource = R.layout.preference_settings_category_summary
            setSummary(R.string.rime_settings_compatibility)
            addNavigationPreference(R.string.rime_settings, R.string.engine_settings_entry_summary,
                R.drawable.ic_status_rime) {
                navigateWithAnim(SettingsRoute.InputMethodConfig(getString(R.string.rime_settings), "rime"))
            }
            addNavigationPreference(R.string.wanxiang_group, R.string.engine_updates_entry_summary,
                R.drawable.ic_baseline_sync_24) {
                navigateWithAnim(SettingsRoute.RimeSchemeUpdates)
            }
        }
        screen.addCategory(R.string.engine_section_compatibility) {
            AppPrefs.getInstance().advanced.managedPreferencesUi.forEach { ui ->
                addPreference(ui.createUi(context).apply {
                    isEnabled = ui.isEnabled()
                    when (key) {
                        "ignore_system_cursor" -> setSummary(R.string.engine_ignore_cursor_summary)
                        "disable_animation" -> setSummary(R.string.engine_disable_animation_summary)
                        "ignore_system_window_insets" -> setSummary(R.string.engine_ignore_insets_summary)
                    }
                })
            }
        }
        screen.addCategory(R.string.engine_section_diagnostics) {
            addNavigationPreference(R.string.developer, R.string.engine_developer_entry_summary,
                R.drawable.ic_baseline_code_24) {
                navigateWithAnim(SettingsRoute.Developer)
            }
        }
    }
}
