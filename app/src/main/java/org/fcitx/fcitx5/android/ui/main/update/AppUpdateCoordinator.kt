/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.utils.Const
import timber.log.Timber

object AppUpdateCoordinator {
    private val inFlight = UpdateCheckPolicy.InFlightGate()

    /**
     * Trigger throttled background check against releases/latest/download/version.json.
     * If a newer version is available (and not ignored by the user), show a Material 3
     * download confirmation dialog with matched installed-APK ABI, size, and mirror choice.
     * Confirming enqueues an Android system DownloadManager download and shows a completion
     * notification to manually install the verified APK.
     */
    fun maybeRunWeeklyCheck(fragment: Fragment) {
        if (!Const.appUpdatesEnabled || !inFlight.tryEnter()) return
        val context = fragment.context?.applicationContext
        if (context == null) {
            inFlight.leave()
            return
        }
        val now = System.currentTimeMillis()
        if (!UpdateCheckPolicy.shouldRun(
                UpdatePrefs.loadLastAutoCheckAt(context),
                UpdatePrefs.loadLastAutoCheckAttemptAt(context),
                now
            )
        ) {
            inFlight.leave()
            return
        }
        UpdatePrefs.saveLastAutoCheckAttemptAt(context, now)

        val scope = try {
            fragment.viewLifecycleOwner.lifecycleScope
        } catch (_: IllegalStateException) {
            UpdatePrefs.clearLastAutoCheckAttemptAt(context, now)
            inFlight.leave()
            return
        }
        scope.launch {
            try {
                val release = withContext(Dispatchers.IO) {
                    UpdateRepository.fetchLatestRelease(context, allowStaleCache = false)
                }
                val newer = UpdateRepository.isNewerVersion(
                    release.tagName,
                    Const.versionName,
                    release.publishedAt,
                    org.fcitx.fcitx5.android.BuildConfig.BUILD_TIME,
                    release.assets.firstOrNull()?.name ?: release.releaseName
                )
                if (!UpdateCheckPolicy.shouldOfferUpdate(
                        newer,
                        release.tagName,
                        UpdatePrefs.loadIgnoredRelease(context)
                    )
                ) {
                    UpdatePrefs.saveLastAutoCheckAt(context, System.currentTimeMillis())
                    return@launch
                }
                if (!fragment.isAdded || !fragment.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    UpdatePrefs.clearLastAutoCheckAttemptAt(context, now)
                    return@launch
                }

                val state = withContext(Dispatchers.IO) {
                    val installedAbis = InstalledApkAbiResolver.installedAbis(
                        context.applicationInfo,
                        Build.SUPPORTED_ABIS.toList()
                    )
                    val selection = InstalledApkAbiResolver.selectAssetForInstalledAbis(
                        release.assets,
                        installedAbis,
                        Build.SUPPORTED_ABIS.toList()
                    )
                    val match = selection?.asset?.let { UpdateDownloadStore.find(context, it) }
                    val active = selection?.asset?.let { UpdateDownloadStore.findInProgress(context, it) != null } == true
                    AutoUpdateState(selection, match, active)
                }
                if (!fragment.isAdded || !fragment.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    UpdatePrefs.clearLastAutoCheckAttemptAt(context, now)
                    return@launch
                }
                UpdatePrefs.saveLastAutoCheckAt(context, System.currentTimeMillis())
                showUpdateDialog(fragment, release, state)
            } catch (cancelled: CancellationException) {
                UpdatePrefs.clearLastAutoCheckAttemptAt(context, now)
                throw cancelled
            } catch (_: UpdateRepository.NoStableReleaseException) {
                UpdatePrefs.saveLastAutoCheckAt(context, System.currentTimeMillis())
            } catch (failure: Throwable) {
                Timber.w(failure, "Automatic application update check failed; retry is scheduled")
            } finally {
                inFlight.leave()
            }
        }
    }

    private data class AutoUpdateState(
        val selection: InstalledApkAbiResolver.Selection?,
        val verifiedDownload: UpdateDownloadStore.Match?,
        val downloadInProgress: Boolean
    )

    private data class MirrorChoice(val id: String?, val name: String?)

