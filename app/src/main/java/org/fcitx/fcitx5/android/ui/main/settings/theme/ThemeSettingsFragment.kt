/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.graphics.Color
import android.widget.ScrollView
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceScreen
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceFragment
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceUi
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import java.util.Locale

class ThemeSettingsFragment : ManagedPreferenceFragment(ThemeManager.prefs) {

    private val prefs = ThemeManager.prefs

    private var effectColorDialog: AlertDialog? = null

    override fun populatePreferenceScreen(screen: PreferenceScreen) {
        val context = screen.context
        val remaining = prefs.managedPreferencesUi.associateBy { it.key }.toMutableMap()

        fun addRow(group: PreferenceGroup, ui: ManagedPreferenceUi<*>) {
            group.addPreference(ui.createUi(context).apply { isEnabled = ui.isEnabled() })
        }

        fun addCategory(@StringRes title: Int, vararg preferences: ManagedPreference<*>) {
            val category = PreferenceCategory(context).apply {
                setTitle(title)
                isIconSpaceReserved = false
                isSingleLineTitle = false
            }
            screen.addPreference(category)
            preferences.forEach { preference ->
                remaining.remove(preference.key)?.let { addRow(category, it) }
            }
        }

        screen.addPreference(Preference(context).apply {
            key = "theme_global_settings_scope"
            isSelectable = false
            isIconSpaceReserved = false
            setSummary(R.string.theme_global_settings_summary)
        })

        with(prefs) {
            // Appearance strategy is edited on the theme library page only.
            listOf(followSystemDayNightTheme, lightModeTheme, darkModeTheme).forEach { remaining.remove(it.key) }
            // These preferences remain readable for old theme/editor data, but their controls were
            // removed: punctuation labels now use the fixed top centered layout and side labels
            // are no longer user selectable.
            listOf(altLabelOnSide, altLabelSide, punctuationPosition).forEach { remaining.remove(it.key) }
            addCategory(
                R.string.theme_style_key_shapes,
                keyBorder, keyBorderStroke, specialKeyOvalShape, keyRadius,
                keyHorizontalMargin, keyVerticalMargin,
            )
            addCategory(
                R.string.theme_style_key_labels,
                showKeyAltLabels, doublePinyinHints, moveMainTextForAltLabel,
            )
            addCategory(
                R.string.theme_style_candidate_area,
                toolbarRadius, preeditRadius, auxBarRadius,
                candidateBarHighlightRadius, candidateBarHighlightInset,
            )
            addCategory(
                R.string.theme_style_panels,
                textEditingButtonRadius, clipboardEntryRadius, navbarBackground,
            )
            addCategory(
                R.string.keyboard_category_feedback,
                keyRippleMode, keyJellyEnabled, keyJellyScale, keyJellyDuration,
                keyJellyTilt, keyJellyBgSquash,
            )
            addCategory(
                R.string.theme_style_typing_effects,
                keyEffectEnabled, keyEffectStyle, keyEffectSpeed, keyEffectDensity,
                keyEffectCustomColorEnabled, keyEffectCustomColor,
            )
            addCategory(
                R.string.theme_style_landed_effects,
                landedEffectEnabled, landedEffectDirection, landedEffectSize, landedEffectSpeed,
                landedAllowHan, landedAllowAlpha, landedAllowSymbol,
            )
        }
        remaining.values.forEach { addRow(screen, it) }
    }

    override fun onPreferenceUiCreated(screen: PreferenceScreen) {
        val context = screen.context
        val effectColor = checkNotNull(screen.findPreference<Preference>(prefs.keyEffectCustomColor.key))
        refreshEffectColor(effectColor)
        effectColor.setOnPreferenceClickListener {
            showEffectColorPicker(effectColor)
            true
        }
    }

    override fun onDestroyView() {
        effectColorDialog?.dismiss()
        effectColorDialog = null
        super.onDestroyView()
    }

    private fun refreshEffectColor(preference: Preference) {
        val stored = prefs.keyEffectCustomColor.getValue().trim()
        val selected = parseEffectColor(stored)
        preference.summary = when {
            stored.isEmpty() -> getString(R.string.key_effect_color_random)
            selected != null -> formatEffectColor(selected)
            else -> getString(R.string.key_effect_color_theme)
        }
    }

    private fun showEffectColorPicker(preference: Preference) {
        val builder = MaterialAlertDialogBuilder(preference.context)
        val savedColor = parseEffectColor(prefs.keyEffectCustomColor.getValue().trim())
        val picker = EffectColorPickerView(
            builder.context,
            savedColor ?: ThemeManager.activeTheme.accentKeyBackgroundColor,
        )
        fun saveColor(value: String) {
            prefs.keyEffectCustomColor.setValue(value)
            refreshEffectColor(preference)
        }
        effectColorDialog = builder
            .setTitle(R.string.key_effect_custom_color)
            .setView(ScrollView(builder.context).apply { addView(picker) })
            .setNeutralButton(R.string.key_effect_color_random) { _, _ -> saveColor("") }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.save) { _, _ -> saveColor(formatEffectColor(picker.color)) }
            .setOnDismissListener { effectColorDialog = null }
            .show()
    }

    private fun parseEffectColor(value: String): Int? {
        if (value.isEmpty()) return null
        return try {
            Color.parseColor(value)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun formatEffectColor(color: Int) = String.format(Locale.ROOT, "#%08X", color)

}
