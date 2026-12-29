/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InAppUpdatePolicyTest {
    @Test
    fun installedSameOrHigherVersionMakesCompletedApkEligibleForCleanup() {
        val same = InAppUpdatePolicy.cleanupDecision(
            listOf(file("same.apk", InAppUpdatePolicy.FileKind.APK, "v2.0.0", 100)), "2.0.0", false
        )
        val older = InAppUpdatePolicy.cleanupDecision(
            listOf(file("old.apk", InAppUpdatePolicy.FileKind.APK, "v1.5.0", 80)), "2.0.0", false
        )
        assertEquals("v2.0.0", same?.targetVersion)
        assertEquals("v1.5.0", older?.targetVersion)
    }

    @Test
    fun newerUninstalledPackageRemainsAvailableForInstall() {
        val decision = InAppUpdatePolicy.cleanupDecision(
            listOf(file("pending.apk", InAppUpdatePolicy.FileKind.APK, "v2.1.0", 120)), "2.0.0", false
        )
        assertNull(decision)
    }

    @Test
    fun activeDownloadSuppressesCleanupAndOrphanPartialIsStaleWithoutOne() {
        val partial = listOf(file("update.part", InAppUpdatePolicy.FileKind.PART, "v1.0.0", 50))
        assertNull(InAppUpdatePolicy.cleanupDecision(partial, "2.0.0", activeDownload = true))
        assertEquals(50L, InAppUpdatePolicy.cleanupDecision(partial, "2.0.0", activeDownload = false)?.totalBytes)
    }

    @Test
    fun emptyDirectoryDoesNotCreateCleanupCard() {
        assertNull(InAppUpdatePolicy.cleanupDecision(emptyList(), "2.0.0", activeDownload = false))
    }

    @Test
    fun dismissedBatchStaysHiddenUntilItsFingerprintChanges() {
        val files = listOf(file("old.apk", InAppUpdatePolicy.FileKind.APK, "v1.0.0", 10))
        val first = requireNotNull(InAppUpdatePolicy.cleanupDecision(files, "2.0.0", false))
        assertNull(InAppUpdatePolicy.cleanupDecision(files, "2.0.0", false, first.fingerprint))
        assertTrue(InAppUpdatePolicy.cleanupDecision(files, "2.1.0", false, first.fingerprint) != null)
    }

    @Test
    fun downloadedBytesRequirePositiveMatchingSizeAndOptionalHash() {
        assertFalse(InAppUpdatePolicy.isVerifiedDownload(0, 10, "abc", null))
        assertFalse(InAppUpdatePolicy.isVerifiedDownload(9, 10, "abc", "abc"))
        assertFalse(InAppUpdatePolicy.isVerifiedDownload(10, 10, "abc", "def"))
        assertTrue(InAppUpdatePolicy.isVerifiedDownload(10, 10, "ABC", "abc"))
        assertTrue(InAppUpdatePolicy.isVerifiedDownload(10, 0, "abc", null))
    }

    @Test
    fun stateMachineIgnoresDuplicateOffersAndOnlyStartsFromAvailableOrError() {
        val release = ReleaseInfo("v2.0.0", "", "", emptyList())
        val asset = ReleaseAsset("app-arm64-v8a.apk", "https://example.invalid/app.apk", 10, null)
        val available = InAppUpdateState.Available(release,
            InstalledApkAbiResolver.Selection(asset, true, false, "arm64-v8a"), null)
        val downloading = InAppUpdateState.Downloading(release, asset, 1, 10, 1)
        val verifying = InAppUpdateState.Verifying(release, asset)
        val ready = InAppUpdateState.ReadyToInstall(release, asset, java.io.File("app.apk"))

        assertTrue(InAppUpdatePolicy.canStartDownload(available))
        assertTrue(InAppUpdatePolicy.canStartDownload(InAppUpdateState.Error(release, asset, "failed")))
        assertFalse(InAppUpdatePolicy.canStartDownload(InAppUpdateState.Hidden))
        assertTrue(InAppUpdatePolicy.shouldIgnoreOffer(downloading))
        assertTrue(InAppUpdatePolicy.shouldIgnoreOffer(verifying))
        assertTrue(InAppUpdatePolicy.shouldIgnoreOffer(ready))
        assertFalse(InAppUpdatePolicy.shouldIgnoreOffer(available))
    }

    private fun file(name: String, kind: InAppUpdatePolicy.FileKind, targetVersion: String?, size: Long) =
        InAppUpdatePolicy.CleanupFile(name, kind, targetVersion, size)
}
