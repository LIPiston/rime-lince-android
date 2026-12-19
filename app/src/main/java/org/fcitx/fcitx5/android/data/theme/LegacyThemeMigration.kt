/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.theme

import androidx.preference.PreferenceManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.fcitx.fcitx5.android.FcitxApplication
import timber.log.Timber

/** One-time preservation of the retired generator's last palette; never generates colors. */
internal object LegacyThemeMigration {
    @Synchronized
    fun preserveSavedTheme() {
        val prefs = PreferenceManager.getDefaultSharedPreferences(
            FcitxApplication.getInstance().directBootAwareContext)
        if (prefs.getBoolean("legacy_theme_slot_preserved", false)) return
        val raw = prefs.getString("theme_random_slot", null) ?: return
        runCatching {
            val definition = Json.parseToJsonElement(raw).jsonObject
                .getValue("themeJson").jsonPrimitive.content
            val theme = Json.decodeFromString(CustomThemeSerializer, definition)
            require(theme.name == "随机主题")
            ThemeFilesManager.preserveLegacyTheme(theme)
            // Retain the original preference for recovery if a user file occupied the name.
            // The marker also prevents recreating a theme the user subsequently deletes.
            check(prefs.edit().putBoolean("legacy_theme_slot_preserved", true).commit())
        }.onFailure { Timber.w(it, "Could not preserve the legacy theme palette") }
    }
}
