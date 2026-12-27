/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.theme

import android.content.res.Configuration
import android.os.Looper
import android.os.UserManager
import androidx.preference.PreferenceManager
import kotlinx.coroutines.Job
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.fcitx.fcitx5.android.utils.appContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class ThemeStartupSafetyTest {
    private val legacyPrefs get() = PreferenceManager.getDefaultSharedPreferences(
        FcitxApplication.getInstance().directBootAwareContext)

    private fun await(job: Job) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!job.isCompleted && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("Theme initialization completed", job.isCompleted)
        assertFalse(job.isCancelled)
    }

    @Test fun freshPreferencesUseLIPistonBeforeAndAfterThemeScan() {
        val prefs = ThemeManager.prefs
        assertNull(prefs.normalModeTheme.storedName())
        assertNull(prefs.lightModeTheme.storedName())
        assertNull(prefs.darkModeTheme.storedName())
        for ((mode, expected) in listOf(
            Configuration.UI_MODE_NIGHT_NO to "MaterialLight",
            Configuration.UI_MODE_NIGHT_YES to "MaterialDark",
        )) {
            val config = Configuration(appContext.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            }
            val initialization = ThemeManager.init(config)
            assertEquals(expected, ThemeManager.activeTheme.name)
            await(requireNotNull(initialization))
            assertEquals(expected, ThemeManager.activeTheme.name)
        }
        prefs.followSystemDayNightTheme.setValue(false)
        assertEquals("MaterialLight", ThemeManager.activeTheme.name)
    }

    @Test fun savedDayNightSelectionsSurviveDefaultThemeChange() {
        val prefs = ThemeManager.prefs
        prefs.followSystemDayNightTheme.setValue(true)
        prefs.lightModeTheme.setValue(ThemePreset.PixelLight)
        prefs.darkModeTheme.setValue(ThemePreset.PixelDark)
        for ((mode, expected) in listOf(
            Configuration.UI_MODE_NIGHT_NO to ThemePreset.PixelLight,
            Configuration.UI_MODE_NIGHT_YES to ThemePreset.PixelDark,
        )) {
            val config = Configuration(appContext.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            }
            await(requireNotNull(ThemeManager.init(config)))
            assertEquals(expected, ThemeManager.activeTheme)
        }
    }

    @Test fun defaultThemeLoadsUserEditsWithoutWritingASelection() {
        val edited = ThemeManager.DefaultTheme.deriveCustomNoBackground(ThemeManager.DefaultTheme.name)
            .copy(keyTextColor = -16777215)
        ThemeFilesManager.saveThemeFiles(edited)
        repeat(2) {
            await(requireNotNull(ThemeManager.init(appContext.resources.configuration)))
            assertEquals(edited, ThemeManager.activeTheme)
            assertNull(ThemeManager.prefs.lightModeTheme.storedName())
            assertNull(ThemeManager.prefs.darkModeTheme.storedName())
        }
    }

    @Test fun savedCustomThemesLoadWithoutGeneratingOrSwitchingTheme() {
        val theme = ThemePreset.PixelLight.deriveCustomNoBackground("startup-saved")
        ThemeFilesManager.saveThemeFiles(theme)
        ThemeManager.prefs.followSystemDayNightTheme.setValue(false)
        ThemeManager.prefs.normalModeTheme.setValue(ThemePreset.PixelDark)
        await(ThemeManager.init(appContext.resources.configuration)!!)
        assertNotNull(ThemeManager.getTheme(theme.name))
        assertEquals(ThemePreset.PixelDark.name, ThemeManager.activeTheme.name)
        assertNull(ThemeManager.getTheme("随机主题"))
        assertFalse(legacyPrefs.contains("theme_random_slot"))
    }

    @Test fun lockedStartupDoesNotLoadCredentialProtectedThemes() {
        val users = appContext.getSystemService(UserManager::class.java)
        shadowOf(users).setUserUnlocked(false)
        try {
            assertNull(ThemeManager.init(appContext.resources.configuration))
            assertEquals("MaterialLight", ThemeManager.activeTheme.name)
        } finally { shadowOf(users).setUserUnlocked(true) }
    }

    private fun saveLegacy(theme: Theme.Custom) {
        legacyPrefs.edit().putString("theme_random_slot", buildJsonObject {
            put("themeJson", Json.encodeToString(CustomThemeSerializer, theme))
            put("attempts", 18)
        }.toString()).commit()
    }

    @Test fun legacyPaletteBecomesOrdinarySelectedThemeAndStaysDeleted() {
        val saved = ThemePreset.MaterialLight.deriveCustomNoBackground("随机主题")
        saveLegacy(saved)
        ThemeManager.prefs.followSystemDayNightTheme.setValue(false)
        ThemeManager.prefs.normalModeTheme.sharedPreferences.edit()
            .putString("normal_mode_theme", saved.name).commit()
        await(ThemeManager.init(appContext.resources.configuration)!!)
        assertEquals(saved, ThemeManager.getTheme(saved.name))
        assertEquals(saved, ThemeManager.activeTheme)
        assertEquals(listOf(saved), ThemeManager.getAllThemeFamilies().single { it.contains(saved) }.deletableThemes)
        ThemeManager.deleteTheme(saved.name)
        await(ThemeManager.init(appContext.resources.configuration)!!)
        assertNull(ThemeManager.getTheme(saved.name))
    }

    @Test fun legacyPaletteNeverOverwritesAnExistingUserTheme() {
        val legacy = ThemePreset.MaterialLight.deriveCustomNoBackground("随机主题")
        val user = ThemePreset.PixelDark.deriveCustomNoBackground(legacy.name)
        ThemeFilesManager.saveThemeFiles(user)
        saveLegacy(legacy)
        await(ThemeManager.init(appContext.resources.configuration)!!)
        assertEquals(user, ThemeManager.getTheme(user.name))
        assertTrue(legacyPrefs.contains("theme_random_slot"))
    }

    @Test fun malformedLegacyDataIsRetainedWithoutBlockingSavedThemes() {
        val saved = ThemePreset.PixelDark.deriveCustomNoBackground("saved")
        ThemeFilesManager.saveThemeFiles(saved)
        legacyPrefs.edit().putString("theme_random_slot", "{broken").commit()
        await(ThemeManager.init(appContext.resources.configuration)!!)
        assertEquals(saved, ThemeManager.getTheme(saved.name))
        assertEquals("{broken", legacyPrefs.getString("theme_random_slot", null))
    }
}
