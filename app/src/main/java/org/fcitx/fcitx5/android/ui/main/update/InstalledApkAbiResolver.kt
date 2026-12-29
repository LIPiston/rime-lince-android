/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import android.content.pm.ApplicationInfo
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

/** Determines the ABI(s) present in the installed base APK before selecting a release asset. */
internal object InstalledApkAbiResolver {
    data class Selection(
        val asset: ReleaseAsset,
        val matchedInstalledAbi: Boolean,
        val universal: Boolean,
        val selectedAbi: String?
    )

    private val knownAbis = setOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")

    fun installedAbis(applicationInfo: ApplicationInfo, supportedAbis: List<String>): List<String> {
        val fromApk = applicationInfo.sourceDir?.let(::abisInApk).orEmpty()
        if (fromApk.isNotEmpty()) return ordered(fromApk, supportedAbis)
        val fromLibraryDirectory = normalizeAbi(File(applicationInfo.nativeLibraryDir.orEmpty()).name)
        return if (fromLibraryDirectory != null) listOf(fromLibraryDirectory) else emptyList()
    }

    private fun abisInApk(sourcePath: String): List<String> = runCatching {
        ZipFile(sourcePath).use { zip ->
            zip.entries().asSequence().mapNotNull { entry ->
                if (entry.isDirectory) return@mapNotNull null
                val parts = entry.name.split('/')
                if (parts.size < 3 || parts[0] != "lib") return@mapNotNull null
                normalizeAbi(parts[1])
            }.distinct().toList()
        }
    }.getOrDefault(emptyList())

    private fun ordered(found: List<String>, supportedAbis: List<String>): List<String> =
        (supportedAbis.mapNotNull(::normalizeAbi).filter { it in found } + found).distinct()

    private fun normalizeAbi(value: String): String? = when (value.lowercase(Locale.ROOT)) {
        "arm64-v8a", "arm64" -> "arm64-v8a"
        "armeabi-v7a", "armeabi", "arm" -> "armeabi-v7a"
        "x86" -> "x86"
        "x86_64", "x64" -> "x86_64"
        else -> null
    }

    /**
     * Pure selection logic: single-ABI installations are pinned to that ABI; multi-ABI APKs
     * prefer a universal asset, then the device's supported-ABI order. If nothing matches,
     * the legacy filter's first APK is returned and the caller can show the fallback state.
     */
    fun selectAssetForInstalledAbis(
        assets: List<ReleaseAsset>,
        installedAbis: List<String>,
        supportedAbis: List<String>
    ): Selection? {
        val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        if (apks.isEmpty()) return null
        val universal = apks.firstOrNull { it.name.endsWith("-universal.apk", ignoreCase = true) }
        if (installedAbis.size > 1 && universal != null) {
            return Selection(universal, matchedInstalledAbi = true, universal = true, selectedAbi = null)
        }

        val installed = installedAbis.mapNotNull(::normalizeAbi).distinct()
        val abiOrder = if (installed.size <= 1) installed else {
            (supportedAbis.mapNotNull(::normalizeAbi).filter { it in installed } + installed).distinct()
        }
        for (abi in abiOrder) {
            val match = apks.firstOrNull { it.name.endsWith("-$abi.apk", ignoreCase = true) }
            if (match != null) {
                return Selection(match, matchedInstalledAbi = true, universal = false, selectedAbi = abi)
            }
        }

        // This is deliberately explicit and visible to the caller; do not imply that a
        // current-ABI match was found when falling back to the old device-order filter.
        val fallback = UpdateAbiFilter.filter(apks, supportedAbis) { it.name }.firstOrNull { asset ->
            supportedAbis.any { asset.name.endsWith("-$it.apk", ignoreCase = true) }
        } ?: apks.first()
        val fallbackAbi = supportedAbis.firstOrNull { fallback.name.endsWith("-$it.apk", ignoreCase = true) }
        return Selection(fallback, matchedInstalledAbi = false, universal = false, selectedAbi = fallbackAbi)
    }
}
