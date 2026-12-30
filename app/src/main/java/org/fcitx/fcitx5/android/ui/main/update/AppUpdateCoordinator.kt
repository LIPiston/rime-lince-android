/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import android.text.format.Formatter
import android.content.Context
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.utils.Const
import timber.log.Timber

sealed interface CheckResult {
    data class UpdateAvailable(val version: String) : CheckResult
    data object UpToDate : CheckResult
    data class Failed(val message: String) : CheckResult
}

internal class UpdateCheckStatus {
    private val lock = Any()
    private val mutableIsChecking = MutableStateFlow(false)
    private var activeChecks = 0

    val isChecking: StateFlow<Boolean> = mutableIsChecking.asStateFlow()

    fun begin() = synchronized(lock) {
        activeChecks++
        mutableIsChecking.value = true
    }

    fun finish() = synchronized(lock) {
        check(activeChecks > 0) { "No update check is active" }
        activeChecks--
        mutableIsChecking.value = activeChecks > 0
    }
}

object AppUpdateCoordinator {
    private val inFlight = UpdateCheckPolicy.InFlightGate()
    private val checkStatus = UpdateCheckStatus()

    internal val checksEnabled: Boolean
        get() = UpdateCheckPolicy.checksEnabled(BuildConfig.DEBUG, Const.appUpdatesEnabled)

    val isChecking: StateFlow<Boolean> = checkStatus.isChecking

    fun createCardPreference(context: Context): Preference = AppUpdateCardPreference(context)

    /** Force a fresh manifest race and bypass both the weekly throttle and ignored-version setting. */
    fun checkNow(context: Context, onResult: ((CheckResult) -> Unit)? = null) {
        if (!checksEnabled) return
        val application = context.applicationContext
        InAppUpdateManager.launchBackground(application) {
            checkStatus.begin()
            try {
                val result = try {
                    val release = UpdateRepository.fetchLatestRelease(application, forceRefresh = true, allowStaleCache = false)
                    UpdatePrefs.saveLastAutoCheckAt(application, System.currentTimeMillis())
                    if (!UpdateRepository.isNewerVersion(
                            release.tagName,
                            Const.versionName,
                            release.publishedAt,
                            org.fcitx.fcitx5.android.BuildConfig.BUILD_TIME,
                            release.assets.firstOrNull()?.name ?: release.releaseName
                        )
                    ) {
                        CheckResult.UpToDate
                    } else {
                        val selection = withContext(Dispatchers.IO) {
                            val supported = android.os.Build.SUPPORTED_ABIS.toList()
                            val installed = InstalledApkAbiResolver.installedAbis(application.applicationInfo, supported)
                            InstalledApkAbiResolver.selectAssetForInstalledAbis(release.assets, installed, supported)
                        }
                        if (selection == null) {
                            CheckResult.Failed(application.getString(R.string.update_card_no_compatible_apk))
                        } else {
                            InAppUpdateManager.offer(application, release, selection, force = true)
                            CheckResult.UpdateAvailable(release.tagName)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    Timber.w(failure, "Manual application update check failed")
                    CheckResult.Failed(application.getString(R.string.update_card_check_failed))
                }
                withContext(Dispatchers.Main) {
                    when (result) {
                        CheckResult.UpToDate -> Toast.makeText(application, R.string.update_card_up_to_date, Toast.LENGTH_LONG).show()
                        is CheckResult.Failed -> Toast.makeText(application,
                            application.getString(R.string.update_card_check_failed), Toast.LENGTH_LONG).show()
                        is CheckResult.UpdateAvailable -> Unit
                    }
                    onResult?.invoke(result)
                }
            } finally {
                checkStatus.finish()
            }
        }
    }

    fun bind(fragment: Fragment, card: Preference, isSearchActive: () -> Boolean) {
        val updateCard = card as? AppUpdateCardPreference ?: return
        if (!checksEnabled) {
            updateCard.isVisible = false
            return
        }
        val context = fragment.requireContext().applicationContext
        InAppUpdateManager.initialize(context)
        updateCard.isSearchActive = isSearchActive
        updateCard.onPrimary = {
            when (val current = InAppUpdateManager.state.value) {
                is InAppUpdateState.Available -> InAppUpdateManager.startDownload(context)
                is InAppUpdateState.Downloading -> InAppUpdateManager.cancelDownload()
                is InAppUpdateState.ReadyToInstall -> fragment.activity?.let {
                    InAppUpdateManager.install(it, current.apkFile)
                }
                is InAppUpdateState.Error -> InAppUpdateManager.retry(context)
                is InAppUpdateState.CleanupPending -> InAppUpdateManager.cleanAll(context) { bytes ->
                    fragment.context?.let { live ->
                        Toast.makeText(live, live.getString(R.string.update_card_cleaned_toast,
                            Formatter.formatShortFileSize(live, bytes)), Toast.LENGTH_LONG).show()
                    }
                }
                else -> Unit
            }
        }
        updateCard.onSecondary = {
            when (val current = InAppUpdateManager.state.value) {
                is InAppUpdateState.Available -> InAppUpdateManager.ignoreVersion(context, current.release.tagName)
                is InAppUpdateState.ReadyToInstall -> InAppUpdateManager.deleteReady(context)
                is InAppUpdateState.Error -> InAppUpdateManager.closeError()
                is InAppUpdateState.CleanupPending -> InAppUpdateManager.dismissCleanup(context)
                else -> Unit
            }
        }
        updateCard.onToggleMirror = { InAppUpdateManager.toggleMirror(context) }

        runCatching {
            val owner = fragment.viewLifecycleOwner
            owner.lifecycleScope.launch {
                owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    InAppUpdateManager.state.collect(updateCard::showState)
                }
            }
        }.onFailure { Timber.v(it, "Update card binding postponed until the fragment view exists") }
        InAppUpdateManager.refreshCleanup(context)
    }

    fun maybeRunWeeklyCheck(fragment: Fragment) {
        val context = fragment.context?.applicationContext ?: return
        if (!checksEnabled) return
        InAppUpdateManager.initialize(context)
        InAppUpdateManager.refreshCleanup(context)
        if (!Const.appUpdatesEnabled || !inFlight.tryEnter()) return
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
            checkStatus.begin()
            try {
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
                    if (!UpdateCheckPolicy.shouldOfferUpdate(newer, release.tagName, UpdatePrefs.loadIgnoredRelease(context))) {
                        UpdatePrefs.saveLastAutoCheckAt(context, System.currentTimeMillis())
                        return@launch
                    }
                    if (!fragment.isAdded || !fragment.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        UpdatePrefs.clearLastAutoCheckAttemptAt(context, now)
                        return@launch
                    }
                    val selection = withContext(Dispatchers.IO) {
                        val installedAbis = InstalledApkAbiResolver.installedAbis(
                            context.applicationInfo,
                            android.os.Build.SUPPORTED_ABIS.toList()
                        )
                        InstalledApkAbiResolver.selectAssetForInstalledAbis(
                            release.assets,
                            installedAbis,
                            android.os.Build.SUPPORTED_ABIS.toList()
                        )
                    }
                    UpdatePrefs.saveLastAutoCheckAt(context, System.currentTimeMillis())
                    if (selection != null) InAppUpdateManager.offer(context, release, selection)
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
            } finally {
                checkStatus.finish()
            }
        }
    }
}
