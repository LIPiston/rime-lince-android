/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.fcitx.directrime.Snapshot
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class, NativeTestShadow::class])
class RimeSwitchOwnerTest {
    private lateinit var backend: DirectRimeBackend
    private lateinit var owner: ExecutorCoroutineDispatcher
    private lateinit var native: SwitchNative

    @Before fun prepare() {
        backend = DirectRimeBackend(RuntimeEnvironment.getApplication())
        owner = ReflectionHelpers.getField(backend, "owner")
        ReflectionHelpers.setField(backend, "started", true)
        ReflectionHelpers.setField(backend, "schemas", listOf("lince" to "猞猁拼音", "other" to "其他方案"))
        native = SwitchNative()
        NativeTestShadow.delegate = native
    }

    @After fun close() {
        ReflectionHelpers.setField(backend, "started", false)
        ReflectionHelpers.getField<CoroutineScope>(backend, "engineScope").cancel()
        backend.lifeCycleScope.cancel()
        val events = ReflectionHelpers.getField<InputEventQueue>(backend, "events")
        ReflectionHelpers.getField<Channel<Unit>>(events, "available").cancel()
        owner.close()
    }

    private suspend fun target() = backend.rimeSwitchSettings()!!.let {
        RimeSwitches.controls(it.actions, it.inputSession).single().targets.single()
    }

    private suspend fun bind() {
        val generation = backend.invalidateInputSession()
        backend.prepareInputSession(generation, "editor", CapabilityFlags.DefaultFlags, true)
        backend.startInputSession(generation, "editor")
    }

    @Test fun standaloneSettingsCloseTheirSessionAndTheNextEditorSeesTheSameChoice() = runBlocking {
        val target = target()
        assertTrue(backend.setRimeSwitchIfCurrent(target, false))
        assertFalse(native.enabled)
        assertNull(ReflectionHelpers.getField<Any?>(backend, "binding"))
        assertNull(ReflectionHelpers.getField<Snapshot?>(backend, "snapshot"))
        assertNull(backend.captureInputKey())
        assertEquals(listOf("settings:begin", "settings:end", "settings:begin", "set:prediction:false", "settings:end"), native.calls)
        bind()
        assertFalse(backend.statusAreaActionsCached.single { it.name == "prediction" }.isChecked)
        assertEquals("editor", native.program)
        assertEquals(1L, native.generation)
    }

    @Test fun activeToolbarAndSettingsUseOneNativeStateWithoutRebindingTheEditor() = runBlocking {
        bind()
        val target = target()
        val generation = backend.inputSession
        assertTrue(backend.setRimeSwitchIfCurrent(target, false))
        assertFalse(backend.statusAreaActionsCached.single { it.name == "prediction" }.isChecked)
        backend.activateAction(1000)
        val read = backend.rimeSwitchSettings()!!
        assertTrue(read.actions.single { it.name == "prediction" }.isChecked)
        assertEquals(generation, backend.inputSession)
        assertEquals(1, native.calls.count { it.startsWith("begin:") })
        assertFalse(backend.setRimeSwitchIfCurrent(target.copy(schema = "other"), false))
        assertFalse(backend.setRimeSwitchIfCurrent(target.copy(option = "deleted"), false))
        assertEquals(2, native.calls.count { it.startsWith("set:") })
    }

    @Test fun idleMutationReturnsTheNewValuesWithoutOpeningAnotherSession() = runBlocking {
        val target = target()
        native.calls.clear()
        val result = backend.updateRimeSwitch(target, false)
        assertTrue(result.applied)
        assertFalse(result.settings!!.actions.single { it.name == "prediction" }.isChecked)
        assertEquals(listOf("settings:begin", "set:prediction:false", "settings:end"), native.calls)
        assertFalse(backend.updateRimeSwitch(target.copy(schema = "stale"), true).applied)
        assertFalse(native.enabled)
        assertNull(ReflectionHelpers.getField<Snapshot?>(backend, "snapshot"))
    }

    @Test fun editorChangeDuringOptionsReadNeverRelabelsTheOldSettings() = runBlocking {
        native.onOptions = { backend.invalidateInputSession() }
        assertNull(backend.rimeSwitchSettings())
        assertEquals(listOf("settings:begin", "settings:end"), native.calls)
    }

    @Test fun inactiveBindingCanReadSwitchesAndStillPromoteOnTheFirstKey() = runBlocking {
        val generation = backend.invalidateInputSession()
        backend.prepareInputSession(generation, "terminal", CapabilityFlags.DefaultFlags, false)
        backend.startInputSession(generation, "terminal")
        val target = target()
        assertEquals(generation, backend.inputSession)
        assertTrue(backend.setRimeSwitchIfCurrent(target, false))
        assertNull(ReflectionHelpers.getField<Snapshot?>(backend, "snapshot"))
        assertNull(backend.captureInputKey())
        assertTrue(backend.requireInputSession(generation))
        backend.focus(true)
        assertEquals("terminal", native.program)
        assertEquals(generation, native.generation)
        assertFalse(backend.statusAreaActionsCached.single { it.name == "prediction" }.isChecked)
    }

