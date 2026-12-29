/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.update

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Request
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.utils.Const
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

internal sealed interface InAppUpdateState {
    data object Hidden : InAppUpdateState
    data class Available(
        val release: ReleaseInfo,
        val selection: InstalledApkAbiResolver.Selection,
        val mirrorChoice: MirrorRule?,
        val downloadedExistingReady: Boolean = false
    ) : InAppUpdateState
    data class Downloading(
        val release: ReleaseInfo,
        val asset: ReleaseAsset,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long
    ) : InAppUpdateState
    data class Verifying(val release: ReleaseInfo, val asset: ReleaseAsset) : InAppUpdateState
    data class ReadyToInstall(val release: ReleaseInfo, val asset: ReleaseAsset, val apkFile: File) : InAppUpdateState
    data class Error(val release: ReleaseInfo, val asset: ReleaseAsset, val message: String) : InAppUpdateState
    data class CleanupPending(val files: List<File>, val totalBytes: Long, val targetVersion: String) : InAppUpdateState
}

/** Process singleton: downloads and their observable progress survive page and view recreation. */
internal object InAppUpdateManager {
    private const val META_EXTENSION = ".json"
    private const val DEFERRED_CLEANUP_KEY = "in_app_update_cleanup_deferred_v1"
    private const val DOWNLOAD_LIMIT_BYTES = 512L * 1024L * 1024L
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val stateLock = Any()
    private val mutableState = MutableStateFlow<InAppUpdateState>(InAppUpdateState.Hidden)
    val state: StateFlow<InAppUpdateState> = mutableState.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var activeCall: Call? = null
    @Volatile private var downloadJob: Job? = null
    private var scope: CoroutineScope? = null
    private var generation = 0L
    private var currentOffer: InAppUpdateState.Available? = null
    private var errorOffer: InAppUpdateState.Error? = null
    private var deferredCleanupFingerprint: String? = null
    @Volatile private var cleanupFingerprintForPending: String? = null

    @Serializable
    private data class PackageMetadata(
        val tagName: String,
        val assetName: String,
        val sizeBytes: Long,
        val sha256: String
    )

    private data class PackagePaths(val apk: File, val part: File, val metadata: File)

    fun initialize(context: Context) = synchronized(stateLock) {
        val application = context.applicationContext
        if (appContext !== application) {
            appContext = application
            scope?.cancel()
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            deferredCleanupFingerprint = PreferenceManager.getDefaultSharedPreferences(application)
                .getString(DEFERRED_CLEANUP_KEY, null)
        }
    }

    suspend fun offer(
        context: Context,
        release: ReleaseInfo,
        selection: InstalledApkAbiResolver.Selection,
        force: Boolean = false
    ) {
        initialize(context)
        if (isDownloadBusy(mutableState.value) || (!force && InAppUpdatePolicy.shouldIgnoreOffer(mutableState.value))) return
        val preferredMirror = UpdatePrefs.loadSelectedMirrorId(context)?.let { id ->
            UpdatePrefs.loadMirrorRules(context).firstOrNull { it.id == id }
        }
        val available = InAppUpdateState.Available(release, selection, preferredMirror)
        synchronized(stateLock) {
            if (isDownloadBusy(mutableState.value) || (!force && InAppUpdatePolicy.shouldIgnoreOffer(mutableState.value))) return
            currentOffer = available
            errorOffer = null
        }
        val existing = withContext(Dispatchers.IO) { findVerifiedExisting(context.applicationContext, release, selection.asset) }
        synchronized(stateLock) {
            if (isDownloadBusy(mutableState.value) || (!force && InAppUpdatePolicy.shouldIgnoreOffer(mutableState.value))) return
            mutableState.value = existing?.let { InAppUpdateState.ReadyToInstall(release, selection.asset, it) } ?: available
        }
    }

    fun launchBackground(context: Context, block: suspend () -> Unit): Job {
        initialize(context)
        return requireNotNull(scope).launch { block() }
    }

