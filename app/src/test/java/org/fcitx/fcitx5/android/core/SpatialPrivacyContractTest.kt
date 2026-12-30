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
