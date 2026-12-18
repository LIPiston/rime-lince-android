package org.fcitx.fcitx5.android.core

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors

class InputEventQueueTest {
    private fun panel(text: String) = FcitxEvent.InputPanelEvent(
        FcitxEvent.InputPanelEvent.Data(FormattedText(arrayOf(text), intArrayOf(0), 0),
            FormattedText.Empty, FormattedText.Empty, emptyArray()))
    private fun commit(text: String) = FcitxEvent.CommitStringEvent(FcitxEvent.CommitStringEvent.Data(text, -1))

    private class RecordingDiagnostics : InputEventQueue.Diagnostics {
        val produced = mutableListOf<List<FcitxEvent<*>>>()
        val states = mutableListOf<Pair<Int, Long>>()
        override fun produced(batch: List<FcitxEvent<*>>) { produced += batch }
        override fun state(pendingBatches: Int, presentationReplaced: Long) {
            states += pendingBatches to presentationReplaced
        }
    }

    @Test fun withoutStatisticsOrBacklogTheOriginalListIsDeliveredDirectly() = runBlocking {
        val queue = InputEventQueue()
        val display = listOf(panel("n"))
        queue.offer(display)
        assertSame(display, queue.receive())
        val sideEffect = listOf(commit("你"), panel(""))
        queue.offer(sideEffect)
        assertSame(sideEffect, queue.receive())
    }

    @Test fun aSlowUiRetainsOnlyTheLatestPresentationBetweenEditorEvents() = runBlocking {
        val queue = InputEventQueue()
        repeat(10_000) { queue.offer(listOf(panel("$it"))) }
        queue.offer(listOf(FcitxEvent.CandidateListEvent(FcitxEvent.CandidateListEvent.Data())))
        val paged = FcitxEvent.PagedCandidateEvent(FcitxEvent.PagedCandidateEvent.Data.Empty)
        queue.offer(listOf(paged))
        assertEquals(listOf(panel("9999"), paged), queue.receive())
    }

    @Test fun diagnosticsReportActualBatchesAndPresentationReplacementWithoutChangingDelivery() = runBlocking {
        val diagnostics = RecordingDiagnostics()
        val queue = InputEventQueue(diagnostics = diagnostics)
        val first = listOf(panel("n"))
        val second = listOf(panel("ni"))
        val boundary = listOf(commit("你"))

        queue.offer(first)
        queue.offer(second)
        queue.offer(boundary)

        assertEquals(listOf(first, second, boundary), diagnostics.produced)
        assertEquals(2 to 1L, diagnostics.states.last())
        assertEquals(second, queue.receive())
        assertEquals(1 to 1L, diagnostics.states.last())
        assertEquals(boundary, queue.receive())
        assertEquals(0 to 1L, diagnostics.states.last())
    }

    @Test fun commitsAndReadyEventsKeepTheirOrderAndTheirAssociatedState() = runBlocking {
        val queue = InputEventQueue()
        queue.offer(listOf(panel("n")))
        queue.offer(listOf(panel("ni")))
        queue.offer(listOf(commit("你"), panel("")))
        queue.offer(listOf(FcitxEvent.ReadyEvent()))
        queue.offer(listOf(panel("h")))
        queue.offer(listOf(commit("好"), panel("")))
        assertEquals(listOf(panel("ni")), queue.receive())
        assertEquals(listOf(commit("你"), panel("")), queue.receive())
        assertEquals(listOf(FcitxEvent.ReadyEvent()), queue.receive())
        assertEquals(listOf(panel("h")), queue.receive())
        assertEquals(listOf(commit("好"), panel("")), queue.receive())
    }

    @Test fun inputBarriersSeparatePresentationAndRetainEveryEditorSideEffect() = runBlocking {
        val queue = InputEventQueue()
        val first = FcitxEvent.InputBarrierEvent(1).apply { inputSession = 7 }
        val second = FcitxEvent.InputBarrierEvent(2).apply { inputSession = 7 }
        val forwarded = FcitxEvent.KeyEvent(FcitxEvent.KeyEvent.Data(KeySym('x'.code), KeyStates(0u), 'x'.code, false, 0))
        val deleted = FcitxEvent.DeleteSurroundingEvent(FcitxEvent.DeleteSurroundingEvent.Data(1, 0))
        val candidates = FcitxEvent.PagedCandidateEvent(FcitxEvent.PagedCandidateEvent.Data.Empty)
        queue.offer(listOf(panel("n")))
        queue.offer(listOf(panel("ni"), candidates))
        queue.offer(listOf(commit("你")))
        queue.offer(listOf(first))
        queue.offer(listOf(second))
        queue.offer(listOf(forwarded, deleted))
        queue.offer(listOf(panel("h")))
        queue.offer(listOf(panel("hao")))

        withTimeout(2000) {
            assertEquals(listOf(panel("ni"), candidates), queue.receive())
            assertEquals(listOf(commit("你")), queue.receive())
            assertSame(first, queue.receive().single())
            assertSame(second, queue.receive().single())
            assertEquals(listOf(forwarded, deleted), queue.receive())
            assertEquals(listOf(panel("hao")), queue.receive())
        }
        assertEquals(7L, first.inputSession)
        assertEquals(FcitxEvent.EventType.InputBarrier, first.eventType)
    }

    @Test fun inputBarrierWaitsForCapacityWithoutBlockingOwnerReadsAndCancellationLeavesNoMarker() = runBlocking {
        val queue = InputEventQueue(highWatermark = 1)
        val owner = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        val barrier = FcitxEvent.InputBarrierEvent(2)
        try {
            queue.offer(listOf(commit("先提交")))
            val cancelled = launch(start = CoroutineStart.UNDISPATCHED) {
                queue.awaitCapacity()
                withContext(owner) { queue.offer(listOf(FcitxEvent.InputBarrierEvent(1))) }
            }
            assertFalse(cancelled.isCompleted)
            cancelled.cancelAndJoin()
            val admission = launch(start = CoroutineStart.UNDISPATCHED) {
                queue.awaitCapacity()
                withContext(owner) { queue.offer(listOf(barrier)) }
            }
            assertFalse(admission.isCompleted)
            withTimeout(2000) {
                assertEquals("candidate page", withContext(owner) { "candidate page" })
                assertEquals(listOf(commit("先提交")), queue.receive())
                admission.join()
                assertSame(barrier, queue.receive().single())
            }
        } finally {
            owner.close()
        }
    }



    @Test fun interactiveAdmissionWaitsForTheConsumerWithoutBlockingReads() = runBlocking {
        val queue = InputEventQueue(highWatermark = 1)
        queue.offer(listOf(commit("你")))
        var admitted = false
        val owner = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        try {
            val input = launch(start = CoroutineStart.UNDISPATCHED) {
                queue.awaitCapacity()
                withContext(owner) { admitted = true }
            }
            assertFalse(admitted)
            // A collector can ask native for a candidate page before it resumes draining events.
            assertEquals("candidate page", withTimeout(2000) { withContext(owner) { "candidate page" } })
            assertEquals(listOf(commit("你")), queue.receive())
            withTimeout(2000) { input.join() }
            assertTrue(admitted)
        } finally {
            owner.close()
        }
    }








}
