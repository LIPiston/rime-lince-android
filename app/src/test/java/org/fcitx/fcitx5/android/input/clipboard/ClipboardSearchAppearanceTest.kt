/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.clipboard

import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.clipboard.ClipboardCategory
import org.fcitx.fcitx5.android.data.prefs.SettingsUiPreferences
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.settingsColor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w393dp-h851dp-mdpi", application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class])
class ClipboardSearchAppearanceTest {
    // Deliberately different from the app palette: a copied raw keyboard slot must fail these checks.
    private val keyboard = ThemePreset.PixelLight.copy(
        clipboardEntryColor = 0xfffff000.toInt(), keyTextColor = 0xff0011ff.toInt(),
        accentKeyBackgroundColor = 0xff009900.toInt(), accentKeyTextColor = 0xffff00ff.toInt(),
        keyPressHighlightColor = 0xff00ffff.toInt(), popupBackgroundColor = 0xffaa1100.toInt())

    @Test fun pinButtonTogglesExistingFavoritesAndRemainsAvailableInEmptyStates() {
        val ui = ClipboardUi(appContext, keyboard)
        val selected = mutableListOf<ClipboardCategory>()
        ui.setOnCategorySelectedListener { selected += it }
        ui.setSelectedCategory(ClipboardCategory.Media)
        assertFalse(ui.pinButton.isSelected)
        assertEquals(appContext.getString(R.string.clipboard_show_pinned), ui.pinButton.contentDescription)
        ui.pinButton.performClick()
        assertTrue(ui.pinButton.isSelected)
        assertTrue(ui.pinButton.isButtonActive)
        assertEquals(appContext.getString(R.string.clipboard_show_all), ui.pinButton.contentDescription)
        assertEquals(appContext.getString(R.string.clipboard_showing_pinned), androidx.core.view.ViewCompat.getStateDescription(ui.pinButton))
        for (state in ClipboardStateMachine.State.values()) {
            ui.switchUiByState(state)
            assertEquals(View.VISIBLE, ui.pinButton.visibility)
        }
        ui.pinButton.performClick()
        assertEquals(listOf(ClipboardCategory.Favorites, ClipboardCategory.Media), selected)
        assertFalse(ui.pinButton.isSelected)
    }

