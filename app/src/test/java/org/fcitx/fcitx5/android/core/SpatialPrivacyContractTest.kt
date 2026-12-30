/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import kotlinx.coroutines.*
import org.fcitx.fcitx5.android.input.keyboard.spatial.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class SpatialPrivacyContractTest {
    private val profile = SpatialProfileKey(SpatialOrientation.PORTRAIT, SpatialLayoutVariant.DOCKED,
        SpatialOneHandMode.OFF, false, "0123456789abcdef")
    private val a = SpatialKeyId(0, 0)
    private val b = SpatialKeyId(0, 1)
    private val ga = KeyHitGeometry(a, 'a', 50f, 50f, 100f, 100f, true, listOf(b))
    private val gb = KeyHitGeometry(b, 'b', 150f, 50f, 100f, 100f, true, listOf(a))
    private fun origin(key: KeyHitGeometry, time: Long, x: Float) = TouchOrigin(
        time, 0, time, x, 50f, 7, key.keyId, key.character!!, key.character, 0,
        SpatialDecisionSource.BASELINE,
    )

    private class FakeStorage : DirectRimeSpatialLearning.Storage {
        var loads = 0
        var saves = 0
        var clears = 0
        override fun load(): Boolean { loads++; return false }
        override fun save(permit: SpatialLearningPermit, identity: SpatialSessionIdentity): Boolean { saves++; return true }
        override fun clear() { clears++ }
    }

    @Test fun deniedPermitNeverOpensStoreOrAcceptsTouchEvidence() = runBlocking {
        val live = AtomicReference(SpatialLearningPermit.DENIED)
        var opens = 0
        val storage = FakeStorage()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learning = DirectRimeSpatialLearning(scope, live::get, { false }, { opens++; storage })
        try {
            learning.synchronizePermission(SpatialLearningPermit.DENIED)
            learning.record(origin(ga, 100, 49f), profile, ga, SpatialLearningPermit.DENIED)
            learning.observeKey('a'.code, false, true, true, "", "a", 0, 1, 101,
                SpatialLearningPermit.DENIED)
            delay(50)
            assertEquals(0, opens)
            assertEquals(0, storage.loads)
            assertEquals(0, storage.saves)
            assertEquals(0, learning.model.value.records().size)
        } finally { scope.cancel() }
    }

    @Test fun cleanBaselineCompositionExposesMatchingResidualsAndFailsClosed() = runBlocking {
        val permit = SpatialLearningPermit(true, 1, 2, 3, 4)
        val live = AtomicReference(permit)
        val storage = FakeStorage()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learning = DirectRimeSpatialLearning(scope, live::get, { true }, { storage })
        try {
            learning.synchronizePermission(permit)
            withTimeout(2_000) { while (storage.loads == 0) delay(5) }
            delay(30)
            learning.record(origin(ga, 100, 55f), profile, ga, permit)
            learning.observeKey('a'.code, false, true, true, "", "a", 0, 1, 101, permit)
            learning.record(origin(gb, 200, 155f), profile, gb, permit)
            learning.observeKey('b'.code, false, true, true, "a", "ab", 1, 2, 201, permit)
            val residuals = learning.currentBaselineResiduals("ab", permit)
            assertNotNull(residuals)
            assertEquals(2, residuals!!.size)
            assertEquals('a', residuals[0].letter)
            assertEquals('b', residuals[1].letter)
            assertEquals(0.05f, residuals[0].dx, 1e-4f)
            assertEquals(0.05f, residuals[1].dx, 1e-4f)
            assertEquals(0f, residuals[0].dy, 1e-4f)
            assertEquals("TapResidual(redacted)", residuals[0].toString())
            // Read-only: the ledger stays available for repeated reads and later learning.
            assertEquals(residuals, learning.currentBaselineResiduals("ab", permit))
            assertEquals(2, learning.pendingTouchCount)
            assertNull(learning.currentBaselineResiduals("a", permit))
            assertNull(learning.currentBaselineResiduals("ba", permit))
            assertNull(learning.currentBaselineResiduals("ab'", permit))
            assertNull(learning.currentBaselineResiduals("ab", SpatialLearningPermit.DENIED))
            live.set(SpatialLearningPermit.DENIED)
            assertNull(learning.currentBaselineResiduals("ab", permit))
            live.set(permit)

            // Any backspace history poisons residuals even after retyping the same raw.
            learning.observeKey(0xff08, false, true, true, "ab", "a", 2, 1, 300, permit)
            assertNull(learning.currentBaselineResiduals("ab", permit))
            assertNull(learning.currentBaselineResiduals("a", permit))
            learning.record(origin(gb, 400, 155f), profile, gb, permit)
            learning.observeKey('b'.code, false, true, true, "a", "ab", 1, 2, 401, permit)
            assertNull(learning.currentBaselineResiduals("ab", permit))
        } finally { scope.cancel() }
    }

    @Test fun redirectedTapAndRevocationEraseBaselineResiduals() = runBlocking {
        val permit = SpatialLearningPermit(true, 1, 2, 3, 4)
        val live = AtomicReference(permit)
        val storage = FakeStorage()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learning = DirectRimeSpatialLearning(scope, live::get, { true }, { storage })
        try {
            learning.synchronizePermission(permit)
            withTimeout(2_000) { while (storage.loads == 0) delay(5) }
            delay(30)
            val redirected = TouchOrigin(
                100, 0, 100, 155f, 50f, 7, gb.keyId, 'a', 'b', 0,
                SpatialDecisionSource.SPATIAL,
            )
            learning.record(redirected, profile, gb, permit)
            learning.observeKey('b'.code, false, true, true, "", "b", 0, 1, 101, permit)
            assertNull(learning.currentBaselineResiduals("b", permit))
            assertEquals(0, learning.pendingTouchCount)

            learning.record(origin(ga, 200, 55f), profile, ga, permit)
            learning.observeKey('a'.code, false, true, true, "", "a", 0, 1, 201, permit)
            assertNotNull(learning.currentBaselineResiduals("a", permit))

            // Disabling spatial touch / revoking permission invalidates the live permit and ledger.
            live.set(SpatialLearningPermit.DENIED)
            assertNull(learning.currentBaselineResiduals("a", permit))
            live.set(permit)
            learning.invalidate()
            assertNull(learning.currentBaselineResiduals("a", permit))
        } finally { scope.cancel() }
    }

    @Test fun cleanCommitProducesWeakSamplesAndConvergesOffsetToMean() = runBlocking {
        val permit = SpatialLearningPermit(true, 1, 2, 3, 4)
        val live = AtomicReference(permit)
        val storage = FakeStorage()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learning = DirectRimeSpatialLearning(scope, live::get, { true }, { storage })
        try {
            learning.synchronizePermission(permit)
            withTimeout(2_000) { while (storage.loads == 0) delay(5) }
            delay(30)
            for (i in 0 until 30) {
                val time = 1_000L + i * 20
                val x = if (i % 2 == 0) 60f else 48f // residuals +0.10 / -0.02, mean +0.04
                learning.record(origin(ga, time, x), profile, ga, permit)
                learning.observeKey('a'.code, false, true, true, "", "a", 0, 1, time + 1, permit)
                learning.observeCleanCommit("a", permit)
                assertEquals(0, learning.pendingTouchCount)
            }
            val state = learning.model.value.state(profile, a)
            assertEquals(30L, state.count)
            assertEquals(0, state.confusionCounts.size)
            val offset = learning.model.value.offset(profile, a)
            assertEquals(0.04f, offset.dx, 1e-4f)
            assertEquals(0f, offset.dy, 1e-4f)
        } finally { scope.cancel() }
    }

    @Test fun cleanCommitRejectsDeletionHistoryNonLetterAndRedirection() = runBlocking {
        val permit = SpatialLearningPermit(true, 1, 2, 3, 4)
        val live = AtomicReference(permit)
        val storage = FakeStorage()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learning = DirectRimeSpatialLearning(scope, live::get, { true }, { storage })
        try {
            learning.synchronizePermission(permit)
            withTimeout(2_000) { while (storage.loads == 0) delay(5) }
            delay(30)

            // Tap, delete, retype the same letter: no STRONG sample, and the deletion poisons the commit.
            learning.record(origin(ga, 100, 50f), profile, ga, permit)
            learning.observeKey('a'.code, false, true, true, "", "a", 0, 1, 101, permit)
            learning.observeKey(0xff08, false, true, true, "a", "", 1, 0, 200, permit)
            learning.record(origin(ga, 300, 50f), profile, ga, permit)
            learning.observeKey('a'.code, false, true, true, "", "a", 0, 1, 301, permit)
            learning.observeCleanCommit("a", permit)
            assertEquals(0, learning.pendingTouchCount)
            assertEquals(0, learning.model.value.records().size)

            // A non-letter/cursor key clears the composition before the commit.
            learning.record(origin(ga, 400, 50f), profile, ga, permit)
            learning.observeKey('a'.code, false, true, true, "", "a", 0, 1, 401, permit)
            learning.observeKey(0xff52, false, true, true, "a", "a", 1, 1, 402, permit)
            learning.observeCleanCommit("a", permit)
            assertEquals(0, learning.pendingTouchCount)
            assertEquals(0, learning.model.value.records().size)

            // A redirected (non-BASELINE) touch never enters the ledger or a clean commit.
            val redirected = TouchOrigin(
                500, 0, 500, 150f, 50f, 7, gb.keyId, 'a', 'b', 0,
                SpatialDecisionSource.SPATIAL,
            )
            learning.record(redirected, profile, gb, permit)
            learning.observeKey('b'.code, false, true, true, "", "b", 0, 1, 501, permit)
            learning.observeCleanCommit("b", permit)
            assertEquals(0, learning.pendingTouchCount)
            assertEquals(0, learning.model.value.records().size)
        } finally { scope.cancel() }
    }

    @Test fun revocationBeforeCleanCommitLearnsNothingAndClearsLedger() = runBlocking {
        val permit = SpatialLearningPermit(true, 1, 2, 3, 4)
        val live = AtomicReference(permit)
        val storage = FakeStorage()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learning = DirectRimeSpatialLearning(scope, live::get, { true }, { storage })
        try {
            learning.synchronizePermission(permit)
            withTimeout(2_000) { while (storage.loads == 0) delay(5) }
            delay(30)
            learning.record(origin(ga, 100, 60f), profile, ga, permit)
            learning.observeKey('a'.code, false, true, true, "", "a", 0, 1, 101, permit)
            live.set(SpatialLearningPermit.DENIED)
            learning.observeCleanCommit("a", permit)
            assertEquals(0, learning.pendingTouchCount)
            assertEquals(0, learning.model.value.records().size)
            live.set(permit)
            learning.observeCleanCommit("a", permit)
            assertEquals(0, learning.pendingTouchCount)
            assertEquals(0, learning.model.value.records().size)
        } finally { scope.cancel() }
    }

    @Test fun revokedSessionRejectsQueuedLoadAndCorrectionAndClearRemovesAggregate() = runBlocking {
        val permit = SpatialLearningPermit(true, 1, 2, 3, 4)
        val live = AtomicReference(permit)
        val storage = FakeStorage()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val learning = DirectRimeSpatialLearning(scope, live::get, { true }, { storage })
        try {
            learning.synchronizePermission(permit)
            withTimeout(2_000) { while (storage.loads == 0) delay(5) }
            delay(30) // The IO completion is revalidated and installed back on the owner scope.
            learning.record(origin(ga, 100, 99f), profile, ga, permit)
            learning.observeKey('a'.code, false, true, true, "", "a", 0, 1, 101, permit)
            learning.observeKey(0xff08, false, true, true, "a", "", 1, 0, 200, permit)
            learning.record(origin(gb, 300, 150f), profile, gb, permit)
            learning.observeKey('b'.code, false, true, true, "", "b", 0, 1, 301, permit)
            assertEquals(1, learning.model.value.confusionCount(profile, a, b))
            assertEquals(0L, learning.model.value.state(profile, b).count)
            live.set(SpatialLearningPermit.DENIED)
            learning.invalidate()
            delay(650)
            assertEquals(0, learning.model.value.confusionCount(profile, a, b))
            assertEquals(0L, learning.model.value.state(profile, b).count)
            assertEquals(0, storage.saves)
            live.set(permit)
            learning.synchronizePermission(permit)
            withTimeout(2_000) { while (learning.clearing) delay(5) }
            assertTrue(learning.clear().await())
            assertEquals(1, storage.clears)
            assertEquals(0, learning.model.value.records().size)
        } finally { scope.cancel() }
    }
}
