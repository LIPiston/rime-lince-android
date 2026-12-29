/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.update

import android.app.Application
import androidx.preference.PreferenceManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class UpdateRepositoryLatestReleaseTest {

    @Test
    fun parsesStableVersionManifestJson() {
        val json = """
            {
              "tagName": "v1.2.3",
              "releaseName": "Lince 1.2.3",
              "releaseBody": "Release notes",
              "draft": false,
              "prerelease": false,
              "publishedAt": 1798300000000,
              "assets": [
                {
                  "name": "rime-lince-arm64-v8a-release.apk",
                  "browserDownloadUrl": "https://github.com/LIPiston/rime-lince-android/releases/download/v1.2.3/rime-lince-arm64-v8a-release.apk",
                  "sizeBytes": 123456,
                  "sha256": "AABBCC"
                }
              ]
            }
        """.trimIndent()
        val info = UpdateRepository.parseLatestReleaseJson(json)
        assertEquals("v1.2.3", info.tagName)
        assertEquals("Lince 1.2.3", info.releaseName)
        assertEquals("Release notes", info.releaseBody)
        assertEquals(1, info.assets.size)
        assertEquals("aabbcc", info.assets[0].sha256)
        assertEquals(123456L, info.assets[0].sizeBytes)
        assertEquals(1798300000000L, info.publishedAt)
    }

    @Test
    fun versionManifestUrlUsesFixedLatestDownloadPathAndMirrorsCleanly() {
        val url = UpdateRepository.versionManifestUrl("https://github.com/LIPiston/rime-lince-android")
        assertEquals(
            "https://github.com/LIPiston/rime-lince-android/releases/latest/download/version.json",
            url
        )
        assertEquals(
            "https://gh-proxy.com/$url",
            UpdateRepository.applyMirror(url, UpdatePrefs.DEFAULT_GH_PROXY_MIRROR)
        )
    }

    @Test(expected = UpdateRepository.NoStableReleaseException::class)
    fun rejectsPrerelease() {
        UpdateRepository.parseLatestReleaseJson(
            """{"tagName":"v1.2.3-rc1","draft":false,"prerelease":true,"assets":[]}"""
        )
    }

    @Test(expected = UpdateRepository.NoStableReleaseException::class)
    fun rejectsDraft() {
        UpdateRepository.parseLatestReleaseJson(
            """{"tagName":"v1.2.3","draft":true,"prerelease":false,"assets":[]}"""
        )
    }

    @Test(expected = UpdateRepository.NoStableReleaseException::class)
    fun rejectsPrereleaseTagEvenWhenManifestFlagIsIncorrect() {
        UpdateRepository.parseLatestReleaseJson(
            """{"tagName":"v1.2.3-rc.1","draft":false,"prerelease":false,"assets":[]}"""
        )
    }

    @Test
    fun versionComparisonRequiresStableTagAndTreatsStableAsNewerThanSamePrerelease() {
        assertTrue(UpdateRepository.isNewerVersion("v1.2.4", "1.2.3-debug"))
        assertTrue(UpdateRepository.isNewerVersion("v1.2.3", "1.2.3-rc.1-debug"))
        assertTrue(UpdateRepository.isNewerVersion("v1.2.3-hotfix.1", "1.2.3-debug"))
        assertTrue(!UpdateRepository.isNewerVersion("v1.2.4-rc.1", "1.2.3-debug", 9_999L, 1L,
            "app-v1.2.4.apk"))
        assertTrue(!UpdateRepository.isNewerVersion("unknown", "1.2.3-debug", 9_999L, 1L))
    }

    @Test
    fun defaultGhProxyMirrorTransformsGithubUrlAndIsValid() {
        val rule = UpdatePrefs.DEFAULT_GH_PROXY_MIRROR
        assertEquals(
            UpdateRepository.MirrorRuleValidation.VALID,
            UpdateRepository.validateMirrorRule(rule.pattern, rule.replacement)
        )
        val raw = "https://github.com/LIPiston/rime-lince-android/releases/download/v1.2.3/app-arm64-v8a-release.apk"
        assertEquals(
            "https://gh-proxy.com/$raw",
            UpdateRepository.applyMirror(raw, rule)
        )
    }

    @Test
    fun loadMirrorRulesDefaultsToGhProxyAndRespectsExplicitEmptyList() {
        val context = RuntimeEnvironment.getApplication()
        PreferenceManager.getDefaultSharedPreferences(context).edit().clear().commit()
        val defaults = UpdatePrefs.loadMirrorRules(context)
        assertEquals(listOf(UpdatePrefs.DEFAULT_GH_PROXY_MIRROR), defaults)

        UpdatePrefs.saveMirrorRules(context, emptyList())
        assertTrue(UpdatePrefs.loadMirrorRules(context).isEmpty())
    }

    @Test
    fun etagValidatorsAreScopedToTheirManifestRoute() {
        val context = RuntimeEnvironment.getApplication()
        val direct = "https://github.com/owner/repo/releases/latest/download/version.json"
        val mirror = "https://gh-proxy.com/$direct"
        val directRelease = ReleaseInfo("v1.0.0", "direct", "", emptyList())
        val mirrorRelease = ReleaseInfo("v2.0.0", "mirror", "", emptyList())
        UpdatePrefs.saveReleaseRouteCache(context, direct, directRelease, "direct-tag")
        UpdatePrefs.saveReleaseRouteCache(context, mirror, mirrorRelease, "mirror-tag")
        assertEquals("direct-tag", UpdatePrefs.loadReleaseRouteCache(context, direct)?.etag)
        assertEquals(directRelease, UpdatePrefs.loadReleaseRouteCache(context, direct)?.release)
        assertEquals("mirror-tag", UpdatePrefs.loadReleaseRouteCache(context, mirror)?.etag)
        assertEquals(mirrorRelease, UpdatePrefs.loadReleaseRouteCache(context, mirror)?.release)
    }

    @Test
    fun weeklyCheckThrottleAllowsFirstRunAndAfterSevenDaysOnly() {
        val now = 1_800_000_000_000L
        assertTrue(UpdateRepository.shouldRunWeeklyCheck(0L, now))
        assertTrue(!UpdateRepository.shouldRunWeeklyCheck(now - 6L * 24 * 60 * 60 * 1000L, now))
        assertTrue(UpdateRepository.shouldRunWeeklyCheck(now - UpdateRepository.WEEKLY_CHECK_INTERVAL_MS, now))
        // Clock rollback should not permanently suppress updates.
        assertTrue(UpdateRepository.shouldRunWeeklyCheck(now + 10_000L, now))
    }
}
