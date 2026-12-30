/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.clipboardsync.ui

import android.os.Looper
import android.content.SharedPreferences
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.preference.PreferenceManager
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.clipboardsync.SyncFilterPrefs
import org.fcitx.fcitx5.android.clipboardsync.SyncServerPreferences
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class SyncClipboardSettingsTest {
    private fun page(block: (ClipboardSyncSettingsActivity, SettingsActivity.SettingsFragment, SharedPreferences) -> Unit) {
        val prefs = PreferenceManager.getDefaultSharedPreferences(RuntimeEnvironment.getApplication())
        prefs.edit().clear().putString("server_profile_type", "syncclipboard")
            .putString("server_address", "https://fixture.example/sync")
            .putString("username", "fixture-user").putString("password", "fixture-password")
            .putBoolean("quick_sync", true).commit()
        val controller = Robolectric.buildActivity(ClipboardSyncSettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            activity.supportFragmentManager.executePendingTransactions()
            val fragment = activity.supportFragmentManager.findFragmentById(R.id.settings_container)
                as SettingsActivity.SettingsFragment
            block(activity, fragment, prefs)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun addressDialogHasOnlyTheSyncClipboardEndpointAndCancellationPreservesIt() = page { _, fragment, prefs ->
        assertNull(fragment.findPreference<Preference>("server_profile"))
        assertNull(fragment.findPreference<Preference>("server_profile_type"))
        assertTrue(prefs.getBoolean("quick_sync", false))
        val preference = checkNotNull(fragment.findPreference<Preference>(SyncServerPreferences.ADDRESS))
        preference.performClick()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val field = checkNotNull(dialog.findViewById<EditText>(R.id.server_address_edit))
        assertEquals("https://fixture.example/sync", field.text.toString())
        field.setText("https://cancelled.example")
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("https://fixture.example/sync", SyncServerPreferences.address(prefs))
        preference.performClick()
        val saved = ShadowDialog.getLatestDialog() as AlertDialog
        saved.findViewById<EditText>(R.id.server_address_edit)!!.setText(" https://changed.example/folder ")
        saved.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("https://changed.example/folder", SyncServerPreferences.address(prefs))
        assertEquals(SyncServerPreferences.address(prefs), prefs.getString(SyncServerPreferences.SYNC_ADDRESS, null))
        assertEquals("fixture-user", SyncServerPreferences.username(prefs))
        assertEquals("fixture-password", SyncServerPreferences.password(prefs))
    }

    @Test fun accountDialogPreservesLegacyCredentialsAndSavesExplicitEmptyValues() = page { _, fragment, prefs ->
        fragment.findPreference<Preference>("sync_account")!!.performClick()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        val username = dialog.findViewById<EditText>(R.id.username_edit)!!
        val password = dialog.findViewById<EditText>(R.id.password_edit)!!
        assertEquals("fixture-user", username.text.toString())
        assertEquals("fixture-password", password.text.toString())
        assertNotNull(password.transformationMethod)
        username.setText(""); password.setText("")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("", SyncServerPreferences.username(prefs))
        assertEquals("", SyncServerPreferences.password(prefs))
        assertEquals("", prefs.getString("username", null))
        assertEquals("", prefs.getString("password", null))
        SyncServerPreferences.migrate(prefs)
        assertEquals("", SyncServerPreferences.password(prefs))
    }

    @Test fun filterUpReturnsToSyncAndNextUpClosesTheStandaloneActivity() = page { activity, fragment, _ ->
        fragment.findPreference<Preference>(SyncFilterPrefs.PREF_FILTER_ENTRY)!!.performClick()
        activity.supportFragmentManager.executePendingTransactions()
        assertTrue(activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            is SettingsActivity.SyncFilterSettingsFragment)
        assertTrue(activity.onSupportNavigateUp())
        activity.supportFragmentManager.executePendingTransactions()
        assertTrue(activity.supportFragmentManager.findFragmentById(R.id.settings_container)
            is SettingsActivity.SettingsFragment)
        assertFalse(activity.isFinishing)
        assertTrue(activity.onSupportNavigateUp())
        assertTrue(activity.isFinishing)
    }
}
