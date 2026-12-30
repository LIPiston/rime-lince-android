/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.clipboardsync

import android.content.SharedPreferences
import org.fcitx.fcitx5.android.clipboardsync.network.SyncServerAddress

/** A single SyncClipboard endpoint, with an upgrade path for the former profile selector. */
internal object SyncServerPreferences {
    private const val VERSION = "syncclipboard_only_version"
    const val ADDRESS = "server_address"
    const val SYNC_ADDRESS = "server_address_syncclipboard"
    const val USERNAME = "username_syncclipboard"
    const val PASSWORD = "password_syncclipboard"

    @Synchronized fun migrate(prefs: SharedPreferences) {
        val old = prefs.all
        if ((old[VERSION] as? Int ?: 0) >= 1) return
        val profile = old["server_profile_type"] as? String
        val compatible = (old["server_profile_type"] == null || profile != null) &&
            (profile.isNullOrBlank() || profile == "syncclipboard" || profile == "custom")
        val schemeMigrated = (old["sync_server_scheme_version"] as? Int ?: 0) >= 1
        val editor = prefs.edit()

        // "custom" already spoke SyncClipboard. Preserve its active endpoint and credentials;
        // removed protocols must never send their old queue/account to a new endpoint on upgrade.
        val suffix = if (profile == "custom") "custom" else "syncclipboard"
        var address = if (compatible) {
            (old[ADDRESS] as? String)?.takeIf { it.isNotBlank() }
                ?: old["server_address_$suffix"] as? String
        } else old[SYNC_ADDRESS] as? String
        if (address.isNullOrBlank() && compatible && !schemeMigrated &&
            old.keys.any { it in listOf(ADDRESS, "server_profile_type", "username", "password", "quick_sync") }) {
            address = "http://192.168.10.45:5033" // Previously selected implicit SyncClipboard endpoint only.
        }
        address?.let {
            val value = it.trim()
            val normalized = if (!schemeMigrated && value.isNotEmpty() && !value.contains("://")) {
                runCatching { SyncServerAddress.normalize(value, "http") }.getOrDefault(value)
            } else value
            editor.putString(ADDRESS, normalized).putString(SYNC_ADDRESS, normalized)
        } ?: editor.remove(ADDRESS)

        for (field in listOf("username", "password")) {
            val value = if (compatible) {
                old["${field}_$suffix"] as? String ?: old[field] as? String
            } else old["${field}_syncclipboard"] as? String
            val target = "${field}_syncclipboard"
            if (value != null) editor.putString(target, value).putString(field, value)
            else editor.remove(field)
        }
        if (!compatible) editor.putBoolean("quick_sync", false).putBoolean("quick_sync_unreachable", false)
        // Keep only migration knowledge of removed types, never a runtime backend or selector.
        for (removed in listOf("oneclip", "clipcascade", "custom")) {
            for (field in listOf("server_address", "username", "password")) editor.remove("${field}_$removed")
        }
        editor.remove("server_profile_type").remove("server_profile_custom_alias")
            .remove("credential_migration_version").remove("sync_credential_profiles_version")
            .putInt("sync_server_scheme_version", 1).putInt(VERSION, 1).apply()
    }

    fun address(prefs: SharedPreferences): String =
        prefs.getString(ADDRESS, null)?.trim()?.takeIf { it.isNotEmpty() }
            ?: prefs.getString(SYNC_ADDRESS, "").orEmpty().trim()

    /** Empty credentials are intentional; defaults only apply when a value is absent. */
    fun username(prefs: SharedPreferences): String = credential(prefs, USERNAME, "username", "admin")
    fun password(prefs: SharedPreferences): String = credential(prefs, PASSWORD, "password", "admin123")

    private fun credential(prefs: SharedPreferences, key: String, legacy: String, default: String): String =
        prefs.getString(key, null) ?: prefs.getString(legacy, null) ?: default

    fun hasConfiguredCurrent(prefs: SharedPreferences): Boolean {
        val address = runCatching { address(prefs) }.getOrDefault("")
        return address.isNotBlank() && runCatching { SyncServerAddress.normalize(address) }.isSuccess
    }
}