    private fun showUpdateDialog(fragment: Fragment, release: ReleaseInfo, state: AutoUpdateState) {
        val context = fragment.requireContext()
        val selection = state.selection
        val asset = selection?.asset
        val version = release.tagName
        val detailLines = buildString {
            append(context.getString(R.string.update_auto_details, Const.versionName, version,
                release.releaseBody.trim().take(700).ifBlank { context.getString(R.string.update_auto_notes_empty) }))
            if (selection == null) {
                append("\n\n")
                append(context.getString(R.string.update_auto_no_asset))
            } else {
                append("\n\n")
                append(context.getString(R.string.update_auto_asset, selection.asset.name,
                    Formatter.formatShortFileSize(context, selection.asset.sizeBytes.coerceAtLeast(0L))))
                if (!selection.matchedInstalledAbi) {
                    append("\n")
                    append(context.getString(R.string.update_auto_abi_fallback,
                        selection.selectedAbi ?: "APK"))
                }
                if (state.downloadInProgress) {
                    append("\n\n")
                    append(context.getString(R.string.update_auto_downloading))
                }
            }
        }
        val body = TextView(context).apply {
            text = detailLines
            textSize = 16f
            setPadding(24, 12, 24, 8)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val choices = buildList {
            add(MirrorChoice(null, context.getString(R.string.update_auto_mirror_original)))
            UpdatePrefs.loadMirrorRules(context).forEach { add(MirrorChoice(it.id, it.name)) }
        }
        val selectedId = UpdatePrefs.loadSelectedMirrorId(context)
        val selectedChoice = choices.firstOrNull { it.id == selectedId } ?: choices.first()
        var chosen = selectedChoice
        val mirrorHeader = TextView(context).apply {
            text = context.getString(R.string.update_auto_mirror_title)
            textSize = 14f
            setPadding(24, 8, 24, 0)
        }
        val group = ChipGroup(context).apply {
            isSingleSelection = true
            setPadding(20, 4, 20, 12)
        }
        choices.forEach { choice ->
            val chip = Chip(context).apply {
                text = choice.name
                isCheckable = true
                isChecked = choice == selectedChoice
                setOnClickListener { chosen = choice }
            }
            group.addView(chip)
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(body)
            addView(mirrorHeader)
            addView(group)
        }
        val action = UpdateCheckPolicy.downloadAction(
            state.verifiedDownload != null,
            state.downloadInProgress
        )
        val positiveText = when {
            selection == null -> R.string.update_auto_open_downloads
            action == UpdateCheckPolicy.DownloadAction.INSTALL -> R.string.update_auto_install
            action == UpdateCheckPolicy.DownloadAction.ALREADY_DOWNLOADING -> R.string.update_auto_open_downloads
            else -> R.string.update_auto_download
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.update_auto_title)
            .setView(content)
            .setNeutralButton(R.string.update_auto_ignore) { _, _ ->
                UpdatePrefs.saveIgnoredRelease(context, release.tagName)
            }
            .setNegativeButton(R.string.update_auto_later, null)
            .setPositiveButton(positiveText) { _, _ ->
                if (selection == null || action == UpdateCheckPolicy.DownloadAction.ALREADY_DOWNLOADING) {
                    context.startActivity(Intent(context, UpdateCheckActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return@setPositiveButton
                }
                UpdatePrefs.saveSelectedMirrorId(context, chosen.id)
                when (action) {
                    UpdateCheckPolicy.DownloadAction.INSTALL -> state.verifiedDownload?.let {
                        startInstall(fragment, selection.asset, it.downloadId, it.uri)
                    }
                    UpdateCheckPolicy.DownloadAction.DOWNLOAD -> enqueue(fragment, selection.asset, chosen.id)
                    UpdateCheckPolicy.DownloadAction.ALREADY_DOWNLOADING -> Unit
                }
            }
            .show()
    }

    private fun enqueue(fragment: Fragment, asset: ReleaseAsset, mirrorId: String?) {
        val context = fragment.requireContext()
        val mirror = mirrorId?.let { id -> UpdatePrefs.loadMirrorRules(context).firstOrNull { it.id == id } }
        fragment.lifecycleScope.launch {
            try {
                val result = withContext(Dispatchers.IO + NonCancellable) {
                    AppUpdateDownloader.enqueue(context.applicationContext, asset, mirror)
                }
                when (result) {
                    is AppUpdateDownloader.EnqueueResult.Queued -> Toast.makeText(
                        context, R.string.update_auto_download_started, Toast.LENGTH_LONG
                    ).show()
                    is AppUpdateDownloader.EnqueueResult.AlreadyDownloading -> Toast.makeText(
                        context, R.string.update_auto_download_already_running, Toast.LENGTH_LONG
                    ).show()
                }
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                Timber.w(failure, "Could not enqueue application update")
                if (fragment.isAdded) Toast.makeText(context, R.string.update_auto_download_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startInstall(
        fragment: Fragment,
        asset: ReleaseAsset,
        downloadId: Long?,
        uri: Uri
    ) {
        val activity = fragment.activity ?: return
        activity.lifecycleScope.launch {
            try {
                val apk = withContext(Dispatchers.IO) {
                    AppUpdateDownloader.prepareForInstall(activity.applicationContext, asset, downloadId, uri)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
                    if (downloadId != null) {
                        activity.startActivity(Intent(activity, UpdateCheckActivity::class.java).apply {
                            putExtra(UpdateCheckActivity.EXTRA_INSTALL_DOWNLOAD_ID, downloadId)
                        })
                    } else {
                        Toast.makeText(activity, R.string.update_auto_unknown_sources, Toast.LENGTH_LONG).show()
                        activity.startActivity(Intent(
                            android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        ))
                    }
                    return@launch
                }
                activity.startActivity(AppUpdateDownloader.installerIntent(activity, apk))
            } catch (failure: ActivityNotFoundException) {
                Toast.makeText(activity, R.string.update_auto_install_missing, Toast.LENGTH_LONG).show()
            } catch (failure: Throwable) {
                if (failure is CancellationException) throw failure
                Timber.w(failure, "Could not prepare application update installer")
                Toast.makeText(activity, R.string.update_auto_install_missing, Toast.LENGTH_LONG).show()
            }
        }
    }
}
