/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import android.view.inputmethod.InputConnection
import android.widget.EditText
import java.lang.reflect.Proxy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.FcitxImmediateState
import org.fcitx.fcitx5.android.core.InputKeyGate
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.broadcast.PreeditEmptyStateComponent
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateViewAdapter
import org.fcitx.fcitx5.android.input.cursor.CursorTracker
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.DeleteSelectionAction
import org.fcitx.fcitx5.android.input.keyboard.KeyAction.MoveSelectionAction
import org.fcitx.fcitx5.android.input.panel.PanelInputConnection
import org.fcitx.fcitx5.android.testing.FcitxDaemonTestDelegate
import org.fcitx.fcitx5.android.testing.FcitxDaemonTestShadow
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.wrapToUniqueComponent
import org.mechdancer.dependency.plusAssign
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [28],
    application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class, FcitxDaemonTestShadow::class]
)
class CommonKeyActionListenerBackspaceSwipeTest {

    private val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun tearDown() {
        engineScope.cancel()
        FcitxDaemonTestShadow.reset()
    }

    private data class Harness(
        val service: FcitxInputMethodService,
        val listener: CommonKeyActionListener,
        val adapter: HorizontalCandidateViewAdapter,
        val preeditState: PreeditEmptyStateComponent,
        val calls: MutableList<String>,
        val resetCount: () -> Int,
        val flushJobs: suspend () -> Unit,
        val close: suspend () -> Unit,
    )

    private fun harness(engineEmpty: Boolean = true): Harness {
        val gate = InputKeyGate().apply {
            running()
            prepare(1L, true)
            resolve(1L, true)
        }
        FcitxDaemonTestShadow.install(object : FcitxDaemonTestDelegate {
            override fun requireInputSession() = false
            override fun captureInputKey() = gate.capture()
            override fun canDeliverInputKey(ticket: InputKeyGate.Ticket) = gate.canDeliver(ticket)
            override fun releaseInputKey(ticket: InputKeyGate.Ticket) = gate.release(ticket)
        })

        val calls = java.util.Collections.synchronizedList(mutableListOf<String>())
        var resets = 0
        val api = Proxy.newProxyInstance(
            FcitxAPI::class.java.classLoader,
            arrayOf(FcitxAPI::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "isEmpty" -> engineEmpty
                "reset" -> {
                    resets++
                    calls += "reset"
                    Unit
                }
                else -> error("Unexpected engine API call: ${method.name}")
            }
        } as FcitxAPI
        val connection = object : FcitxConnection {
            override val interactiveDispatcher: CoroutineDispatcher? = null
            override val lifecycleScope = engineScope
            override fun <T> runImmediately(block: FcitxImmediateState.() -> T): T =
                runBlocking { block(api) }
            override suspend fun <T> runOnReady(block: suspend FcitxAPI.() -> T): T = block(api)
            override fun runIfReady(block: suspend FcitxAPI.() -> Unit) = Unit
        }
        val inputConnection = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader,
            arrayOf(InputConnection::class.java)
        ) { _, method, args ->
            when (method.name) {
                "setSelection" -> {
                    calls += "setSelection(${args[0]},${args[1]})"
                    true
                }
                "commitText" -> {
                    calls += "commitText(${args[0]},${args[1]})"
                    true
                }
                else -> false
            }
        } as InputConnection

        val service = Robolectric.buildService(FcitxInputMethodService::class.java).get().also {
            ReflectionHelpers.setField(it, "fcitx", connection)
            ReflectionHelpers.setField(it, "mStartedInputConnection", inputConnection)
            ReflectionHelpers.getField<CursorTracker>(it, "selection").resetTo(5, 5)
        }
        val adapter = HorizontalCandidateViewAdapter(ThemePreset.PixelLight)
        val horizontalCandidate = HorizontalCandidateComponent().also {
            ReflectionHelpers.setField(it, "adapter\$delegate", lazyOf(adapter))
        }
        val preeditState = PreeditEmptyStateComponent()
        val listener = CommonKeyActionListener()
        val scope = DynamicScope()
        scope += service.wrapToUniqueComponent()
        scope += horizontalCandidate
        scope += preeditState
        scope += listener

        @Suppress("UNCHECKED_CAST")
        val jobs: Channel<Job> = ReflectionHelpers.getField(service, "jobs")
        val consumer = service.startFcitxJobQueue()

