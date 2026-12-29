/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import android.app.Application
import android.content.pm.ApplicationInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class InstalledApkAbiResolverTest {
    private fun asset(name: String) = ReleaseAsset(name, "https://example.invalid/$name", 100L, null)

    @Test
    fun installedApkZipOverridesArm64DevicePrimaryAbi() {
        val apk = File(RuntimeEnvironment.getApplication().cacheDir, "installed-v7a-test.apk")
        try {
            ZipOutputStream(apk.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("lib/armeabi-v7a/libdirect-rime.so"))
                zip.write(byteArrayOf(1))
                zip.closeEntry()
            }
            val info = ApplicationInfo().apply {
                sourceDir = apk.path
                nativeLibraryDir = "/data/app/lib/arm64-v8a"
            }
            assertEquals(listOf("armeabi-v7a"), InstalledApkAbiResolver.installedAbis(
                info, listOf("arm64-v8a", "armeabi-v7a")
            ))
        } finally {
            apk.delete()
        }
    }

    @Test
    fun arm64DeviceWithInstalledV7aPackageSelectsV7aAsset() {
        val assets = listOf(asset("lince-arm64-v8a.apk"), asset("lince-armeabi-v7a.apk"))
        val selected = InstalledApkAbiResolver.selectAssetForInstalledAbis(
            assets, listOf("armeabi-v7a"), listOf("arm64-v8a", "armeabi-v7a")
        )
        assertEquals("lince-armeabi-v7a.apk", selected?.asset?.name)
        assertTrue(selected?.matchedInstalledAbi == true)
        assertEquals("armeabi-v7a", selected?.selectedAbi)
    }

    @Test
    fun universalInstalledPackagePrefersUniversalAsset() {
        val assets = listOf(asset("lince-arm64-v8a.apk"), asset("lince-universal.apk"), asset("lince-armeabi-v7a.apk"))
        val selected = InstalledApkAbiResolver.selectAssetForInstalledAbis(
            assets, listOf("arm64-v8a", "armeabi-v7a"), listOf("arm64-v8a", "armeabi-v7a")
        )
        assertEquals("lince-universal.apk", selected?.asset?.name)
        assertTrue(selected?.universal == true)
    }

    @Test
    fun singleInstalledAbiSelectsExactAssetRegardlessOfDevicePrimaryAbi() {
        val assets = listOf(asset("lince-arm64-v8a.apk"), asset("lince-x86_64.apk"))
        val selected = InstalledApkAbiResolver.selectAssetForInstalledAbis(
            assets, listOf("x86_64"), listOf("arm64-v8a", "x86_64")
        )
        assertEquals("lince-x86_64.apk", selected?.asset?.name)
        assertTrue(selected?.matchedInstalledAbi == true)
    }

    @Test
    fun noInstalledAbiMatchFallsBackAndMarksItAsUnmatched() {
        val assets = listOf(asset("lince-x86.apk"), asset("lince-x86_64.apk"))
        val selected = InstalledApkAbiResolver.selectAssetForInstalledAbis(
            assets, listOf("armeabi-v7a"), listOf("arm64-v8a", "x86_64")
        )
        assertNotNull(selected)
        assertEquals("lince-x86_64.apk", selected?.asset?.name)
        assertFalse(selected?.matchedInstalledAbi == true)
    }

    @Test
    fun nonApkAssetsAreNeverSelected() {
        val assets = listOf(asset("release-notes.txt"), asset("checksums.json"), asset("lince-x86.apk"))
        val selected = InstalledApkAbiResolver.selectAssetForInstalledAbis(
            assets, listOf("x86"), listOf("x86")
        )
        assertEquals("lince-x86.apk", selected?.asset?.name)
        assertTrue(InstalledApkAbiResolver.selectAssetForInstalledAbis(
            assets.filterNot { it.name.endsWith(".apk") }, emptyList(), listOf("x86")
        ) == null)
    }
}
