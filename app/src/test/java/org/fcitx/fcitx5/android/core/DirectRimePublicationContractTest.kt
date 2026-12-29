/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class, NativeTestShadow::class])
class DirectRimePublicationContractTest {
    private lateinit var backend: DirectRimeBackend
    private lateinit var owner: ExecutorCoroutineDispatcher
    private lateinit var native: PublicationNative
    private lateinit var initial: Snapshot
    private var generation = 0L
    private val publicationState: DirectRimePublicationState
        get() = ReflectionHelpers.getField(backend, "publicationState")

    @Before fun prepare() {
        backend = DirectRimeBackend(RuntimeEnvironment.getApplication())
        owner = ReflectionHelpers.getField(backend, "owner")
        ReflectionHelpers.setField(backend, "started", true)
        ReflectionHelpers.setField(backend, "schemas", listOf("fixture" to "Fixture"))
        generation = backend.invalidateInputSession()
        backend.prepareInputSession(generation, "editor", CapabilityFlags.DefaultFlags, true)
        ReflectionHelpers.getField<InputKeyGate>(backend, "keyGate").apply {
            running()
            resolve(generation, true)
        }
        initial = snapshot(revision = 1)
        ReflectionHelpers.setField(backend, "snapshot", initial)
        native = PublicationNative(generation)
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

    private fun snapshot(
        generation: Long = this.generation,
        revision: Long,
        gate: Int = 0,
        handled: Boolean = false,
        commit: String = "",
        inputStatistics: Long = -1,
        tabsRevision: Long = 8,
        preedit: String = "ni",
        candidates: Array<String> = arrayOf("你")
    ) = Snapshot(
        generation, revision, 0, handled, gate, commit, preedit, "fixture", false,
        0, true, preedit.toByteArray().size, candidates, Array(candidates.size) { "注" },
        if (preedit.isEmpty()) emptyArray() else arrayOf("同标签"),
        "Fixture", 0, candidates.firstOrNull().orEmpty(), Array(candidates.size) { "${it + 1}" },
        inputStatistics, tabsRevision
    )

    @Test fun predictionBackspacePublishesEmptyMenuAndOnlyNextPressReachesEditor() = runBlocking {
        ReflectionHelpers.setField(backend, "snapshot",
            snapshot(revision = 1, preedit = "", candidates = arrayOf("学习")))
        val received = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) {
                backend.eventFlow.takeWhile {
                    !(it is FcitxEvent.KeyEvent && it.data.timestamp == 4 && it.data.up)
                }.toList()
            }
        }
        val dismissed = snapshot(revision = 2, handled = true, preedit = "", candidates = emptyArray())
        native.nextKey = dismissed
        backend.sendKey(0xff08, 0u, 0, false, 1)
        native.nextKey = Snapshot.reusePresentation(dismissed, 3)
        backend.sendKey(0xff08, 0u, 0, true, 2)
        native.nextKey = Snapshot.reusePresentation(dismissed, 4)
        backend.sendKey(0xff08, 0u, 0, false, 3)
        native.nextKey = Snapshot.reusePresentation(dismissed, 5)
        backend.sendKey(0xff08, 0u, 0, true, 4)

