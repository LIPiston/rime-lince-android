/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.os.Bundle
import android.view.View
import androidx.fragment.app.activityViewModels
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.search.scrollToPendingPreference
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addNavigationPreference
import org.fcitx.fcitx5.android.utils.navigateWithAnim

class KeyboardSettingsFragment : PaddingPreferenceFragment() {

    private val viewModel: MainViewModel by activityViewModels()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addCategory(R.string.keyboard_section_layout) {
                addNavigationPreference(R.string.keyboard_category_layout,
                    R.string.keyboard_layout_entry_summary, R.drawable.ic_baseline_keyboard_24) {
                    navigateWithAnim(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_LAYOUT))
                }
                addNavigationPreference(R.string.keyboard_modes_title, R.string.keyboard_modes_summary,
                    R.drawable.ic_baseline_keyboard_24) {
                    navigateWithAnim(SettingsRoute.KeyboardModes)
                }
            }
            addCategory(R.string.keyboard_section_interaction) {
                addNavigationPreference(R.string.keyboard_category_behavior,
                    R.string.keyboard_behavior_entry_summary, R.drawable.ic_baseline_arrow_upward_24) {
                    navigateWithAnim(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_BEHAVIOR))
                }
                addNavigationPreference(R.string.keyboard_category_feedback,
                    R.string.keyboard_feedback_entry_summary, R.drawable.ic_baseline_settings_24) {
                    navigateWithAnim(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_FEEDBACK))
                }
                addNavigationPreference(R.string.keyboard_category_toolbar,
                    R.string.keyboard_toolbar_entry_summary, R.drawable.ic_baseline_tune_24) {
                    navigateWithAnim(SettingsRoute.KeyboardGroup(KeyboardGroupFragment.GROUP_TOOLBAR))
                }
            }

        }
    }

    /**
     * 搜索跳转的滚动定位。
     *
     * 本页是 `PaddingPreferenceFragment` 的子类而非 `ManagedPreferenceFragment`，
     * 不会自动接入，需要手工调用。放在 `onViewCreated`（super 之后）：
     * `onCreatePreferences` 执行时 `listView` 还可能为空。
     */
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        scrollToPendingPreference(viewModel)
    }

}
