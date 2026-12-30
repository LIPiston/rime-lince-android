/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import android.app.Application
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class UpdateCheckPolicyTest {
    @Test
    fun updateChecksAreDisabledOnlyForDebugOrUnavailableRepositories() {
        assertFalse(UpdateCheckPolicy.checksEnabled(isDebugBuild = true, appUpdatesEnabled = true))
        assertFalse(UpdateCheckPolicy.checksEnabled(isDebugBuild = false, appUpdatesEnabled = false))
        assertTrue(UpdateCheckPolicy.checksEnabled(isDebugBuild = false, appUpdatesEnabled = true))
    }

    @Test
    fun weeklyScheduleAndFailureBackoffAreIndependent() {
        val now = 1_800_000_000_000L
        assertTrue(UpdateCheckPolicy.shouldRun(0L, 0L, now))
        assertFalse(UpdateCheckPolicy.shouldRun(now - 2L * 24 * 60 * 60 * 1000, now - 2L * 24 * 60 * 60 * 1000, now))
        assertTrue(UpdateCheckPolicy.shouldRun(now - UpdateRepository.WEEKLY_CHECK_INTERVAL_MS,
            now - UpdateRepository.WEEKLY_CHECK_INTERVAL_MS, now))
        val failedAt = now - 5L * 60L * 60L * 1000L
        assertFalse(UpdateCheckPolicy.shouldRun(now - UpdateRepository.WEEKLY_CHECK_INTERVAL_MS, failedAt, now))
        assertTrue(UpdateCheckPolicy.shouldRun(now - UpdateRepository.WEEKLY_CHECK_INTERVAL_MS,
            now - UpdateCheckPolicy.FAILURE_RETRY_INTERVAL_MS, now))
        assertTrue(UpdateCheckPolicy.shouldRun(now, now + 1L, now)) // wall-clock rollback
    }

    @Test
    fun ignoredVersionsAndDownloadDeduplicationHaveStableActions() {
        assertTrue(UpdateCheckPolicy.shouldOfferUpdate(true, "v2.0.0", null))
        assertFalse(UpdateCheckPolicy.shouldOfferUpdate(true, "v2.0.0", "v2.0.0"))
        assertFalse(UpdateCheckPolicy.shouldOfferUpdate(false, "v2.0.0", null))
        assertEquals(UpdateCheckPolicy.DownloadAction.INSTALL,
            UpdateCheckPolicy.downloadAction(isVerifiedDownloadAvailable = true, isDownloadInProgress = true))
        assertEquals(UpdateCheckPolicy.DownloadAction.ALREADY_DOWNLOADING,
            UpdateCheckPolicy.downloadAction(isVerifiedDownloadAvailable = false, isDownloadInProgress = true))
        assertEquals(UpdateCheckPolicy.DownloadAction.DOWNLOAD,
            UpdateCheckPolicy.downloadAction(isVerifiedDownloadAvailable = false, isDownloadInProgress = false))
    }

    @Test
    fun concurrentAutomaticChecksEnterOnlyOnce() {
        val gate = UpdateCheckPolicy.InFlightGate()
        val workers = 24
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(workers)
        try {
            val results = (0 until workers).map {
                pool.submit<Boolean> { start.await(); gate.tryEnter() }
            }
            start.countDown()
            assertEquals(1, results.count { it.get() })
        } finally {
            gate.leave()
            pool.shutdownNow()
        }
    }

    @Test
    fun notificationRoutesToInstallerOrUnknownSourcesSettings() {
        assertEquals(UpdateCheckPolicy.InstallRoute.START_INSTALLER,
            UpdateCheckPolicy.installRoute(canRequestPackageInstalls = true))
        assertEquals(UpdateCheckPolicy.InstallRoute.OPEN_UNKNOWN_SOURCES_SETTINGS,
            UpdateCheckPolicy.installRoute(canRequestPackageInstalls = false))
    }

    @Test
    fun sharedInstallerIntentUsesFileProviderAndPackageArchiveMimeType() {
        val context = RuntimeEnvironment.getApplication()
        val directory = File(context.filesDir, "update_packages").apply { mkdirs() }
        val apk = File(directory, "intent-route-test.apk").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        try {
            val intent: Intent = AppUpdateDownloader.installerIntent(context, apk)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("application/vnd.android.package-archive", intent.type)
            assertEquals("content", intent.data?.scheme)
            assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        } finally {
            apk.delete()
            directory.delete()
        }
    }
}