    @Test fun repeatedIdleReadsKeepDisplayedTargetsValidAndRejectAnEditorArrivingDuringRead() = runBlocking {
        val target = target()
        assertEquals(target, target())
        assertTrue(backend.setRimeSwitchIfCurrent(target, false))
        native.onSettingsBegin = { backend.invalidateInputSession() }
        assertNull(backend.rimeSwitchSettings())
        assertTrue(native.calls.last() == "settings:end")
        assertFalse(backend.setRimeSwitchIfCurrent(target, true))
    }

    @Test fun idleSchemaSwitchRejectsAnEpochAdvanceBeforeApplyingAnything() = runBlocking {
        val expectedSession = backend.inputSession
        native.onSettingsBegin = { backend.invalidateInputSession() }

        val result = backend.updateRimeSchema("other", expectedSession)

        assertFalse(result.applied)
        assertNull(result.settings)
        assertEquals("lince", native.schema)
        assertEquals(listOf("settings:begin", "settings:end"), native.calls)
        assertFalse(backend.updateRimeSchema("other", expectedSession).applied)
        assertEquals(listOf("settings:begin", "settings:end"), native.calls)
    }

    @Test fun idleSchemaSwitchUsesTheNativeRevisionAndPersistsForTheNextEditor() = runBlocking {
        val generation = backend.invalidateInputSession()
        backend.prepareInputSession(generation, "settings", CapabilityFlags.DefaultFlags, false)
        backend.startInputSession(generation, "settings")
        val result = backend.updateRimeSchema("other", generation)

        assertTrue(result.applied)
        assertEquals(generation, result.settings!!.inputSession)
        assertTrue(result.settings.actions.first { it.name == "rime" }.menu!!.first { it.name == "other" }.isChecked)
        assertEquals(listOf("settings:begin", "schema:other", "settings:end"), native.calls)
        bind()
        assertEquals("other", native.schema)
    }

    @Test fun preparedEditorsPreventIdleInspectionFromTakingOverTheirBinding() = runBlocking {
        val generation = backend.invalidateInputSession()
        backend.prepareInputSession(generation, "pending-editor", CapabilityFlags.DefaultFlags, true)
        assertNull(backend.rimeSwitchSettings())
        assertFalse(backend.setRimeSwitchIfCurrent(RimeSwitchTarget(generation, "lince", "prediction"), false))
        assertTrue(native.calls.isEmpty())
        assertEquals(generation, backend.inputSession)
    }

    @Test fun queuedSettingsAreRecheckedAfterAnEditorChangeOnTheOwner() = runBlocking {
        bind()
        val target = target()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocker = launch(owner) { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        try {
            check(entered.await(5, TimeUnit.SECONDS))
            val result = async(start = CoroutineStart.UNDISPATCHED) { backend.setRimeSwitchIfCurrent(target, false) }
            backend.invalidateInputSession()
            release.countDown()
            assertFalse(withTimeout(5000) { result.await() })
            assertTrue(native.calls.none { it.startsWith("set:") })
        } finally { release.countDown(); blocker.join() }
    }

    private class SwitchNative : NativeTestDelegate {
        var generation = 0L
        var revision = 0L
        var enabled = true
        var schema = "lince"
        var program = ""
        val calls = mutableListOf<String>()
        var onSettingsBegin: (() -> Unit)? = null
        var onOptions: (() -> Unit)? = null
        private fun snapshot(ready: Boolean = true) = Snapshot(generation, ++revision, revision, false,
            if (ready) 0 else 2, "", "", schema, false, 0, true, 0,
            emptyArray(), emptyArray(), emptyArray(), if (schema == "other") "其他方案" else "猞猁拼音", 0, "", emptyArray())
        override fun beginSettings(): Snapshot {
            calls += "settings:begin"
            onSettingsBegin?.invoke()
            return snapshot()
        }
        override fun endSettings() { calls += "settings:end" }
        override fun sessionStats() = longArrayOf(0, 0, 0)
        override fun beginInput(value: Long, program: String, sensitive: Boolean,
            reuseAcrossApps: Boolean, resetAscii: Boolean): Snapshot {
            check(value > generation)
            generation = value
            this.program = program
            calls += "begin:$value"
            return snapshot()
        }
        override fun end(value: Long): Snapshot {
            calls += "end:$value"
            return snapshot(false)
        }
        override fun action(value: Long, previous: Long, action: Int, index: Int, name: String): Snapshot {
            if (action == 3) {
                check(value == generation && previous == revision && name == "other")
                schema = name
                calls += "schema:$name"
                return snapshot()
            }
            check(value == generation && previous == revision && action == 8 && name == "prediction")
            enabled = index == 1
            calls += "set:$name:$enabled"
            return snapshot()
        }
        override fun options(): Array<String> {
            onOptions?.invoke()
            return arrayOf("prediction", if (enabled) "联想开 → 联想关" else "联想关 → 联想开",
                if (enabled) "1" else "0", "")
        }
    }
}