    fun startDownload(context: Context) {
        initialize(context)
        val base = synchronized(stateLock) {
            when (val current = mutableState.value) {
                is InAppUpdateState.Available -> current.also { currentOffer = it }
                is InAppUpdateState.Error -> currentOffer ?: return
                else -> return
            }
        }
        val token: Long
        synchronized(stateLock) {
            if (!InAppUpdatePolicy.canStartDownload(mutableState.value)) return
            token = ++generation
            errorOffer = null
            mutableState.value = InAppUpdateState.Downloading(base.release, base.selection.asset, 0L,
                base.selection.asset.sizeBytes.coerceAtLeast(0L), 0L)
            downloadJob = requireNotNull(scope).launch { download(token, base) }
        }
    }

    fun retry(context: Context) {
        initialize(context)
        synchronized(stateLock) {
            val error = mutableState.value as? InAppUpdateState.Error ?: return
            errorOffer = error
            mutableState.value = currentOffer ?: return
        }
        startDownload(context)
    }

    fun cancelDownload() {
        val job: Job?
        val call: Call?
        synchronized(stateLock) {
            if (mutableState.value !is InAppUpdateState.Downloading && mutableState.value !is InAppUpdateState.Verifying) return
            generation++
            job = downloadJob
            call = activeCall
            downloadJob = null
            activeCall = null
            mutableState.value = currentOffer ?: InAppUpdateState.Hidden
        }
        call?.cancel()
        job?.cancel()
    }

    fun closeError() = synchronized(stateLock) {
        mutableState.value = currentOffer ?: InAppUpdateState.Hidden
        errorOffer = null
    }

    fun ignoreVersion(context: Context, tagName: String) {
        synchronized(stateLock) {
            if (mutableState.value is InAppUpdateState.Downloading || mutableState.value is InAppUpdateState.Verifying) return
            UpdatePrefs.saveIgnoredRelease(context.applicationContext, tagName)
            currentOffer = null
            errorOffer = null
            mutableState.value = InAppUpdateState.Hidden
        }
    }

    fun toggleMirror(context: Context) {
        synchronized(stateLock) {
            val current = mutableState.value as? InAppUpdateState.Available ?: return
            val mirrors = UpdatePrefs.loadMirrorRules(context.applicationContext)
            val next = when {
                current.mirrorChoice != null -> null
                mirrors.isEmpty() -> null
                else -> mirrors.firstOrNull { it.id == UpdatePrefs.loadSelectedMirrorId(context) } ?: mirrors.first()
            }
            UpdatePrefs.saveSelectedMirrorId(context.applicationContext, next?.id)
            val updated = current.copy(mirrorChoice = next)
            currentOffer = updated
            mutableState.value = updated
        }
    }

