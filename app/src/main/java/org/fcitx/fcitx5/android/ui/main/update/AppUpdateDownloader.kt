/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import org.fcitx.fcitx5.android.R
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest

/** Shared DownloadManager, verification, and package-installer path for both update entry points. */
internal object AppUpdateDownloader {
    sealed interface EnqueueResult {
        data class Queued(val downloadId: Long) : EnqueueResult
        data class AlreadyDownloading(val downloadId: Long) : EnqueueResult
    }

    private val enqueueLock = Any()

    /** Call from an IO dispatcher. Downloads are kept in the app's external Downloads directory. */
    fun enqueue(context: Context, asset: ReleaseAsset, mirror: MirrorRule?): EnqueueResult = synchronized(enqueueLock) {
        UpdateDownloadStore.findInProgress(context, asset)?.let { return EnqueueResult.AlreadyDownloading(it) }
        val url = runCatching { UpdateRepository.applyMirror(asset.browserDownloadUrl, mirror) }
            .getOrDefault(asset.browserDownloadUrl)
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(asset.name)
            .setDescription(context.getString(R.string.update_auto_download_description))
            .setMimeType("application/vnd.android.package-archive")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI or DownloadManager.Request.NETWORK_MOBILE)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(
                context,
                Environment.DIRECTORY_DOWNLOADS,
                UpdateDownloadStore.destinationName(asset.name)
            )
        val manager = context.getSystemService(DownloadManager::class.java)
        val id = manager.enqueue(request)
        try {
            UpdateDownloadStore.remember(context, UpdateDownloadStore.Record(
                asset = asset,
                downloadId = id,
                release = UpdateDownloadStore.releaseIdentity(context, asset)
            ))
        } catch (failure: Throwable) {
            manager.remove(id)
            throw failure
        }
        EnqueueResult.Queued(id)
    }

    /** Call from an IO dispatcher. Verifies bytes before making a private installer-readable copy. */
    fun prepareForInstall(
        context: Context,
        asset: ReleaseAsset,
        downloadId: Long? = null,
        fallbackUri: Uri? = null
    ): File {
        if (downloadId != null) {
            val owned = UpdateDownloadStore.completedDownload(context, downloadId)
            if (owned != null && owned.record.asset == asset) {
                UpdateDownloadStore.verifiedInstallFile(context, downloadId)?.let { file ->
                    if (verifyFile(file, asset, owned.record.sha256)) return file
                }
                val manager = context.getSystemService(DownloadManager::class.java)
                val destination = privateDestination(context, downloadId, asset)
                val digestAndSize = manager.openDownloadedFile(downloadId).use { descriptor ->
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                        copyAndVerify(input, destination, asset)
                    }
                }
                UpdateDownloadStore.rememberVerified(context, owned.record, owned.uri, digestAndSize.first, destination)
                return destination
            }
            if (fallbackUri == null) throw IOException("Update download is not a successful app-owned download")
        }
        val uri = fallbackUri ?: throw IOException("Update download URI is missing")
        val destination = privateDestination(context, System.currentTimeMillis(), asset)
        val input = when (uri.scheme) {
            "file" -> FileInputStream(File(uri.path.orEmpty()))
            "content" -> context.contentResolver.openInputStream(uri)
            else -> null
        } ?: throw IOException("Update download cannot be opened")
        copyAndVerify(input, destination, asset)
        return destination
    }

    fun installerIntent(context: Context, apk: File): Intent {
        require(apk.isFile) { "Verified update APK no longer exists" }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun privateDestination(context: Context, id: Long, asset: ReleaseAsset): File {
        val directory = File(context.filesDir, "update_packages").apply { mkdirs() }
        if (!directory.isDirectory) throw IOException("Could not create update package directory")
        val safeName = UpdateDownloadStore.destinationName(asset.name)
        return File(directory, "$id-$safeName")
    }

    private fun verifyFile(file: File, asset: ReleaseAsset, previouslyVerifiedHash: String?): Boolean {
        if (!file.isFile || (asset.sizeBytes > 0 && file.length() != asset.sizeBytes)) return false
        val expected = asset.sha256?.trim()?.takeIf { it.isNotEmpty() }
            ?: previouslyVerifiedHash?.takeIf { it.isNotBlank() }
            ?: return true
        return runCatching { DownloadFiles.digest(file) == expected.lowercase() }.getOrDefault(false)
    }

    /** Writes to a temporary sibling and atomically replaces its final path after verification. */
    private fun copyAndVerify(input: java.io.InputStream, destination: File, asset: ReleaseAsset): Pair<String, Long> {
        val temp = File(destination.parentFile, destination.name + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            input.use { source ->
                temp.outputStream().buffered().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > DownloadFiles.MAX_BYTES) throw IOException("Update APK exceeds size limit")
                        digest.update(buffer, 0, count)
                        output.write(buffer, 0, count)
                    }
                }
            }
            if (total <= 0 || (asset.sizeBytes > 0 && total != asset.sizeBytes)) {
                throw IOException("Update APK size does not match the release manifest")
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            val expected = asset.sha256?.trim()?.takeIf { it.isNotEmpty() }
            if (expected != null && !expected.equals(hash, ignoreCase = true)) {
                throw IOException("Update APK SHA-256 does not match the release manifest")
            }
            if (!temp.renameTo(destination)) throw IOException("Could not finalize verified update APK")
            return hash to total
        } catch (failure: Throwable) {
            temp.delete()
            destination.delete()
            throw failure
        }
    }
}