    @Test fun cardsPinAndFeedbackUseEverySelectedPanelPalette() {
        val originalSelection = SettingsUiPreferences.read(appContext)
        val originalTheme = ReflectionHelpers.getStaticField<Theme?>(ThemeManager::class.java, "_activeTheme")
        try {
            ReflectionHelpers.setStaticField(ThemeManager::class.java, "_activeTheme", keyboard)
            val base = SettingsUiPreferences.Selection(mode = SettingsUiPreferences.MODE_LIGHT)
            val choices = listOf(base, base.copy(mode = SettingsUiPreferences.MODE_DARK),
                base.copy(palette = SettingsUiPreferences.PALETTE_AMBER),
                base.copy(mode = SettingsUiPreferences.MODE_DARK, palette = SettingsUiPreferences.PALETTE_WISTERIA),
                base.copy(mode = SettingsUiPreferences.MODE_DARK, pureBlack = true),
                base.copy(contrast = SettingsUiPreferences.CONTRAST_HIGH),
                base.copy(followKeyboardTheme = true),
                base.copy(mode = SettingsUiPreferences.MODE_DARK, followKeyboardTheme = true))
            choices.forEach { selection ->
                SettingsUiPreferences.save(appContext, selection)
                val context = SettingsUiPreferences.themedContext(appContext, selection)
                fun color(attr: Int) = context.settingsColor(attr)
                val colors = ClipboardColors.panel(context)
                val ui = ClipboardUi(context, keyboard, searchMode = true)
                for (pinned in listOf(false, true)) {
                    ui.setSelectedCategory(if (pinned) ClipboardCategory.Favorites else ClipboardCategory.All)
                    assertEquals(pinned, ui.pinButton.isSelected)
                    assertEquals(if (pinned) colors.onPrimary else colors.text, ui.pinButton.image.imageTintList!!.defaultColor)
                }
                val entry = ClipboardEntryUi(context, keyboard, 12f, colors)
                assertEquals(color(com.google.android.material.R.attr.colorSurfaceBright), (entry.root.background as GradientDrawable).color!!.defaultColor)
                assertEquals(color(com.google.android.material.R.attr.colorOnSurface), entry.textView.currentTextColor)
                assertEquals(color(com.google.android.material.R.attr.colorOnSurfaceVariant), entry.pin.imageTintList!!.defaultColor)
                assertEquals(color(com.google.android.material.R.attr.colorSurfaceBright), (entry.preview.background as GradientDrawable).color!!.defaultColor)
                val placeholder = ReflectionHelpers.getField<ImageView>(entry, "imagePlaceholder")
                assertEquals(color(com.google.android.material.R.attr.colorOnSurfaceVariant), placeholder.imageTintList!!.defaultColor)
                assertEquals(color(com.google.android.material.R.attr.colorSurfaceBright), (placeholder.background as GradientDrawable).color!!.defaultColor)
                val rippleState = ReflectionHelpers.getField<Any>(entry.root.foreground, "mState")
                assertEquals(colors.ripple, ReflectionHelpers.getField<ColorStateList>(rippleState, "mColor").defaultColor)
                assertEquals(color(com.google.android.material.R.attr.colorOnSurfaceVariant), ReflectionHelpers.getField<TextView>(ui, "noResults").currentTextColor)
                assertEquals(color(com.google.android.material.R.attr.colorSurfaceInverse), colors.snackbar)
                assertEquals(color(com.google.android.material.R.attr.colorOnSurfaceInverse), colors.onSnackbar)
                assertEquals(color(com.google.android.material.R.attr.colorPrimaryInverse), colors.snackbarAction)
                assertEquals(color(com.google.android.material.R.attr.colorOnSurface), context.settingsColor(android.R.attr.textColorPrimary))
                assertEquals(color(com.google.android.material.R.attr.colorOnSurfaceVariant), context.settingsColor(android.R.attr.colorControlNormal))
                assertEquals(color(com.google.android.material.R.attr.colorSurfaceContainerHigh), context.settingsColor(android.R.attr.colorBackgroundFloating))
                assertTrue("Selected group needs legible text: $selection", ColorUtils.calculateContrast(colors.onPrimary, colors.primary) >= 4.5)
                assertTrue("Card needs legible text: $selection", ColorUtils.calculateContrast(colors.text, colors.card) >= 4.5)
                assertTrue("Undo needs legible text: $selection", ColorUtils.calculateContrast(colors.onSnackbar, colors.snackbar) >= 4.5)
                if (!selection.followKeyboardTheme) assertNotEquals(keyboard.clipboardEntryColor, colors.card)
            }
        } finally {
            SettingsUiPreferences.save(appContext, originalSelection)
            ReflectionHelpers.setStaticField(ThemeManager::class.java, "_activeTheme", originalTheme)
        }
    }

    @Test fun ordinaryKeyboardClipboardKeepsItsOwnThemeColors() {
        val colors = ClipboardColors.keyboard(keyboard)
        val ui = ClipboardUi(appContext, keyboard)
        ui.setSelectedCategory(ClipboardCategory.Favorites)
        assertTrue(ui.pinButton.isSelected)
        assertEquals(keyboard.accentKeyBackgroundColor, ui.pinButton.image.imageTintList!!.defaultColor)
        val entry = ClipboardEntryUi(appContext, keyboard, 12f)
        assertEquals(keyboard.clipboardEntryColor, (entry.root.background as GradientDrawable).color!!.defaultColor)
        assertEquals(keyboard.keyTextColor, entry.textView.currentTextColor)
        assertEquals(keyboard.popupBackgroundColor, colors.snackbar)
        assertEquals(keyboard.popupTextColor, colors.onSnackbar)
    }

}
