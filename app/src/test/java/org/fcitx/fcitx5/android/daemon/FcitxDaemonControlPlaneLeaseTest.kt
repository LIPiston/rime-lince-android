/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.daemon

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.impl.utils.futures.SettableFuture
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.FcitxLifecycleRegistry
import org.fcitx.fcitx5.android.core.DirectRimeBackend
import org.fcitx.fcitx5.android.core.FcitxLifecycle
import org.fcitx.fcitx5.android.data.webdav.WebDavConfig
import org.fcitx.fcitx5.android.data.webdav.WebDavRimeSync
import org.fcitx.fcitx5.android.data.webdav.WebDavSyncPreferences
import org.fcitx.fcitx5.android.data.webdav.WebDavSyncWorker
import org.fcitx.fcitx5.android.data.sync.RimeUserSyncWorker
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Resetter
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.LockSupport
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

internal interface ControlPlaneEngineDelegate {
    val lifecycle: FcitxLifecycle
    fun start()
    fun stop()
}

/** No native owner is constructed; every daemon method still runs its production implementation. */
@Implements(DirectRimeBackend::class, isInAndroidSdk = false)
internal class ControlPlaneEngineShadow {
    companion object {
        private var delegate: ControlPlaneEngineDelegate? = null
        fun install(value: ControlPlaneEngineDelegate) { delegate = value }
        @JvmStatic @Resetter fun reset() { delegate = null }
        private fun current() = checkNotNull(delegate)
    }

    @Implementation fun __constructor__(context: Context) {}
    @Implementation fun getLifecycle() = current().lifecycle
    @Implementation fun start() = current().start()
    @Implementation fun stop() = current().stop()
    @Implementation fun requestStop() = Unit
    @Implementation suspend fun synchronizeUserDataAndGetDirectory(): String =
        File(RuntimeEnvironment.getApplication().cacheDir, "rime-sync").absolutePath
}

