/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import android.view.View
import android.view.inputmethod.BaseInputConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.FcitxImmediateState
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.input.cursor.CursorTracker
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy

/** Exercise the real commit handler and FIFO: a produced commit is not itself a learning ack. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class PredictionCommitDeliveryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private data class Ack(val generation: Long, val token: String, val accepted: Boolean)
    private val acks = mutableListOf<Ack>()

    @After fun close() { scope.cancel() }

    private fun service(accepted: Boolean?, sensitive: Boolean = false, active: Boolean = true,
                        panel: Boolean = false): FcitxInputMethodService {
        val api = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader, arrayOf(FcitxAPI::class.java)) { _, method, args ->
            check(method.name == "acknowledgePredictionCommit") { "Unexpected ${method.name}" }
            acks += Ack(args!![0] as Long, args[1] as String, args[2] as Boolean)
            Unit
        } as FcitxAPI
        return Robolectric.buildService(FcitxInputMethodService::class.java).get().also { service ->
            service.fcitx = object : FcitxConnection {
                override val lifecycleScope = scope
                override fun <T> runImmediately(block: FcitxImmediateState.() -> T): T = error("Unexpected immediate read")
                override suspend fun <T> runOnReady(block: suspend FcitxAPI.() -> T): T = block(api)
                override fun runIfReady(block: suspend FcitxAPI.() -> Unit) = error("Unexpected unqueued call")
            }
            if (active) service.editorSession.start(EditorSessionTracker.Editor("fixture", 1, 1, 0), false)
            val flags = if (sensitive) CapabilityFlags(CapabilityFlag.Sensitive) else CapabilityFlags.DefaultFlags
            ReflectionHelpers.setField(service, "capabilityFlags", flags.flags.toLong())
            ReflectionHelpers.getField<CursorTracker>(service, "selection").resetTo(0)
            if (accepted != null) {
                val editor = object : BaseInputConnection(View(service), true) {
                    override fun commitText(text: CharSequence?, newCursorPosition: Int) = accepted
                }
                ReflectionHelpers.setField(service, "mStartedInputConnection", editor)
                if (panel) service.panelInputConnection = editor
            }
        }
    }

    private fun deliver(service: FcitxInputMethodService, token: String = "grant:event") = runBlocking {
        val event = FcitxEvent.CommitStringEvent(FcitxEvent.CommitStringEvent.Data("你好", -1)).apply {
            inputSession = 7L
            predictionLearningToken = token
        }
        ReflectionHelpers.callInstanceMethod<Unit>(service, "handleFcitxEvent",
            ReflectionHelpers.ClassParameter.from(FcitxEvent::class.java, event))
        val jobs = ReflectionHelpers.getField<Channel<Job>>(service, "jobs")
        assertTrue("No ack may bypass the existing service FIFO", acks.isEmpty())
        if (token.isNotEmpty()) {
            val job = withTimeout(5_000) { jobs.receive() }
            job.start()
            withTimeout(5_000) { job.join() }
            assertFalse(job.isCancelled)
        }
        assertTrue(jobs.tryReceive().isFailure)
        jobs.cancel()
    }

    @Test fun acceptedMainEditorRequestAcknowledgesTheOriginalGenerationAndToken() {
        deliver(service(true))
        assertEquals(listOf(Ack(7L, "grant:event", true)), acks)
    }

    @Test fun failedOrAbsentConnectionNeverAcknowledgesSuccess() {
        for (accepted in listOf(false, null)) {
            acks.clear()
            deliver(service(accepted))
            assertEquals(listOf(Ack(7L, "grant:event", false)), acks)
        }
    }

    @Test fun sensitiveInactiveAndInternalPanelCommitsCannotTrain() {
        for (service in listOf(service(true, sensitive = true), service(true, active = false), service(true, panel = true))) {
            acks.clear()
            deliver(service)
            assertEquals(listOf(Ack(7L, "grant:event", false)), acks)
        }
    }

    @Test fun commitsWithoutOwnerTokenNeverEnterTheLearningQueue() {
        deliver(service(true), token = "")
        assertTrue(acks.isEmpty())
    }
}