    fun install(activity: Activity, apk: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            try {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")))
            } catch (failure: ActivityNotFoundException) {
                Toast.makeText(activity, R.string.update_card_unknown_sources_unavailable, Toast.LENGTH_LONG).show()
            }
            return
        }
        try {
            activity.startActivity(AppUpdateDownloader.installerIntent(activity, apk))
        } catch (failure: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.update_card_install_unavailable, Toast.LENGTH_LONG).show()
        } catch (failure: Throwable) {
            Timber.w(failure, "Could not start update installer")
            Toast.makeText(activity, R.string.update_card_install_unavailable, Toast.LENGTH_LONG).show()
        }
    }

    fun deleteReady(context: Context) {
        initialize(context)
        val ready = mutableState.value as? InAppUpdateState.ReadyToInstall ?: return
        requireNotNull(scope).launch {
            withContext(Dispatchers.IO) { paths(context.applicationContext, ready.asset, ready.release.tagName).let { deleteGroup(it) } }
            synchronized(stateLock) {
                if (mutableState.value == ready) mutableState.value = InAppUpdateState.Hidden
            }
        }
    }

    fun refreshCleanup(context: Context) {
        initialize(context)
        synchronized(stateLock) {
            if (mutableState.value !is InAppUpdateState.Hidden && mutableState.value !is InAppUpdateState.CleanupPending) return
        }
        requireNotNull(scope).launch {
            val recoveredReady = withContext(Dispatchers.IO) { findPendingReady(context.applicationContext) }
            if (recoveredReady != null) {
                synchronized(stateLock) {
                    if (mutableState.value is InAppUpdateState.Hidden || mutableState.value is InAppUpdateState.CleanupPending) {
                        mutableState.value = recoveredReady
                    }
                }
                return@launch
            }
            val snapshot = withContext(Dispatchers.IO) { inspectCleanup(context.applicationContext) }
            synchronized(stateLock) {
                if (mutableState.value !is InAppUpdateState.Hidden && mutableState.value !is InAppUpdateState.CleanupPending) return@launch
                mutableState.value = snapshot?.let {
                    InAppUpdateState.CleanupPending(it.files, it.totalBytes, it.targetVersion)
                } ?: if (mutableState.value is InAppUpdateState.CleanupPending) InAppUpdateState.Hidden else mutableState.value
            }
        }
    }

    fun dismissCleanup(context: Context) {
        val pending = mutableState.value as? InAppUpdateState.CleanupPending ?: return
        val fingerprint = cleanupFingerprintForPending ?: return
        PreferenceManager.getDefaultSharedPreferences(context.applicationContext).edit {
            putString(DEFERRED_CLEANUP_KEY, fingerprint)
        }
        deferredCleanupFingerprint = fingerprint
        mutableState.value = InAppUpdateState.Hidden
    }

    fun cleanAll(context: Context, onComplete: (Long) -> Unit) {
        val pending = mutableState.value as? InAppUpdateState.CleanupPending ?: return
        requireNotNull(scope).launch {
            val released = withContext(Dispatchers.IO) {
                pending.files.sumOf { it.length().coerceAtLeast(0L) }.also { pending.files.forEach(File::delete) }
            }
            PreferenceManager.getDefaultSharedPreferences(context.applicationContext).edit { remove(DEFERRED_CLEANUP_KEY) }
            deferredCleanupFingerprint = null
            cleanupFingerprintForPending = null
            synchronized(stateLock) { if (mutableState.value == pending) mutableState.value = InAppUpdateState.Hidden }
            withContext(Dispatchers.Main) { onComplete(released) }
        }
    }

    private suspend fun download(token: Long, offer: InAppUpdateState.Available) {
        val context = requireNotNull(appContext)
        val asset = offer.selection.asset
        val paths = paths(context, asset, offer.release.tagName)
        var call: Call? = null
        try {
            if (!paths.apk.parentFile!!.isDirectory && !paths.apk.parentFile!!.mkdirs()) {
                throw IOException("Cannot create private update cache directory")
            }
            paths.part.delete()
            paths.metadata.delete()
            val rawUrl = runCatching { UpdateRepository.applyMirror(asset.browserDownloadUrl, offer.mirrorChoice) }
                .getOrDefault(asset.browserDownloadUrl)
            val request = Request.Builder().url(rawUrl)
                .header("User-Agent", UpdateRepository.USER_AGENT)
                .header("Accept-Encoding", "identity")
                .build()
            call = UpdateRepository.httpClientWithConfiguredHosts(context).newCall(request)
            synchronized(stateLock) {
                if (generation != token) throw CancellationException("Download superseded")
                activeCall = call
            }
            call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("Download HTTP ${response.code}")
                val body = response.body ?: throw IOException("Update download response is empty")
                val responseLength = body.contentLength().takeIf { it > 0L } ?: asset.sizeBytes.coerceAtLeast(0L)
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                var sampleBytes = 0L
                var sampleAt = System.nanoTime()
                val buffer = ByteArray(64 * 1024)
                body.byteStream().use { input ->
                    paths.part.outputStream().buffered().use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            downloaded += count
                            if (downloaded > DOWNLOAD_LIMIT_BYTES) throw IOException("Update APK exceeds size limit")
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                            val now = System.nanoTime()
                            if (now - sampleAt >= 180_000_000L || count == 0) {
                                val elapsedSec = (now - sampleAt) / 1_000_000_000.0
                                val speed = if (elapsedSec > 0.0) ((downloaded - sampleBytes) / elapsedSec).toLong() else 0L
                                publishProgress(token, offer, downloaded, responseLength, speed)
                                sampleAt = now
                                sampleBytes = downloaded
                            }
                        }
                        output.flush()
                    }
                }
                currentCoroutineContext().ensureActive()
                publishProgress(token, offer, downloaded, responseLength, 0L)
                synchronized(stateLock) {
                    if (generation == token) mutableState.value = InAppUpdateState.Verifying(offer.release, asset)
                }
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!InAppUpdatePolicy.isVerifiedDownload(downloaded, asset.sizeBytes, actualSha, asset.sha256)) {
                    throw IOException(verificationFailure(downloaded, asset, actualSha))
                }
                if (!paths.part.isFile || paths.part.length() != downloaded || downloaded <= 0L) {
                    throw IOException("Downloaded update package is missing or incomplete")
                }
                paths.apk.delete()
                if (!paths.part.renameTo(paths.apk)) throw IOException("Could not finalize verified update APK")
                writeMetadata(paths.metadata, PackageMetadata(offer.release.tagName, asset.name, downloaded, actualSha))
                synchronized(stateLock) {
                    if (generation == token) mutableState.value = InAppUpdateState.ReadyToInstall(offer.release, asset, paths.apk)
                }
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) {
                paths.part.delete()
                paths.apk.delete()
                paths.metadata.delete()
            }
            synchronized(stateLock) {
                if (generation == token) mutableState.value = currentOffer ?: InAppUpdateState.Hidden
            }
            throw cancelled
        } catch (failure: Throwable) {
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable + Dispatchers.IO) {
                paths.part.delete()
                paths.apk.delete()
                paths.metadata.delete()
            }
            Timber.w(failure, "In-app update download failed")
            synchronized(stateLock) {
                if (generation == token) {
                    val error = InAppUpdateState.Error(offer.release, asset,
                        failure.message?.takeIf { it.isNotBlank() } ?: "Download failed")
                    errorOffer = error
                    mutableState.value = error
                }
            }
        } finally {
            synchronized(stateLock) {
                if (generation == token) {
                    activeCall = null
                    downloadJob = null
                }
            }
        }
    }

    private fun publishProgress(token: Long, offer: InAppUpdateState.Available, bytes: Long, total: Long, speed: Long) {
        synchronized(stateLock) {
            if (generation == token && mutableState.value is InAppUpdateState.Downloading) {
                mutableState.value = InAppUpdateState.Downloading(offer.release, offer.selection.asset, bytes, total, speed)
            }
        }
    }

    private fun verificationFailure(actualSize: Long, asset: ReleaseAsset, actualSha: String): String = when {
        actualSize <= 0L -> "Downloaded update package is empty"
        asset.sizeBytes > 0L && actualSize != asset.sizeBytes -> "Update APK size does not match the release manifest"
        !asset.sha256.isNullOrBlank() && !asset.sha256.equals(actualSha, ignoreCase = true) -> "Update APK SHA-256 does not match the release manifest"
        else -> "Update APK verification failed"
    }

    private fun findVerifiedExisting(context: Context, release: ReleaseInfo, asset: ReleaseAsset): File? {
        val paths = paths(context, asset, release.tagName)
        if (!paths.apk.isFile || !paths.metadata.isFile) return null
        val metadata = readMetadata(paths.metadata) ?: return null
        if (metadata.tagName != release.tagName || metadata.assetName != asset.name) return null
        val actualSize = paths.apk.length()
        if (actualSize != metadata.sizeBytes || (asset.sizeBytes > 0L && actualSize != asset.sizeBytes)) return null
        val actualSha = runCatching { DownloadFiles.digest(paths.apk) }.getOrNull() ?: return null
        if (actualSha != metadata.sha256 ||
            (!asset.sha256.isNullOrBlank() && !asset.sha256.equals(actualSha, ignoreCase = true))) return null
        return paths.apk
    }

    /** Rebuild a ready card from the verified cache record after Android restarts the process. */
    private fun findPendingReady(context: Context): InAppUpdateState.ReadyToInstall? {
        val directory = updatesDirectory(context)
        val apks = directory.listFiles()?.filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }.orEmpty()
        var newest: InAppUpdateState.ReadyToInstall? = null
        for (file in apks) {
            val metadata = readMetadata(File(directory, file.nameWithoutExtension + META_EXTENSION)) ?: continue
            if (!UpdateRepository.isNewerVersion(metadata.tagName, Const.versionName)) continue
            if (file.length() <= 0L || file.length() != metadata.sizeBytes) continue
            val actualSha = runCatching { DownloadFiles.digest(file) }.getOrNull() ?: continue
            if (!actualSha.equals(metadata.sha256, ignoreCase = true)) continue
            val asset = ReleaseAsset(metadata.assetName, "", metadata.sizeBytes, metadata.sha256)
            val release = ReleaseInfo(metadata.tagName, metadata.tagName, "", listOf(asset))
            val candidate = InAppUpdateState.ReadyToInstall(release, asset, file)
            val previous = newest
            if (previous == null || UpdateRepository.isNewerVersion(candidate.release.tagName, previous.release.tagName)) {
                newest = candidate
            }
        }
        return newest
    }

    private data class CleanupSnapshot(val files: List<File>, val totalBytes: Long, val targetVersion: String)

    private fun inspectCleanup(context: Context): CleanupSnapshot? {
        val directory = updatesDirectory(context)
        val files = directory.listFiles()?.filter { it.isFile && it.extension.lowercase(Locale.ROOT) in setOf("apk", "part", "json") }.orEmpty()
        if (files.isEmpty()) return null
        val records = files.map { file ->
            val kind = when (file.extension.lowercase(Locale.ROOT)) {
                "apk" -> InAppUpdatePolicy.FileKind.APK
                "part" -> InAppUpdatePolicy.FileKind.PART
                else -> InAppUpdatePolicy.FileKind.METADATA
            }
            val metadataFile = when (kind) {
                InAppUpdatePolicy.FileKind.APK -> File(file.parentFile, file.nameWithoutExtension + META_EXTENSION)
                InAppUpdatePolicy.FileKind.PART -> File(file.parentFile, file.nameWithoutExtension + META_EXTENSION)
                InAppUpdatePolicy.FileKind.METADATA -> file
            }
            val metadata = readMetadata(metadataFile)
            val targetVersion = if (kind == InAppUpdatePolicy.FileKind.APK && metadata != null &&
                UpdateRepository.isNewerVersion(metadata.tagName, Const.versionName)
            ) {
                val hash = runCatching { DownloadFiles.digest(file) }.getOrNull()
                metadata.tagName.takeIf { file.length() == metadata.sizeBytes && hash.equals(metadata.sha256, ignoreCase = true) }
            } else metadata?.tagName
            InAppUpdatePolicy.CleanupFile(file.name, kind, targetVersion, file.length())
        }
        val currentState = mutableState.value
        val active = currentState is InAppUpdateState.Downloading || currentState is InAppUpdateState.Verifying
        val decision = InAppUpdatePolicy.cleanupDecision(records, Const.versionName, active, deferredCleanupFingerprint)
            ?: return null
        cleanupFingerprintForPending = decision.fingerprint
        return CleanupSnapshot(decision.files.map { File(directory, it.name) }, decision.totalBytes, decision.targetVersion)
    }

    private fun updatesDirectory(context: Context) = File(context.cacheDir, "app-updates")

    private fun paths(context: Context, asset: ReleaseAsset, tagName: String): PackagePaths {
        val safeName = asset.name.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^A-Za-z0-9._-]"), "_").take(150).ifBlank { "update.apk" }
        val identity = MessageDigest.getInstance("SHA-256").digest(asset.name.toByteArray())
            .take(6).joinToString("") { "%02x".format(it) }
        val releaseIdentity = MessageDigest.getInstance("SHA-256").digest(tagName.toByteArray())
            .take(5).joinToString("") { "%02x".format(it) }
        val base = "${safeName.removeSuffix(".apk")}-$identity-$releaseIdentity"
        val directory = updatesDirectory(context)
        return PackagePaths(File(directory, "$base.apk"), File(directory, "$base.part"), File(directory, "$base$META_EXTENSION"))
    }

    private fun deleteGroup(paths: PackagePaths) {
        paths.apk.delete()
        paths.part.delete()
        paths.metadata.delete()
    }

    private fun writeMetadata(file: File, metadata: PackageMetadata) {
        file.writeText(json.encodeToString(PackageMetadata.serializer(), metadata))
    }

    private fun readMetadata(file: File): PackageMetadata? = runCatching {
        if (!file.isFile || file.length() > 16 * 1024) return@runCatching null
        json.decodeFromString(PackageMetadata.serializer(), file.readText())
    }.getOrNull()

    private fun isDownloadBusy(state: InAppUpdateState) =
        state is InAppUpdateState.Downloading || state is InAppUpdateState.Verifying
}