        return Harness(
            service = service,
            listener = listener,
            adapter = adapter,
            preeditState = preeditState,
            calls = calls,
            resetCount = { resets },
            flushJobs = {
                val marker = CompletableDeferred<Unit>()
                service.postFcitxJob { marker.complete(Unit) }
                withTimeout(5_000) { marker.await() }
            },
            close = {
                jobs.cancel()
                consumer.join()
            }
        )
    }

    @Test fun swipeLeftClearsPagedPredictionsAndDeletesSelectionInOneSwipe() = runBlocking {
        val h = harness()
        try {
            assertTrue(h.preeditState.isEmpty)
            // Paged candidates always report total = -1 while candidates is non-empty.
            h.adapter.updateCandidates(arrayOf(CandidateWord("1", "的", "")), total = -1, activeIndex = -1)
            assertEquals(-1, h.adapter.total)
            assertEquals(1, h.adapter.candidates.size)

            h.listener.listener.onKeyAction(MoveSelectionAction(-1, 0), KeyActionListener.Source.Keyboard)
            h.listener.listener.onKeyAction(DeleteSelectionAction(-1), KeyActionListener.Source.Keyboard)
            h.flushJobs()

            assertEquals(1, h.resetCount())
            assertTrue(h.calls.contains("setSelection(4,5)"))
            assertTrue(h.calls.contains("commitText(,1)"))
            assertTrue(h.calls.contains("reset"))
        } finally {
            h.close()
        }
    }

    @Test fun swipeLeftDoesNotResetNewlyStartedEngineComposition() = runBlocking {
        val h = harness(engineEmpty = false)
        try {
            assertTrue(h.preeditState.isEmpty)
            h.adapter.updateCandidates(arrayOf(CandidateWord("1", "的", "")), total = -1, activeIndex = -1)

            h.listener.listener.onKeyAction(MoveSelectionAction(-1, 0), KeyActionListener.Source.Keyboard)
            h.listener.listener.onKeyAction(DeleteSelectionAction(-1), KeyActionListener.Source.Keyboard)
            h.flushJobs()

            assertEquals(0, h.resetCount())
            assertEquals(listOf("setSelection(4,5)", "commitText(,1)"), h.calls.toList())
        } finally {
            h.close()
        }
    }

    @Test fun swipeLeftStillOnlyResetsWhenPreeditIsNonEmpty() = runBlocking {
        val h = harness(engineEmpty = false)
        try {
            ReflectionHelpers.setField(h.preeditState, "isEmpty", false)
            assertFalse(h.preeditState.isEmpty)
            h.adapter.updateCandidates(arrayOf(CandidateWord("1", "你", "")), total = -1, activeIndex = -1)

            h.listener.listener.onKeyAction(MoveSelectionAction(-1, 0), KeyActionListener.Source.Keyboard)
            h.listener.listener.onKeyAction(DeleteSelectionAction(-1), KeyActionListener.Source.Keyboard)
            h.flushJobs()

            assertEquals(listOf("reset"), h.calls.toList())
            assertEquals(1, h.resetCount())
        } finally {
            h.close()
        }
    }

    @Test fun swipeRightDoesNotClearPagedPredictions() = runBlocking {
        val h = harness()
        try {
            h.adapter.updateCandidates(arrayOf(CandidateWord("1", "的", "")), total = -1, activeIndex = -1)

            h.listener.listener.onKeyAction(MoveSelectionAction(1, 0), KeyActionListener.Source.Keyboard)
            h.listener.listener.onKeyAction(DeleteSelectionAction(1), KeyActionListener.Source.Keyboard)
            h.flushJobs()

            assertTrue(h.calls.isEmpty())
            assertEquals(0, h.resetCount())
        } finally {
            h.close()
        }
    }

    @Test fun swipeRightThenLeftClearsPagedPredictionsAndDeletesSelection() = runBlocking {
        val h = harness()
        try {
            h.adapter.updateCandidates(arrayOf(CandidateWord("1", "的", "")), total = -1, activeIndex = -1)

            h.listener.listener.onKeyAction(MoveSelectionAction(1, 0), KeyActionListener.Source.Keyboard)
            assertEquals(0, h.resetCount())
            h.listener.listener.onKeyAction(MoveSelectionAction(-1, 0), KeyActionListener.Source.Keyboard)
            h.listener.listener.onKeyAction(DeleteSelectionAction(0), KeyActionListener.Source.Keyboard)
            h.flushJobs()

            assertEquals(1, h.resetCount())
            assertTrue(h.calls.contains("setSelection(4,5)"))
            assertTrue(h.calls.contains("commitText(,1)"))
            assertTrue(h.calls.contains("reset"))
        } finally {
            h.close()
        }
    }

    @Test fun swipeLeftSelectsAndDeletesWhenNoPreeditAndNoCandidates() = runBlocking {
        val h = harness()
        try {
            h.adapter.updateCandidates(emptyArray(), total = -1, activeIndex = -1)

            h.listener.listener.onKeyAction(MoveSelectionAction(-1, 0), KeyActionListener.Source.Keyboard)
            h.listener.listener.onKeyAction(DeleteSelectionAction(-1), KeyActionListener.Source.Keyboard)
            h.flushJobs()

            assertEquals(listOf("setSelection(4,5)", "commitText(,1)"), h.calls.toList())
            assertEquals(0, h.resetCount())
        } finally {
            h.close()
        }
    }

    @Test fun swipeLeftKeepsSelectingPanelEditorEvenWhenPagedPredictionsRemain() = runBlocking {
        val h = harness()
        try {
            val editor = EditText(h.service).apply {
                setText("hello")
                setSelection(5)
            }
            h.service.panelInputConnection = PanelInputConnection(editor)
            h.adapter.updateCandidates(arrayOf(CandidateWord("1", "的", "")), total = -1, activeIndex = -1)

            h.listener.listener.onKeyAction(MoveSelectionAction(-1, 0), KeyActionListener.Source.Keyboard)
            h.listener.listener.onKeyAction(DeleteSelectionAction(-1), KeyActionListener.Source.Keyboard)
            h.flushJobs()

            assertEquals("hell", editor.text.toString())
            assertEquals(0, h.resetCount())
        } finally {
            h.close()
        }
    }
}
