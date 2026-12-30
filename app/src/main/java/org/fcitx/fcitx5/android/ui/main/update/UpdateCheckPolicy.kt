/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import java.util.concurrent.atomic.AtomicBoolean

/** Pure scheduling and duplicate-action rules for the app update flow. */
internal object UpdateCheckPolicy {
    const val FAILURE_RETRY_INTERVAL_MS = 6L * 60L * 60L * 1000L

    fun checksEnabled(isDebugBuild: Boolean, appUpdatesEnabled: Boolean): Boolean =
        !isDebugBuild && appUpdatesEnabled

    fun shouldRun(
        lastSuccessfulCheckAtMs: Long,
        lastAttemptAtMs: Long,
        nowMs: Long
    ): Boolean {
        if (lastAttemptAtMs > lastSuccessfulCheckAtMs) {
            val elapsed = nowMs - lastAttemptAtMs
            return elapsed < 0L || elapsed >= FAILURE_RETRY_INTERVAL_MS
        }
        return UpdateRepository.shouldRunWeeklyCheck(lastSuccessfulCheckAtMs, nowMs)
    }

    fun shouldOfferUpdate(isNewer: Boolean, releaseTag: String, ignoredTag: String?): Boolean =
        isNewer && releaseTag.isNotBlank() && releaseTag != ignoredTag

    enum class DownloadAction { DOWNLOAD, INSTALL, ALREADY_DOWNLOADING }

    fun downloadAction(isVerifiedDownloadAvailable: Boolean, isDownloadInProgress: Boolean): DownloadAction =
        when {
            isVerifiedDownloadAvailable -> DownloadAction.INSTALL
            isDownloadInProgress -> DownloadAction.ALREADY_DOWNLOADING
            else -> DownloadAction.DOWNLOAD
        }

    enum class InstallRoute { START_INSTALLER, OPEN_UNKNOWN_SOURCES_SETTINGS }

    fun installRoute(canRequestPackageInstalls: Boolean): InstallRoute =
        if (canRequestPackageInstalls) InstallRoute.START_INSTALLER
        else InstallRoute.OPEN_UNKNOWN_SOURCES_SETTINGS

    class InFlightGate {
        private val active = AtomicBoolean(false)
        fun tryEnter(): Boolean = active.compareAndSet(false, true)
        fun leave() { active.set(false) }
    }
}
