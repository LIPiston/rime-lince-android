/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

/** Pure rules for validating downloaded bytes and deciding whether cached packages are stale. */
internal object InAppUpdatePolicy {
    enum class FileKind { APK, PART, METADATA }

    data class CleanupFile(
        val name: String,
        val kind: FileKind,
        val targetVersion: String?,
        val sizeBytes: Long
    )

    data class CleanupDecision(
        val files: List<CleanupFile>,
        val totalBytes: Long,
        val targetVersion: String,
        val fingerprint: String
    )

    fun isVerifiedDownload(
        actualSize: Long,
        expectedSize: Long,
        actualSha256: String,
        expectedSha256: String?
    ): Boolean {
        if (actualSize <= 0L || (expectedSize > 0L && actualSize != expectedSize)) {
            return false
        }
        val expected = expectedSha256?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        return expected.equals(actualSha256, ignoreCase = true)
    }

    fun shouldIgnoreOffer(state: InAppUpdateState): Boolean =
        state is InAppUpdateState.Downloading ||
            state is InAppUpdateState.Verifying ||
            state is InAppUpdateState.ReadyToInstall ||
            state is InAppUpdateState.CleanupPending

    fun canStartDownload(state: InAppUpdateState): Boolean =
        state is InAppUpdateState.Available || state is InAppUpdateState.Error

    fun cleanupDecision(
        files: List<CleanupFile>,
        currentVersion: String,
        activeDownload: Boolean,
        deferredFingerprint: String? = null
    ): CleanupDecision? {
        if (activeDownload || files.isEmpty()) return null

        // A newer completed APK is still waiting for installation. Never offer to delete it.
        if (files.any { file ->
                file.kind == FileKind.APK && file.targetVersion != null &&
                    UpdateRepository.isNewerVersion(file.targetVersion, currentVersion)
            }
        ) return null

        val relevant = files.filter { file ->
            when (file.kind) {
                FileKind.APK -> file.targetVersion == null ||
                    !UpdateRepository.isNewerVersion(file.targetVersion, currentVersion)
                // Any leftover partial or metadata file with no live in-process download is stale.
                FileKind.PART, FileKind.METADATA -> true
            }
        }.sortedBy { it.name }
        if (relevant.isEmpty()) return null

        val targetVersion = relevant.firstNotNullOfOrNull { it.targetVersion } ?: currentVersion
        val fingerprint = buildString {
            append(currentVersion).append('|')
            relevant.forEach { append(it.name).append(':').append(it.sizeBytes).append(':').append(it.targetVersion.orEmpty()).append('|') }
        }
        if (fingerprint == deferredFingerprint) return null
        return CleanupDecision(
            files = relevant,
            totalBytes = relevant.sumOf { it.sizeBytes.coerceAtLeast(0L) },
            targetVersion = targetVersion,
            fingerprint = fingerprint
        )
    }
}
