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
    fun parsesStableLatestReleaseObject() {
        val json = """
            {
              "tag_name": "v1.2.3",
              "name": "Lince 1.2.3",
              "body": "Release notes",
              "draft": false,
              "prerelease": false,
              "published_at": "2026-12-27T00:00:00Z",
              "assets": [
                {
                  "name": "rime-lince-arm64-v8a-release.apk",
                  "browser_download_url": "https://github.com/LIPiston/rime-lince-android/releases/download/v1.2.3/rime-lince-arm64-v8a-release.apk",
                  "size": 123456,
                  "digest": "sha256:AABBCC"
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
        assertTrue(info.publishedAt != null)
    }

    @Test(expected = UpdateRepository.NoStableReleaseException::class)
    fun rejectsPrerelease() {
        UpdateRepository.parseLatestReleaseJson(
            """{"tag_name":"v1.2.3-rc1","draft":false,"prerelease":true,"assets":[]}"""
        )
    }

    @Test(expected = UpdateRepository.NoStableReleaseException::class)
    fun rejectsDraft() {
        UpdateRepository.parseLatestReleaseJson(
            """{"tag_name":"v1.2.3","draft":true,"prerelease":false,"assets":[]}"""
        )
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
    fun weeklyCheckThrottleAllowsFirstRunAndAfterSevenDaysOnly() {
        val now = 1_800_000_000_000L
        assertTrue(UpdateRepository.shouldRunWeeklyCheck(0L, now))
        assertTrue(!UpdateRepository.shouldRunWeeklyCheck(now - 6L * 24 * 60 * 60 * 1000L, now))
        assertTrue(UpdateRepository.shouldRunWeeklyCheck(now - UpdateRepository.WEEKLY_CHECK_INTERVAL_MS, now))
        // Clock rollback should not permanently suppress updates.
        assertTrue(UpdateRepository.shouldRunWeeklyCheck(now + 10_000L, now))
    }
}
