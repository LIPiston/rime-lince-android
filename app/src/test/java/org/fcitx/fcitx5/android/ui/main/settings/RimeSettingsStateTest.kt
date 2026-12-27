/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableSharedFlow
import org.fcitx.fcitx5.android.core.*
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class RimeSettingsStateTest {
    private class Fixture {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val events = MutableSharedFlow<FcitxEvent<*>>()
        var session = 3L
        var reads = 0
        var invalidations = 0
        var read: suspend () -> RimeSwitchSettings? = { settings() }
        var update: suspend (RimeSwitchTarget, Boolean) -> RimeSwitchUpdate = { _, _ ->
            RimeSwitchUpdate(true, settings(5))
        }
        fun settings(revision: Long = 1) = RimeSwitchSettings(session,
            arrayOf(Action(1, false, false, false, "rime", "", "Rime", "", emptyArray())), revision)
        private val api = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader,
            arrayOf(FcitxAPI::class.java)) { _, method, _ ->
            when (method.name) {
                "getEventFlow" -> events
                "getInputSession" -> session
                else -> error("Unexpected immediate read: ${method.name}")
            }
        } as FcitxAPI
        val connection = object : FcitxConnection {
            override fun <T> runImmediately(block: FcitxImmediateState.() -> T) = block(api)
            override suspend fun <T> runOnReady(block: suspend FcitxAPI.() -> T): T {
                val operations = object : FcitxAPI by api {
                    override suspend fun rimeSwitchSettings(): RimeSwitchSettings? {
                        reads++
                        return read()
                    }
                    override suspend fun updateRimeSwitch(target: RimeSwitchTarget, enabled: Boolean) = update(target, enabled)
                }
                return block(operations)
            }
            override fun runIfReady(block: suspend FcitxAPI.() -> Unit) = Unit
            override val lifecycleScope = scope
        }
        val model = RimeSettingsState(connection, scope) { invalidations++ }
        suspend fun status(revision: Long, generation: Long = session) {
            events.emit(FcitxEvent.StatusAreaEvent(FcitxEvent.StatusAreaEvent.Data(settings().actions,
                DirectRimeInputMethodEntryCache().get(false, "lince", "猞猁拼音", "猞猁拼音"), revision))
                .apply { inputSession = generation })
        }
    }

    @Test fun entryAndPagesShareOneInflightReadAndCurrentStatusNeedsNoRead() = runBlocking {
        val f = Fixture()
        try {
            val gate = CompletableDeferred<RimeSwitchSettings?>()
            f.read = { gate.await() }
            f.model.start()
            repeat(6) { f.model.ensureLoaded() }
            assertEquals(1, f.reads)
            gate.complete(f.settings())
            assertTrue(f.model.state.value.available)
            f.model.ensureLoaded()
            f.status(2)
            assertEquals(1, f.reads)
            assertEquals(2L, f.model.state.value.settings!!.displayRevision)
            f.status(3, generation = 2)
            assertEquals(2L, f.model.state.value.settings!!.displayRevision)
            f.events.emit(FcitxEvent.ReadyEvent())
            assertEquals(1, f.reads)
        } finally { f.scope.cancel() }
    }

    @Test fun maintenanceDisablesRetainedValuesAndReadsOnceAfterCompletion() = runBlocking {
        val f = Fixture()
        try {
            f.model.start()
            val old = f.model.state.value.settings
            f.events.emit(FcitxEvent.RimeSettingsEvent(false))
            assertFalse(f.model.state.value.available)
            assertSame(old, f.model.state.value.settings)
            repeat(4) { f.model.ensureLoaded() }
            f.status(9)
            assertEquals(1, f.reads)
            f.events.emit(FcitxEvent.RimeSettingsEvent(true))
            assertEquals(2, f.reads)
            assertTrue(f.model.state.value.available)
            assertEquals(2, f.invalidations)
        } finally { f.scope.cancel() }
    }

    @Test fun staleReturningReadIsReplacedAndQueuedStatusCannotUndoReadback() = runBlocking {
        val f = Fixture()
        try {
            val gate = CompletableDeferred<RimeSwitchSettings?>()
            f.read = { if (f.reads == 1) gate.await() else f.settings(4) }
            f.model.start()
            val stale = f.settings()
            f.session++
            gate.complete(stale)
            assertEquals(2, f.reads)
            assertEquals(f.session, f.model.state.value.settings!!.inputSession)
            f.model.setSwitch(RimeSwitchTarget(f.session, "lince", "prediction"), false)
            assertEquals(5L, f.model.state.value.settings!!.displayRevision)
            f.status(2)
            assertEquals(5L, f.model.state.value.settings!!.displayRevision)
            assertEquals(2, f.reads)
        } finally { f.scope.cancel() }
    }

    @Test fun failedReadCanRetryAndCancellationClosesPendingWork() = runBlocking {
        val f = Fixture()
        try {
            f.read = { error("read failed") }
            f.model.start()
            assertEquals("read failed", f.model.state.value.error)
            val pending = CompletableDeferred<Unit>()
            var cancelled = false
            f.read = { try { pending.await(); f.settings() } finally { cancelled = true } }
            f.model.ensureLoaded()
            assertEquals(2, f.reads)
            f.scope.cancel()
            assertTrue(cancelled)
        } finally { f.scope.cancel() }
    }

    @Test fun nullReadDoesNotBecomeAPermanentlyUnavailableLoadedState() = runBlocking {
        val f = Fixture()
        try {
            f.read = { null }
            f.model.start()
            assertFalse(f.model.state.value.available)

            f.read = { f.settings(2) }
            f.model.ensureLoaded()

            assertEquals(2, f.reads)
            assertTrue(f.model.state.value.available)
            assertEquals(2L, f.model.state.value.settings!!.displayRevision)
        } finally { f.scope.cancel() }
    }

    @Test fun successfulReadClearsAStaleRejectedMutation() = runBlocking {
        val f = Fixture()
        try {
            f.model.start()
            f.update = { _, _ -> RimeSwitchUpdate(false, f.settings()) }
            val target = RimeSwitchTarget(f.session, "lince", "prediction")
            f.model.setSwitch(target, false)
            assertTrue(f.model.state.value.rejected)

            f.read = { f.settings(2) }
            f.events.emit(FcitxEvent.RimeSettingsEvent(false))
            f.events.emit(FcitxEvent.RimeSettingsEvent(true))

            assertTrue(f.model.state.value.available)
            assertFalse(f.model.state.value.rejected)
            assertEquals(2L, f.model.state.value.settings!!.displayRevision)
        } finally { f.scope.cancel() }
    }

    @Test fun readbackAfterAnOlderEventWinsAndMutationFailureRemainsVisibleAfterRecovery() = runBlocking {
        val f = Fixture()
        try {
            f.model.start()
            val result = CompletableDeferred<RimeSwitchUpdate>()
            f.update = { _, _ -> result.await() }
            val target = RimeSwitchTarget(f.session, "lince", "prediction")
            f.model.setSwitch(target, false)
            f.status(2)
            result.complete(RimeSwitchUpdate(true, f.settings(5)))
            assertEquals(5L, f.model.state.value.settings!!.displayRevision)
            f.read = { f.settings(6) }
            f.update = { _, _ -> error("save failed") }
            f.model.setSwitch(target, true)
            assertEquals("save failed", f.model.state.value.error)
            assertTrue(f.model.state.value.available)
            assertEquals(2, f.reads)
        } finally { f.scope.cancel() }
    }

    @Test fun readFromBeforeMaintenanceCannotBecomeAvailableAfterCompletion() = runBlocking {
        val f = Fixture()
        try {
            val before = CompletableDeferred<RimeSwitchSettings?>()
            val after = CompletableDeferred<RimeSwitchSettings?>()
            f.read = { if (f.reads == 1) before.await() else after.await() }
            f.model.start()
            f.events.emit(FcitxEvent.RimeSettingsEvent(false))
            f.events.emit(FcitxEvent.RimeSettingsEvent(true))
            before.complete(f.settings(4))
            assertFalse(f.model.state.value.available)
            assertEquals(2, f.reads)
            after.complete(f.settings(5))
            assertTrue(f.model.state.value.available)
            assertEquals(5L, f.model.state.value.settings!!.displayRevision)
        } finally { f.scope.cancel() }
    }

    @Test fun appliedMutationWithConcurrentStatusQuarantinesOldValueUntilFreshReadback() = runBlocking {
        val f = Fixture()
        try {
            f.model.start()
            f.model.ensureLoaded()
            val result = CompletableDeferred<RimeSwitchUpdate>()
            val readback = CompletableDeferred<RimeSwitchSettings?>()
            f.update = { _, _ -> result.await() }
            f.read = { readback.await() }
            val target = RimeSwitchTarget(f.session, "lince", "prediction")

            assertTrue(f.model.setSwitch(target, false))
            f.status(2) // Publishes a competing version while the absolute write is in flight.
            result.complete(RimeSwitchUpdate(true, null))

            assertFalse(f.model.state.value.busy)
            assertTrue(f.model.state.value.loading)
            assertFalse(f.model.state.value.available)

            readback.complete(f.settings(6))
            assertTrue(f.model.state.value.available)
            assertEquals(6L, f.model.state.value.settings!!.displayRevision)
        } finally { f.scope.cancel() }
    }

    @Test fun switchAcceptsOneAbsoluteTargetAndRejectsAnotherWhileReadbackIsPending() = runBlocking {
        val f = Fixture()
        try {
            f.model.start()
            val target = RimeSwitchTarget(f.session, "lince", "prediction")
            val result = CompletableDeferred<RimeSwitchUpdate>()
            val requested = mutableListOf<Boolean>()
            f.update = { _, enabled ->
                requested += enabled
                result.await()
            }

            assertTrue(f.model.setSwitch(target, false))
            assertFalse(f.model.setSwitch(target, true))
            assertEquals(listOf(false), requested)
            assertTrue(f.model.state.value.busy)

            result.complete(RimeSwitchUpdate(true, f.settings(5)))
            assertFalse(f.model.state.value.busy)
            assertEquals(5L, f.model.state.value.settings!!.displayRevision)
        } finally { f.scope.cancel() }
    }
}