        val events = received.await()
        assertFalse(events.any { it is FcitxEvent.CommitStringEvent })
        val menu = events.filterIsInstance<FcitxEvent.PagedCandidateEvent>().last()
        assertTrue(menu.data.candidates.isEmpty())
        val forwarded = events.filterIsInstance<FcitxEvent.KeyEvent>()
        assertEquals(listOf(3), forwarded.map { it.data.timestamp })
        assertTrue(forwarded.all { it.data.sym.sym == 0xff08 && !it.data.up })
        assertTrue(events.all { it.inputSession == generation })
    }

    @Test fun predictionContextResetPublishesFreshMenuAndRejectsAnOldGeneration() = runBlocking {
        ReflectionHelpers.setField(backend, "snapshot",
            snapshot(revision = 1, preedit = "", candidates = arrayOf("学习")))
        native.nextAction = snapshot(revision = 2, preedit = "", candidates = emptyArray())
        val received = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) { backend.eventFlow.first { it is FcitxEvent.PagedCandidateEvent } }
        }
        backend.resetPredictionLearning(generation - 1)
        assertEquals(0, native.predictionResets)
        assertTrue(native.actions.isEmpty())

        backend.resetPredictionLearning(generation)
        val menu = received.await() as FcitxEvent.PagedCandidateEvent
        assertTrue(menu.data.candidates.isEmpty())
        assertEquals(generation, menu.inputSession)
        assertEquals(1, native.predictionResets)
        assertEquals(listOf(13), native.actions)
        assertEquals("", ReflectionHelpers.getField<Snapshot>(backend, "snapshot").commit)
    }

    @Test fun completeBatchKeepsSideEffectsBeforePresentationAndStampsDisplayedTargets() = runBlocking {
        native.nextKey = snapshot(
            revision = 2,
            handled = true,
            commit = "你",
            inputStatistics = 2L shl 1,
            tabsRevision = 9
        )
        val received = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) { backend.eventFlow.take(6).toList() }
        }

        run {
            backend.sendKey(' ', 0u, 0, false, 0)
        }

        val events = received.await()
        assertEquals(
            listOf(
                FcitxEvent.EventType.Commit,
                FcitxEvent.EventType.ClientPreedit,
                FcitxEvent.EventType.InputPanel,
                FcitxEvent.EventType.PagedCandidate,
                FcitxEvent.EventType.Change,
                FcitxEvent.EventType.StatusArea
            ),
            events.map { it.eventType }
        )
        assertTrue(events.all { it.inputSession == generation })

        val commit = events[0] as FcitxEvent.CommitStringEvent
        assertEquals("你", commit.data.text)

        val panel = events[2] as FcitxEvent.InputPanelEvent
        val tab = requireNotNull(panel.data.tabs.single().tabTarget)
        assertEquals(CandidateTabActionContext(generation, 9), tab.context)
        assertEquals(0, tab.id)

        val candidates = events[3] as FcitxEvent.PagedCandidateEvent
        assertEquals(backend.candidateActionContext, candidates.candidateActionContext)
        val target = requireNotNull(candidates.data.candidates.single().selectionTarget)
        assertEquals(backend.candidateActionContext, target.context)
        assertEquals(0, target.index)
        assertFalse(target.global)
    }

    @Test fun staleGenerationAndExpiredGateLeavePublicationStateUntouched() = runBlocking {
        ReflectionHelpers.setField(publicationState, "candidateVersion", 13L)
        ReflectionHelpers.setField(publicationState, "publishedGeneration", generation)
        val cachedCandidate = FcitxEvent.PagedCandidateEvent(FcitxEvent.PagedCandidateEvent.Data.Empty)
        ReflectionHelpers.setField(publicationState, "frontendFrame",
            publicationState.publicationFrame().copy(candidateEvent = cachedCandidate))
        val client = backend.clientPreeditCached
        val panel = backend.inputPanelCached
        val ime = backend.inputMethodEntryCached
        val status = backend.statusAreaActionsCached
        val unexpected = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(300) { backend.eventFlow.first() }
        }

        native.nextKey = snapshot(generation = generation + 1, revision = 2, handled = true)
        backend.sendKey('a', 0u, 1, false, 0)
        native.nextKey = snapshot(revision = 3, gate = 3, handled = true)
        backend.sendKey('b', 0u, 2, false, 0)

        assertNull(unexpected.await())
        assertSame(initial, ReflectionHelpers.getField<Snapshot>(backend, "snapshot"))
        assertEquals(13L, backend.candidateActionContext.version)
        assertEquals(generation, ReflectionHelpers.getField<Long>(publicationState, "publishedGeneration"))
        assertSame(cachedCandidate, backend.candidateEventCached)
        assertSame(client, backend.clientPreeditCached)
        assertSame(panel, backend.inputPanelCached)
        assertSame(ime, backend.inputMethodEntryCached)
        assertSame(status, backend.statusAreaActionsCached)
    }

    @Test fun unchangedReleaseAdvancesOnlyTheNativeSnapshot() = runBlocking {
        ReflectionHelpers.setField(publicationState, "candidateVersion", 21L)
        ReflectionHelpers.setField(publicationState, "publishedGeneration", generation)
        val cachedCandidate = FcitxEvent.PagedCandidateEvent(FcitxEvent.PagedCandidateEvent.Data.Empty)
        ReflectionHelpers.setField(publicationState, "frontendFrame",
            publicationState.publicationFrame().copy(candidateEvent = cachedCandidate))
        val client = backend.clientPreeditCached
        val panel = backend.inputPanelCached
        val ime = backend.inputMethodEntryCached
        val status = backend.statusAreaActionsCached
        val next = Snapshot.reusePresentation(initial, 2)
        native.nextKey = next
        val unexpected = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeoutOrNull(300) { backend.eventFlow.first() }
        }

        backend.sendKey('a', 0u, 1, true, 0)

        assertNull(unexpected.await())
        assertSame(next, ReflectionHelpers.getField<Snapshot>(backend, "snapshot"))
        assertEquals(2L, ReflectionHelpers.getField<Snapshot>(backend, "snapshot").revision)
        assertEquals(21L, backend.candidateActionContext.version)
        assertEquals(generation, ReflectionHelpers.getField<Long>(publicationState, "publishedGeneration"))
        assertSame(cachedCandidate, backend.candidateEventCached)
        assertSame(client, backend.clientPreeditCached)
        assertSame(panel, backend.inputPanelCached)
        assertSame(ime, backend.inputMethodEntryCached)
        assertSame(status, backend.statusAreaActionsCached)
    }

    @Test fun forcedRefreshResendsCandidatesWithoutReplayingCommitOrAdvancingVersion() = runBlocking {
        val committed = snapshot(revision = 2, handled = true, commit = "你")
        native.nextKey = committed
        val received = async(start = CoroutineStart.UNDISPATCHED) {
            withTimeout(5_000) {
                backend.eventFlow.filter {
                    it is FcitxEvent.CommitStringEvent || it is FcitxEvent.PagedCandidateEvent
                }.take(3).toList()
            }
        }

        backend.sendKey(' ', 0u, 0, false, 0)
        val firstVersion = backend.candidateActionContext
        val refreshed = Snapshot.reusePresentation(committed, 3)
        native.nextAction = refreshed
        backend.setCandidatePagingMode(1)

        val events = received.await()
        assertEquals(
            listOf(
                FcitxEvent.EventType.Commit,
                FcitxEvent.EventType.PagedCandidate,
                FcitxEvent.EventType.PagedCandidate
            ),
            events.map { it.eventType }
        )
        assertEquals(1, events.count { it is FcitxEvent.CommitStringEvent })
        val candidates = events.filterIsInstance<FcitxEvent.PagedCandidateEvent>()
        assertEquals(firstVersion, candidates[0].candidateActionContext)
        assertEquals(firstVersion, candidates[1].candidateActionContext)
        assertEquals(firstVersion, backend.candidateActionContext)
        assertEquals(
            candidates[0].data.candidates.single().selectionTarget?.context,
            candidates[1].data.candidates.single().selectionTarget?.context
        )
        assertSame(refreshed, ReflectionHelpers.getField<Snapshot>(backend, "snapshot"))
        assertEquals(listOf(13), native.actions)
    }
}

private class PublicationNative(private val generation: Long) : NativeTestDelegate {
    var nextKey: Snapshot? = null
    var nextAction: Snapshot? = null
    val actions = mutableListOf<Int>()
    var predictionResets = 0

    override fun resetPredictionLearning(generation: Long) {
        check(generation == this.generation)
        predictionResets++
    }

    override fun key(value: Long, sym: Int, mask: Int, release: Boolean): Snapshot {
        check(value == generation)
        return requireNotNull(nextKey).also { nextKey = null }
    }

    override fun action(value: Long, previous: Long, action: Int, index: Int, name: String): Snapshot {
        check(value == generation)
        check(action == 13)
        actions += action
        return requireNotNull(nextAction).also {
            check(previous + 1 == it.revision)
            nextAction = null
        }
    }

    override fun options(): Array<String> = emptyArray()
}
