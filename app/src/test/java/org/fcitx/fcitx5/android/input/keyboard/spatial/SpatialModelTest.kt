/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard.spatial

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class SpatialModelTest {
    private val profile = SpatialProfileKey(SpatialOrientation.PORTRAIT, SpatialLayoutVariant.DOCKED,
        SpatialOneHandMode.OFF, false, "0123456789abcdef")
    private val a = SpatialKeyId(0, 0)
    private val b = SpatialKeyId(0, 1)
    private fun sample(x: Float = 0.5f, y: Float = 0f, source: SpatialKeyId = a, target: SpatialKeyId = a,
        strength: SpatialSampleStrength = SpatialSampleStrength.STRONG) =
        SpatialSample(profile, 7, source, target, x, y, listOf(b), strength)

    @Test fun defaultRatesAndColdStartUseOnlyAcceptedSamples() {
        val model = SpatialModel()
        assertEquals(SpatialOffset.ZERO, model.offset(profile, a))
        assertTrue(model.update(sample(), 7))
        assertEquals(0.005f, model.state(profile, a).dx, 0.000001f)
        assertTrue(model.update(sample(), 7))
        assertEquals(0.00995f, model.state(profile, a).dx, 0.000001f)
        repeat(27) { assertTrue(model.update(sample(), 7)) }
        assertEquals(29L, model.state(profile, a).count)
        assertEquals(SpatialOffset.ZERO, model.offset(profile, a))
        assertFalse(model.update(sample(Float.NaN), 7))
        assertFalse(model.isActive(profile, a))
        assertTrue(model.update(sample(), 7))
        assertTrue(model.isActive(profile, a))
        assertTrue(model.offset(profile, a).dx > 0f)
        val weak = SpatialModel()
        assertTrue(weak.update(sample(strength = SpatialSampleStrength.WEAK), 7))
        assertEquals(0.001f, weak.state(profile, a).dx, 0.000001f)
    }

    @Test fun customRatesAndThresholdAreApplied() {
        val model = SpatialModel(SpatialModel.Config(strongAlpha = 0.1f, weakAlpha = 0.05f, minimumSamples = 2))
        model.update(sample(0.1f), 7)
        assertEquals(SpatialOffset.ZERO, model.offset(profile, a))
        model.update(sample(0.1f, strength = SpatialSampleStrength.WEAK), 7)
        assertEquals(0.0145f, model.offset(profile, a).dx, 0.000001f)
    }

    @Test fun invalidEvidenceDoesNotAllocateOrAdvanceVersion() {
        val model = SpatialModel()
        for (value in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.75001f, -0.75001f)) {
            assertFalse(model.update(sample(x = value), 7))
            assertFalse(model.update(sample(y = value), 7))
        }
        assertFalse(model.update(sample(), 6))
        assertFalse(model.update(sample().copy(geometryEpoch = -1), -1))
        assertFalse(model.update(sample(target = SpatialKeyId(2, 9)), 7))
        assertEquals(0L, model.version)
        assertTrue(model.records().isEmpty())
        assertTrue(model.update(sample(0.75f, -0.75f), 7))
    }

    @Test fun repeatedExtremeAndAlternatingUpdatesAlwaysRespectBothClamps() {
        val model = SpatialModel(SpatialModel.Config(minimumSamples = 1, strongAlpha = 1f))
        for (x in listOf(-0.75f, 0f, 0.75f)) for (y in listOf(-0.75f, 0f, 0.75f)) {
            repeat(100) {
                assertTrue(model.update(sample(x, y), 7))
                val offset = model.offset(profile, a)
                assertTrue(abs(offset.dx) <= 0.20f)
                assertTrue(abs(offset.dy) <= 0.20f)
                assertTrue(sqrt(offset.dx * offset.dx + offset.dy * offset.dy) <= 0.250001f)
            }
        }
        model.update(sample(0.75f, 0f), 7)
        assertEquals(0.20f, model.offset(profile, a).dx, 0f)
    }

    @Test fun profileDimensionsAndPhysicalOccurrencesRemainIsolated() {
        val profiles = listOf(profile, profile.copy(orientation = SpatialOrientation.LANDSCAPE),
            profile.copy(layoutVariant = SpatialLayoutVariant.SPLIT), profile.copy(oneHandMode = SpatialOneHandMode.LEFT),
            profile.copy(oneHandMode = SpatialOneHandMode.RIGHT), profile.copy(floating = true),
            profile.copy(layoutFingerprint = "fedcba9876543210"))
        val ids = listOf(a, a.copy(side = SpatialSide.LEFT), a.copy(side = SpatialSide.RIGHT), a.copy(occurrence = 1))
        val model = SpatialModel(SpatialModel.Config(minimumSamples = 1))
        for (p in profiles) for (id in ids) assertTrue(model.update(sample().copy(profile = p, sourceKeyId = id, targetKeyId = id), 7))
        assertEquals(profiles.size * ids.size, model.records().size)
        model.clear(profile)
        assertTrue(model.records().none { it.profile == profile })
        assertEquals((profiles.size - 1) * ids.size, model.records().size)
        model.clear()
        assertTrue(model.records().isEmpty())
    }

    @Test fun confusionCountsAreBoundedDetachedAndNeverTrainTheWrongKey() {
        val model = SpatialModel(SpatialModel.Config(maxConfusionsPerKey = 1, maxConfusionCount = 2))
        repeat(4) { model.update(sample(source = a, target = b), 7) }
        assertEquals(4L, model.state(profile, b).count)
        assertEquals(0L, model.state(profile, a).count)
        assertEquals(mapOf(b to 2), model.state(profile, a).confusionCounts)
        val c = SpatialKeyId(0, 2)
        model.update(sample(source = a, target = c).copy(neighborIds = listOf(c)), 7)
        assertEquals(mapOf(b to 2), model.state(profile, a).confusionCounts)
        val detached = model.records()
        assertThrows(UnsupportedOperationException::class.java) {
            (detached.first { it.keyId == a }.state.confusionCounts as MutableMap)[c] = 100
        }
        model.clear()
        assertEquals(2, detached.first { it.keyId == a }.state.confusionCounts[b])
    }

    @Test fun capacityFailureDoesNotPartiallyTrainOrDropExistingProfiles() {
        val model = SpatialModel(SpatialModel.Config(maxProfiles = 1, maxKeysPerProfile = 1))
        assertFalse(model.update(sample(source = a, target = b), 7))
        assertTrue(model.records().isEmpty())
        assertTrue(model.update(sample(), 7))
        val before = model.records()
        assertFalse(model.update(sample().copy(profile = profile.copy(floating = true)), 7))
        assertFalse(model.update(sample(source = b, target = b), 7))
        assertEquals(before, model.records())
    }

    @Test fun countSaturatesButAcceptedOffsetsKeepUpdating() {
        val model = SpatialModel(SpatialModel.Config(minimumSamples = 1, maxSampleCount = 2))
        repeat(8) { model.update(sample(), 7) }
        assertEquals(2L, model.state(profile, a).count)
        assertEquals(8L, model.version)
    }

    @Test fun detachedCopyPreservesVersionAndCannotMutateOwner() {
        val model = SpatialModel()
        repeat(3) { assertTrue(model.update(sample(), 7)) }
        val copy = model.detachedCopy()
        assertEquals(model.version, copy.version)
        assertEquals(model.records(), copy.records())
        copy.clear()
        assertEquals(3L, model.state(profile, a).count)
        assertEquals(0, copy.records().size)
    }

    @Test fun restoreValidatesEntireAggregateBeforeReplacingLiveData() {
        val model = SpatialModel()
        model.update(sample(), 7)
        val before = model.records()
        val valid = SpatialModel.Record(profile, b, SpatialModel.KeyState(0.1f, -0.1f, 30, mapOf(a to 2)))
        for (bad in listOf(valid.copy(state = valid.state.copy(dx = Float.NaN)),
            valid.copy(state = valid.state.copy(dy = 0.21f)), valid.copy(state = valid.state.copy(dx = 0.2f, dy = 0.2f)),
            valid.copy(state = valid.state.copy(count = -1)), valid.copy(state = valid.state.copy(count = 0)),
            valid.copy(state = valid.state.copy(confusionCounts = mapOf(b to 1))),
            valid.copy(state = valid.state.copy(confusionCounts = mapOf(a to 0))))) {
            assertFalse(model.replaceRecords(listOf(valid, bad)))
            assertEquals(before, model.records())
        }
        assertFalse(model.replaceRecords(listOf(valid, valid)))
        assertTrue(model.replaceRecords(listOf(valid)))
        assertEquals(valid.state, model.state(profile, b))
        assertEquals(SpatialOffset.ZERO, model.offset(profile, a))
    }

    @Test fun malformedConfigurationAndIdentityAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { SpatialModel.Config(strongAlpha = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { SpatialModel.Config(weakAlpha = 0f) }
        assertThrows(IllegalArgumentException::class.java) { SpatialModel.Config(minimumSamples = 0) }
        assertThrows(IllegalArgumentException::class.java) { SpatialModel.Config(maxProfiles = 17) }
        assertThrows(IllegalArgumentException::class.java) { SpatialKeyId(-1, 0) }
        assertThrows(IllegalArgumentException::class.java) { profile.copy(layoutFingerprint = "editor text") }
    }
}
