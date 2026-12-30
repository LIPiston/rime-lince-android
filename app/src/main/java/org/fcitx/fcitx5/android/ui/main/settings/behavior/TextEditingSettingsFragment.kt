/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment

/** The native editing panel is fixed; saved layout files are preserved for the generic tools. */
class TextEditingSettingsFragment : ManagedPreferenceFragment(AppPrefs.getInstance().textEditing) {
    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        screen.addPreference(Preference(requireContext()).apply {
            key = "text_editing_builtin"
            setTitle(R.string.text_editing_layout_override_builtin)
            setSummary(R.string.text_editing_builtin_summary)
            isSelectable = false
            isIconSpaceReserved = false
        })
    }
}
