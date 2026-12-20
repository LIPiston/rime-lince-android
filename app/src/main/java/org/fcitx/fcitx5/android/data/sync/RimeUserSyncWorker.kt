/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import java.util.UUID

class RimeUserSyncWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = mutex.withLock {
        if (FcitxApplication.getInstance().isDirectBootMode) return@withLock Result.retry()
        val manual = inputData.getBoolean(MANUAL, false)
        if (!manual && !RimeUserSyncScheduler.isEligible(applicationContext)) return@withLock Result.success()
        val name = "local-user-sync-${UUID.randomUUID()}"
        try {
            val (connection, lease) = FcitxDaemon.connectForControlPlane(name)
            lease.use {
                withTimeout(120_000) {
                    connection.runOnReady {
                        if (manual) synchronizeUserDataAndGetDirectory()
                        else synchronizeUserDataIfAllowed {
                            RimeUserSyncScheduler.isEligible(applicationContext)
                        }
                    }
                }
            }
            Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) {
            if (!manual && runAttemptCount < 3) Result.retry()
            else Result.failure(workDataOf(ERROR to (failure.message ?: failure.javaClass.simpleName)))
        } finally { FcitxDaemon.disconnect(name) }
    }

    companion object {
        const val MANUAL = "manual"
        const val ERROR = "error"
        private val mutex = Mutex()
    }
}
