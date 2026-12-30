/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.clipboardsync

import android.app.Application
import android.content.Context
import org.fcitx.fcitx5.android.clipboardsync.network.SyncServerAddress
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 28], application = Application::class)
class SyncServerPreferencesTest {
    private fun prefs() = RuntimeEnvironment.getApplication()
        .getSharedPreferences("transport-fixture", Context.MODE_PRIVATE).apply { edit().clear().commit() }

    @Test fun aFreshConfigurationHasNoImplicitLanServer() {
        val prefs = prefs(); SyncServerPreferences.migrate(prefs)
        assertFalse(SyncServerPreferences.hasConfiguredCurrent(prefs))
        assertFalse(prefs.contains("server_address"))
        assertFalse(prefs.contains("server_address_oneclip"))
    }
    @Test fun existingSchemeLessAddressesBecomeExplicitHttpWithoutChangingCredentials() {
        val prefs = prefs()
        prefs.edit().putString("server_address", "old.example:5033").putString("server_profile_type", "syncclipboard")
            .putString("username", "fixture-user").putString("password", "fixture-password").commit()
        SyncServerPreferences.migrate(prefs)
        assertEquals("http://old.example:5033", prefs.getString("server_address", ""))
        assertEquals("fixture-user", prefs.getString("username", ""))
        assertEquals("fixture-password", prefs.getString("password", ""))
    }
    @Test fun existingSecureAddressesStaySecureAndMigrationRunsOnlyOnce() {
        val prefs = prefs()
        prefs.edit().putString("server_address", "https://secure.example").commit()
        SyncServerPreferences.migrate(prefs)
        assertEquals("https://secure.example", prefs.getString("server_address", ""))
        prefs.edit().putString("server_address", "new.example").commit()
        SyncServerPreferences.migrate(prefs)
        assertEquals("https://new.example", SyncServerAddress.normalize(prefs.getString("server_address", "")!!))
    }
    @Test fun anOldImplicitSyncClipboardEndpointIsPreserved() {
        val prefs = prefs()
        prefs.edit().putString("server_profile_type", "syncclipboard").putBoolean("quick_sync", true).commit()
        SyncServerPreferences.migrate(prefs)
        assertEquals("http://192.168.10.45:5033", SyncServerPreferences.address(prefs))
        assertTrue(prefs.getBoolean("quick_sync", false))
        assertFalse(prefs.contains("server_profile_type"))
    }

    @Test fun removedBackendsNeverReuseTheirAddressOrAccountAndDisableAutomaticSync() {
        for (type in listOf("oneclip", "clipcascade", "unknown")) {
            val prefs = prefs()
            prefs.edit().putString("server_profile_type", type).putBoolean("quick_sync", true)
                .putString("server_address", "https://removed.example")
                .putString("username", "other-user").putString("password", "other-password")
                .putString("server_address_$type", "https://removed.example").commit()
            SyncServerPreferences.migrate(prefs)
            assertFalse(SyncServerPreferences.hasConfiguredCurrent(prefs))
            assertFalse(prefs.getBoolean("quick_sync", true))
            assertFalse(prefs.contains("username"))
            assertFalse(prefs.contains("password"))
            assertFalse(prefs.contains("server_profile_type"))
            if (type != "unknown") assertFalse(prefs.contains("server_address_$type"))
        }
    }

    @Test fun aSavedSyncClipboardAccountSurvivesRemovalOfTheActiveOtherBackend() {
        val prefs = prefs()
        prefs.edit().putString("server_profile_type", "clipcascade").putBoolean("quick_sync", true)
            .putString("server_address", "https://other.example")
            .putString("server_address_syncclipboard", "https://saved.example/base")
            .putString("username_syncclipboard", "saved-user").putString("password_syncclipboard", "saved-password")
            .putString("username", "other").putString("password", "other")
            .putString("password_clipcascade", "other").commit()
        SyncServerPreferences.migrate(prefs)
        assertEquals("https://saved.example/base", SyncServerPreferences.address(prefs))
        assertEquals("saved-user", SyncServerPreferences.username(prefs))
        assertEquals("saved-password", SyncServerPreferences.password(prefs))
        assertFalse(prefs.getBoolean("quick_sync", true))
        assertFalse(prefs.contains("password_clipcascade"))
    }

    @Test fun formerCustomProfilesAlreadyUseSyncClipboardAndKeepTheActiveConfiguration() {
        val prefs = prefs()
        prefs.edit().putString("server_profile_type", "custom").putBoolean("quick_sync", true)
            .putInt("sync_server_scheme_version", 1)
            .putString("server_address", "https://custom.example/base")
            .putString("username_custom", "custom-user").putString("password_custom", "")
            .putString("password", "stale").putString("password_syncclipboard", "old")
            .putString("server_profile_custom_alias", "Alias").commit()
        SyncServerPreferences.migrate(prefs)
        assertEquals("https://custom.example/base", SyncServerPreferences.address(prefs))
        assertEquals("custom-user", SyncServerPreferences.username(prefs))
        assertEquals("", SyncServerPreferences.password(prefs))
        assertTrue(prefs.getBoolean("quick_sync", false))
        for (key in listOf("username_custom", "password_custom", "server_profile_custom_alias")) {
            assertFalse(prefs.contains(key))
        }
    }

    @Test fun aMalformedLegacyTypeCannotCrashOrActivateTheWrongProtocol() {
        val prefs = prefs()
        prefs.edit().putInt("server_profile_type", 7).putBoolean("quick_sync", true)
            .putString("server_address", "https://other.example").commit()
        SyncServerPreferences.migrate(prefs)
        assertFalse(SyncServerPreferences.hasConfiguredCurrent(prefs))
        assertFalse(prefs.getBoolean("quick_sync", true))
    }

    @Test fun anUnknownLegacyProfileDoesNotCreateANewImplicitEndpoint() {
        val prefs = prefs(); prefs.edit().putString("server_profile_type", "unsupported").commit()
        SyncServerPreferences.migrate(prefs)
        assertFalse(SyncServerPreferences.hasConfiguredCurrent(prefs))
        assertFalse(prefs.contains("server_address"))
    }
    @Test fun legacyCredentialsAreMigratedBeforeTheBackgroundServiceReadsThem() {
        val prefs = prefs()
        prefs.edit().putString("server_profile_type", "syncclipboard")
            .putInt("sync_server_scheme_version", 1)
            .putString("username", "legacy-user").putString("password", "legacy-password").commit()
        SyncServerPreferences.migrate(prefs)
        assertEquals("legacy-user", SyncServerPreferences.username(prefs))
        assertEquals("legacy-password", SyncServerPreferences.password(prefs))
        assertEquals("legacy-password", prefs.getString("password_syncclipboard", null))
        assertFalse(prefs.contains("password_custom"))
    }

    @Test fun profileCredentialsAndExplicitEmptyValuesSurviveStaleGlobalValuesAndRepeatedMigration() {
        val prefs = prefs()
        prefs.edit().putString("server_profile_type", "syncclipboard")
            .putString("username", "stale-user").putString("password", "stale-password")
            .putString("username_syncclipboard", "").putString("password_syncclipboard", "").commit()
        repeat(2) { SyncServerPreferences.migrate(prefs) }
        assertEquals("", SyncServerPreferences.username(prefs))
        assertEquals("", SyncServerPreferences.password(prefs))
        prefs.edit().putString("password_syncclipboard", "new-password").commit()
        SyncServerPreferences.migrate(prefs)
        assertEquals("new-password", SyncServerPreferences.password(prefs))
    }

}
