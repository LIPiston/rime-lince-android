/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import android.Manifest
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.fcitx.fcitx5.android.R
import java.io.File
import java.util.concurrent.Executors
import timber.log.Timber

/** Handles only DownloadManager IDs that the private update ledger owns. */
class UpdateDownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id < 0L || UpdateDownloadStore.recordForDownloadId(context, id) == null) return
        val pending = goAsync()
        io.execute {
            try {
                handleCompletion(context.applicationContext, id)
            } catch (failure: Throwable) {
                Timber.w(failure, "Could not process completed application update")
                UpdateDownloadStore.removeRecord(context.applicationContext, id)
                runCatching { context.getSystemService(DownloadManager::class.java).remove(id) }
                showResultNotification(context.applicationContext, id, success = false, installFile = null)
            } finally {
                pending.finish()
            }
        }
    }

    private fun handleCompletion(context: Context, id: Long) {
        val row = context.getSystemService(DownloadManager::class.java)
            .query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
                if (!cursor.moveToFirst()) null
                else cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
            }
        if (row != DownloadManager.STATUS_SUCCESSFUL) {
            UpdateDownloadStore.removeRecord(context, id)
            if (row == DownloadManager.STATUS_FAILED || row == null) {
                runCatching { context.getSystemService(DownloadManager::class.java).remove(id) }
                showResultNotification(context, id, success = false, installFile = null)
            }
            return
        }
        val owned = UpdateDownloadStore.completedDownload(context, id)
        if (owned == null) {
            UpdateDownloadStore.removeRecord(context, id)
            showResultNotification(context, id, success = false, installFile = null)
            return
        }
        val file = try {
            AppUpdateDownloader.prepareForInstall(context, owned.record.asset, id)
        } catch (failure: Throwable) {
            Timber.w(failure, "Downloaded application update failed verification")
            UpdateDownloadStore.removeRecord(context, id)
            runCatching { context.getSystemService(DownloadManager::class.java).remove(id) }
            showResultNotification(context, id, success = false, installFile = null)
            return
        }
        showResultNotification(context, id, success = true, installFile = file)
    }

    private fun showResultNotification(context: Context, id: Long, success: Boolean, installFile: File?) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) return

        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.update_auto_notification_channel),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.update_auto_notification_channel_summary)
            })
        }

        val canInstall = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else true
        val contentIntent = if (success && installFile != null && canInstall) {
            PendingIntent.getActivity(
                context,
                id.hashCode(),
                AppUpdateDownloader.installerIntent(context, installFile),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } else {
            val intent = Intent(context, UpdateCheckActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                if (success) putExtra(UpdateCheckActivity.EXTRA_INSTALL_DOWNLOAD_ID, id)
            }
            PendingIntent.getActivity(
                context,
                id.hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(context.getString(
                if (success) R.string.update_auto_notification_ready else R.string.update_auto_notification_failed
            ))
            .setContentText(context.getString(
                if (success) R.string.update_auto_notification_install else R.string.update_auto_notification_retry
            ))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID_BASE xor id.hashCode(), notification) }
            .onFailure { Timber.w(it, "Could not post update completion notification") }
    }

    companion object {
        const val CHANNEL_ID = "app_updates"
        private const val NOTIFICATION_ID_BASE = 0x415550
        private val io = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "app-update-complete").apply { isDaemon = true }
        }
    }
}