/** Keep the daemon's real lock, condition, lease counter and guard transitions; replace only native ownership. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class, ControlPlaneEngineShadow::class])
class FcitxDaemonControlPlaneLeaseTest {
    private lateinit var lock: ReentrantLock
    private lateinit var idle: Condition
    private lateinit var worker: ExecutorService
    private val workerThread = AtomicReference<Thread>()
    private val lifecycle = FcitxLifecycleRegistry()
    private val starts = AtomicInteger()
    private val stops = AtomicInteger()
    private var previousIo = false
    private var previousShutdown = false
    @Volatile private var stopFailure: IllegalStateException? = null

    @Before fun prepare() {
        lock = ReflectionHelpers.getField(FcitxDaemon, "lock")
        idle = ReflectionHelpers.getField(FcitxDaemon, "controlPlaneIdle")
        lock.withLock {
            assertEquals(0, leaseCount())
            assertTrue(ReflectionHelpers.getField<Map<String, FcitxConnection>>(FcitxDaemon, "clients").isEmpty())
            previousIo = ReflectionHelpers.getField(FcitxDaemon, "userDataIoInProgress")
            previousShutdown = ReflectionHelpers.getField(FcitxDaemon, "shutdownRequested")
            ReflectionHelpers.setStaticField(FcitxDaemon::class.java, "userDataIoInProgress", false)
            ReflectionHelpers.setStaticField(FcitxDaemon::class.java, "shutdownRequested", false)
        }
        ControlPlaneEngineShadow.install(object : ControlPlaneEngineDelegate {
            override val lifecycle get() = this@FcitxDaemonControlPlaneLeaseTest.lifecycle
            override fun start() { starts.incrementAndGet() }
            override fun stop() {
                assertFalse("Engine stop must run outside the daemon lock", lock.isHeldByCurrentThread)
                assertEquals("Engine stop must wait for every control-plane lease", 0, lock.withLock { leaseCount() })
                stops.incrementAndGet()
                stopFailure?.let { throw it }
            }
        })
        worker = Executors.newSingleThreadExecutor()
    }

    @After fun close() {
        try {
            if (::worker.isInitialized) {
                worker.shutdownNow()
                assertTrue("Backup waiter did not terminate", worker.awaitTermination(5, TimeUnit.SECONDS))
            }
            if (::lock.isInitialized) lock.withLock {
                ReflectionHelpers.setStaticField(FcitxDaemon::class.java, "userDataIoInProgress", previousIo)
                ReflectionHelpers.setStaticField(FcitxDaemon::class.java, "shutdownRequested", previousShutdown)
                assertEquals("A test leaked a control-plane lease", 0, leaseCount())
            }
        } finally {
            ControlPlaneEngineShadow.reset()
            lifecycle.lifecycleScope.cancel()
        }
    }

    private fun leaseCount(): Int = ReflectionHelpers.getField(FcitxDaemon, "controlPlaneLeases")

    private fun beginBackup() = worker.submit<Unit> {
        workerThread.set(Thread.currentThread())
        FcitxDaemon.beginUserDataBackup()
    }

    private fun awaitDrain() {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!lock.withLock { lock.hasWaiters(idle) }) {
            check(System.nanoTime() < deadline) { "Backup did not enter the real lease-drain condition" }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1))
        }
    }

    private fun assertRejected(block: () -> Unit) {
        assertTrue(runCatching(block).exceptionOrNull() is IllegalStateException)
    }

    @Test fun webDavWorkerReportsBackupBeforeWaitingForEngineReadiness() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        WebDavSyncPreferences(context).save(WebDavConfig("https://dav.invalid/", "sync", "", ""))
        fun immediate() = SettableFuture.create<Void>().apply { set(null) }
        val request = TestListenableWorkerBuilder.from(context, WebDavSyncWorker::class.java)
            .setInputData(workDataOf(WebDavSyncWorker.MANUAL to true))
            .setProgressUpdater { _, _, _ -> immediate() }
            .setForegroundUpdater { _, _, _ -> immediate() }
            .build()
        FcitxDaemon.beginUserDataBackup()
        try {
            val result = withTimeout(5_000) { request.doWork() }
            assertTrue(result is ListenableWorker.Result.Failure)
            val failure = result as ListenableWorker.Result.Failure
            assertEquals("用户数据正在备份或恢复，请完成后重试", failure.outputData.getString(WebDavSyncWorker.OUT_ERROR))
            assertNull(FcitxDaemon.getFirstConnectionOrNull())
            assertEquals(0, starts.get())
        } finally {
            FcitxDaemon.finishUserDataBackup()
        }
    }

    @Test fun cancellingWebDavWhileWaitingForReadyReleasesBackup() = runBlocking {
        val sync = launch(start = CoroutineStart.UNDISPATCHED) {
            WebDavRimeSync.withSyncDirectory { fail("The engine never became ready") }
        }
        assertEquals(1, starts.get())
        assertEquals(1, lock.withLock { leaseCount() })
        val backup = beginBackup()
        try {
            awaitDrain()
            assertEquals(0, stops.get())
            sync.cancelAndJoin()
            backup.get(5, TimeUnit.SECONDS)
            assertNull(FcitxDaemon.getFirstConnectionOrNull())
            assertEquals(1, stops.get())
            FcitxDaemon.finishUserDataBackup()
        } finally {
            sync.cancelAndJoin()
            backup.cancel(true)
        }
    }

    @Test fun localSyncReportsBackupBeforeWaitingForEngineReadiness() = runBlocking {
        val request = TestListenableWorkerBuilder.from(RuntimeEnvironment.getApplication(), RimeUserSyncWorker::class.java)
            .setInputData(workDataOf(RimeUserSyncWorker.MANUAL to true)).build()
        FcitxDaemon.beginUserDataBackup()
        try {
            val result = withTimeout(5_000) { request.doWork() }
            assertTrue(result is ListenableWorker.Result.Failure)
            assertEquals("用户数据正在备份或恢复，请完成后重试",
                (result as ListenableWorker.Result.Failure).outputData.getString(RimeUserSyncWorker.ERROR))
            assertNull(FcitxDaemon.getFirstConnectionOrNull())
            assertEquals(0, starts.get())
        } finally { FcitxDaemon.finishUserDataBackup() }
    }

    @Test fun cancellingLocalSyncWhileWaitingForReadyLetsBackupProceed() = runBlocking {
        val request = TestListenableWorkerBuilder.from(RuntimeEnvironment.getApplication(), RimeUserSyncWorker::class.java)
            .setInputData(workDataOf(RimeUserSyncWorker.MANUAL to true)).build()
        val sync = launch(start = CoroutineStart.UNDISPATCHED) { request.doWork() }
        assertEquals(1, starts.get())
        assertEquals(1, lock.withLock { leaseCount() })
        val backup = beginBackup()
        try {
            awaitDrain()
            sync.cancelAndJoin()
            backup.get(5, TimeUnit.SECONDS)
            assertNull(FcitxDaemon.getFirstConnectionOrNull())
            assertEquals(1, stops.get())
            FcitxDaemon.finishUserDataBackup()
        } finally {
            sync.cancelAndJoin()
            backup.cancel(true)
        }
    }

    @Test fun webDavKeepsItsLeaseThroughTheMirrorAfterDisconnecting() = runBlocking {
        lifecycle.postEvent(FcitxLifecycle.Event.ON_START)
        lifecycle.postEvent(FcitxLifecycle.Event.ON_READY)
        val failure = IllegalStateException("mirror failed")
        val result = runCatching {
            WebDavRimeSync.withSyncDirectory { directory ->
                assertEquals(File(RuntimeEnvironment.getApplication().cacheDir, "rime-sync"), directory)
                assertNull(FcitxDaemon.getFirstConnectionOrNull())
                assertEquals(1, lock.withLock { leaseCount() })
                throw failure
            }
        }
        assertSame(failure, result.exceptionOrNull())
        assertEquals(0, lock.withLock { leaseCount() })
    }

    @Test(timeout = 10_000) fun backupStopsOnlyAfterTheLastLeaseAndRejectsNewWorkWhileDraining() {
        val first = FcitxDaemon.controlPlaneLease()
        val last = FcitxDaemon.controlPlaneLease()
        val backup = beginBackup()
        try {
            awaitDrain()
            assertEquals(0, stops.get())
            assertFalse(backup.isDone)
            assertRejected { FcitxDaemon.controlPlaneLease().close() }
            assertRejected { FcitxDaemon.beginUserDataRestore() }
            FcitxDaemon.startFcitx()
            assertEquals(0, starts.get())
            first.close()
            first.close()
            assertEquals(1, lock.withLock { leaseCount() })
            assertEquals(0, stops.get())
            assertFalse(backup.isDone)
            last.close()
            backup.get(5, TimeUnit.SECONDS)
            assertEquals(1, stops.get())
            assertRejected { FcitxDaemon.requireUserDataAvailable() }
            FcitxDaemon.finishUserDataBackup()
            FcitxDaemon.requireUserDataAvailable()
            FcitxDaemon.controlPlaneLease().use { assertEquals(1, lock.withLock { leaseCount() }) }
        } finally {
            first.close()
            last.close()
            backup.cancel(true)
        }
    }

    @Test(timeout = 10_000) fun interruptingTheDrainRestoresAvailabilityWithoutReleasingAnotherOperationsLease() {
        val lease = FcitxDaemon.controlPlaneLease()
        val backup = beginBackup()
        try {
            awaitDrain()
            checkNotNull(workerThread.get()).interrupt()
            val failure = runCatching { backup.get(5, TimeUnit.SECONDS) }.exceptionOrNull()
            assertTrue(failure is ExecutionException && failure.cause is InterruptedException)
            assertEquals(0, stops.get())
            FcitxDaemon.requireUserDataAvailable()
            FcitxDaemon.controlPlaneLease().use { assertEquals(2, lock.withLock { leaseCount() }) }
            assertEquals(1, lock.withLock { leaseCount() })
            lease.close()
            FcitxDaemon.beginUserDataBackup()
            assertEquals(1, stops.get())
            FcitxDaemon.finishUserDataBackup()
        } finally {
            lease.close()
            backup.cancel(true)
        }
    }

    @Test fun stopFailureReopensTheGuardForALaterControlPlane() {
        val failure = IllegalStateException("engine stop failed")
        stopFailure = failure
        assertSame(failure, runCatching { FcitxDaemon.beginUserDataBackup() }.exceptionOrNull())
        FcitxDaemon.requireUserDataAvailable()
        FcitxDaemon.controlPlaneLease().use { assertEquals(1, lock.withLock { leaseCount() }) }
        stopFailure = null
        FcitxDaemon.beginUserDataBackup()
        assertEquals(2, stops.get())
        FcitxDaemon.finishUserDataBackup()
    }
}
