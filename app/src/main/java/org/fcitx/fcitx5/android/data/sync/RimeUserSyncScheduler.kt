/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.sync

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import java.util.concurrent.TimeUnit

/** Local Rime snapshots only. WebDAV keeps its independent opt-in network schedule. */
object RimeUserSyncScheduler {
    const val AUTO_WORK = "rime-user-sync-auto"
    const val OFF_WORK = "rime-user-sync-screen-off"
    const val MANUAL_WORK = "rime-user-sync-manual"
    @Volatile private var screenOffAt: Long? = null
    private var initialized = false
    private val prefs get() = AppPrefs.getInstance().internal
    val intervalHours get() = prefs.rimeUserSyncIntervalHours.getValue().coerceIn(1, 168)

    @Synchronized fun initialize(context: Context) {
        if (initialized || FcitxApplication.getInstance().isDirectBootMode) return
        initialized = true
        if (prefs.rimeUserSyncLastSuccess.getValue().toLongOrNull() == null) recordSuccess()
        val ctx = context.applicationContext
        ContextCompat.registerReceiver(ctx, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        screenOffAt = SystemClock.elapsedRealtime()
                        scheduleScreenOff(ctx)
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenOffAt = null
                        WorkManager.getInstance(ctx).cancelUniqueWork(OFF_WORK)
                    }
                }
            }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        // A restarted process cannot prove how long the screen was off: wait a fresh 5 minutes.
        if (ctx.getSystemService(PowerManager::class.java)?.isInteractive == false) {
            screenOffAt = SystemClock.elapsedRealtime()
            scheduleScreenOff(ctx)
        }
        // Periodic fallback also covers a device left asleep through several intervals.
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(AUTO_WORK,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<RimeUserSyncWorker>(15, TimeUnit.MINUTES)
                .setInitialDelay(15, TimeUnit.MINUTES).build())
    }

    fun recordSuccess() {
        prefs.rimeUserSyncLastSuccess.setValue(System.currentTimeMillis().toString())
    }

    fun setInterval(context: Context, hours: Int) {
        require(hours in 1..168)
        prefs.rimeUserSyncIntervalHours.setValue(hours)
        scheduleScreenOff(context.applicationContext)
    }

    private fun remaining(context: Context): Long? {
        if (FcitxApplication.getInstance().isDirectBootMode ||
            context.getSystemService(PowerManager::class.java)?.isInteractive != false) return null
        return RimeUserSyncPolicy.delayMillis(System.currentTimeMillis(),
            prefs.rimeUserSyncLastSuccess.getValue().toLongOrNull() ?: System.currentTimeMillis(),
            intervalHours, SystemClock.elapsedRealtime(), screenOffAt)
    }

    fun isEligible(context: Context) = remaining(context) == 0L

    private fun scheduleScreenOff(context: Context) {
        val delay = remaining(context) ?: return
        WorkManager.getInstance(context).enqueueUniqueWork(OFF_WORK, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<RimeUserSyncWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS).build())
    }

    fun enqueueManual(context: Context) {
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(MANUAL_WORK,
            ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<RimeUserSyncWorker>()
                .setInputData(workDataOf(RimeUserSyncWorker.MANUAL to true)).build())
    }

    fun manualWorkFlow(context: Context) = WorkManager.getInstance(context.applicationContext)
        .getWorkInfosForUniqueWorkFlow(MANUAL_WORK)
}
