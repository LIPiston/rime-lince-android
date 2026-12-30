/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import android.app.Application
import androidx.preference.PreferenceManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class UpdateDownloadMirrorPreferenceTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val asset = ReleaseAsset("fixture-arm64-v8a.apk", "https://github.com/owner/repo/releases/download/v9.0.0/fixture.apk", 1L, "a".repeat(64))
    private val release get() = ReleaseInfo("v9.0.0", "fixture", "", listOf(asset))
    private val selection get() = InstalledApkAbiResolver.Selection(asset, true, false, "arm64-v8a")

    @Before fun prepare() { PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit() }

    private suspend fun offer(): InAppUpdateState.Available {
        InAppUpdateManager.offer(context, release, selection, force = true)
        return InAppUpdateManager.state.value as InAppUpdateState.Available
    }

    @Test fun anUnconfiguredUpdateOfferUsesGhProxyAfterTheFirstManifestHasBeenCached() = runBlocking {
        UpdatePrefs.saveLastAutoCheckAttemptAt(context, 1000L)
        assertEquals(UpdatePrefs.DEFAULT_GH_PROXY_MIRROR.id, UpdatePrefs.loadSelectedMirrorId(context))
        UpdatePrefs.saveReleaseCache(context, release)
        val offered = offer()
        assertEquals(UpdatePrefs.DEFAULT_GH_PROXY_MIRROR, offered.mirrorChoice)
        assertEquals("https://gh-proxy.com/${asset.browserDownloadUrl}",
            UpdateRepository.applyMirror(asset.browserDownloadUrl, offered.mirrorChoice))
        assertEquals(UpdatePrefs.DEFAULT_GH_PROXY_MIRROR.id, UpdatePrefs.loadSelectedMirrorId(context))
    }

    @Test fun togglingToDirectPersistsAcrossOffersInsteadOfReapplyingTheDefault() = runBlocking {
        offer()
        InAppUpdateManager.toggleMirror(context)
        assertNull(UpdatePrefs.loadSelectedMirrorId(context))
        assertTrue(PreferenceManager.getDefaultSharedPreferences(context).contains("update_selected_mirror_v1"))
        assertNull(offer().mirrorChoice)
        InAppUpdateManager.toggleMirror(context)
        assertEquals(UpdatePrefs.DEFAULT_GH_PROXY_MIRROR, offer().mirrorChoice)
    }

    @Test fun savedCustomMirrorAndLegacyDirectRuleListsKeepTheirChoices() = runBlocking {
        val custom = MirrorRule("saved", "saved", "^https://github\\.com/", "https://mirror.example/")
        UpdatePrefs.saveMirrorRules(context, listOf(custom))
        assertNull(offer().mirrorChoice)
        UpdatePrefs.saveSelectedMirrorId(context, custom.id)
        assertEquals(custom, offer().mirrorChoice)
        assertEquals(custom.id, UpdatePrefs.loadSelectedMirrorId(context))
        UpdatePrefs.saveSelectedMirrorId(context, null)
        assertNull(offer().mirrorChoice)
        assertEquals(listOf(custom), UpdatePrefs.loadMirrorRules(context))
    }

    @Test fun legacyDirectWithAnExistingUpdateCacheIsPreservedWithoutAMirrorKey() = runBlocking {
        UpdatePrefs.saveReleaseCache(context, release)
        assertFalse(PreferenceManager.getDefaultSharedPreferences(context).contains("update_selected_mirror_v1"))
        assertNull(offer().mirrorChoice)
        assertTrue(PreferenceManager.getDefaultSharedPreferences(context).contains("update_selected_mirror_v1"))
        assertNull(offer().mirrorChoice)
    }

    @Test fun anExplicitEmptyRuleListIsNotReplacedByTheBuiltinMirror() = runBlocking {
        UpdatePrefs.saveMirrorRules(context, emptyList())
        assertNull(offer().mirrorChoice)
        assertTrue(UpdatePrefs.loadMirrorRules(context).isEmpty())
    }
}
