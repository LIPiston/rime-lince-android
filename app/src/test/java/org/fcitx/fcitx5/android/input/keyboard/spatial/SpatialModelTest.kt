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
    private val c = SpatialKeyId(0, 2)
    private fun sample(x: Float = 0.5f, y: Float = 0f, source: SpatialKeyId = a, target: SpatialKeyId = a,
        strength: SpatialSampleStrength = SpatialSampleStrength.WEAK, neighbors: List<SpatialKeyId> = listOf(b)) =
        SpatialSample(profile, 7, source, target, x, y, neighbors, strength)

    @Test fun defaultStrongOnlyCountsConfusionAndWeakUsesRunningMean() {
        val model = SpatialModel()
        assertEquals(SpatialOffset.ZERO, model.offset(profile, a))
        assertFalse(model.update(sample(strength = SpatialSampleStrength.STRONG), 7))
        assertEquals(0L, model.version)
        assertTrue(model.records().isEmpty())

        assertTrue(model.update(sample(0.5f, 0f, source = a, target = b, strength = SpatialSampleStrength.STRONG), 7))
        assertEquals(0L, model.state(profile, b).count)
        assertEquals(SpatialOffset.ZERO, model.offset(profile, b))
        assertEquals(0L, model.state(profile, a).count)
        assertEquals(1, model.confusionCount(profile, a, b))
        assertEquals(0, model.confusionCount(profile, a, a))
        assertEquals(0, model.confusionCount(profile, b, a))
        assertEquals(mapOf(b to 1), model.state(profile, a).confusionCounts)

        val weak = SpatialModel()
        assertTrue(weak.update(sample(0.15f, 0f), 7))
        assertEquals(0.15f, weak.state(profile, a).dx, 0.000001f)
        assertEquals(1L, weak.state(profile, a).count)
        assertEquals(SpatialOffset.ZERO, weak.offset(profile, a))
        assertFalse(weak.isActive(profile, a))
        repeat(28) { assertTrue(weak.update(sample(0.15f, 0f), 7)) }
        assertEquals(29L, weak.state(profile, a).count)
        assertEquals(SpatialOffset.ZERO, weak.offset(profile, a))
        assertFalse(weak.update(sample(Float.NaN), 7))
        assertFalse(weak.isActive(profile, a))
        assertTrue(weak.update(sample(0.15f, 0f), 7))
        assertTrue(weak.isActive(profile, a))
        assertEquals(0.15f, weak.offset(profile, a).dx, 0.000001f)
    }

    @Test fun weakThirtySamplesConvergeToExactSampleMean() {
        val model = SpatialModel()
        var sumX = 0f
        var sumY = 0f
        for (index in 0 until 30) {
            val x = if (index % 2 == 0) 0.12f else -0.04f
            val y = if (index % 2 == 0) 0.05f else -0.02f
            sumX += x
            sumY += y
            assertTrue(model.update(sample(x, y), 7))
        }
        assertEquals(30L, model.state(profile, a).count)
        assertTrue(model.isActive(profile, a))
        assertEquals(sumX / 30f, model.state(profile, a).dx, 0.00001f)
        assertEquals(sumY / 30f, model.state(profile, a).dy, 0.00001f)
        assertEquals(sumX / 30f, model.offset(profile, a).dx, 0.00001f)
        assertEquals(sumY / 30f, model.offset(profile, a).dy, 0.00001f)
        assertTrue(abs(model.state(profile, a).dx - 0.04f) < 0.00001f)
        assertTrue(abs(model.state(profile, a).dy - 0.015f) < 0.00001f)
    }

    @Test fun weakEffectiveWindowSmoothsUniformlyThenExponentially() {
        val model = SpatialModel()
        repeat(800) { assertTrue(model.update(sample(0.1f, 0f), 7)) }
        assertEquals(800L, model.state(profile, a).count)
        assertEquals(0.1f, model.state(profile, a).dx, 0.0001f)
        assertTrue(model.update(sample(0.5f, 0f), 7))
        assertEquals(801L, model.state(profile, a).count)
        assertEquals(0.1f + (0.5f - 0.1f) / 800f, model.state(profile, a).dx, 0.0001f)
        assertTrue(model.update(sample(0.1f, 0f), 7))
        val expected = (0.1f + (0.5f - 0.1f) / 800f) + (0.1f - (0.1f + (0.5f - 0.1f) / 800f)) / 800f
        assertEquals(expected, model.state(profile, a).dx, 0.0001f)
    }

    @Test fun explicitStrongUpdatesOffsetRetainsLegacyExponentialRates() {
        val model = SpatialModel(SpatialModel.Config(strongAlpha = 0.1f, strongUpdatesOffset = true))
        assertTrue(model.update(sample(0.1f, 0f, strength = SpatialSampleStrength.STRONG), 7))
        assertEquals(0.01f, model.state(profile, a).dx, 0.000001f)
        assertTrue(model.update(sample(0.1f, 0f, source = a, target = b, strength = SpatialSampleStrength.STRONG), 7))
        assertEquals(1L, model.state(profile, b).count)
        assertEquals(0.01f, model.state(profile, b).dx, 0.000001f)
        assertEquals(1, model.confusionCount(profile, a, b))
    }

    @Test fun customRatesAndThresholdAreApplied() {
        val model = SpatialModel(SpatialModel.Config(
            strongAlpha = 0.1f, weakAlpha = 0.05f, minimumSamples = 2, strongUpdatesOffset = true))
        model.update(sample(0.1f, 0f, strength = SpatialSampleStrength.STRONG), 7)
        assertEquals(SpatialOffset.ZERO, model.offset(profile, a))
        model.update(sample(0.1f, 0f), 7)
        assertEquals(0.055f, model.offset(profile, a).dx, 0.000001f)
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
        assertFalse(model.update(sample(strength = SpatialSampleStrength.STRONG), 7))
        assertEquals(0L, model.version)
        assertTrue(model.records().isEmpty())
        assertTrue(model.update(sample(0.75f, -0.75f), 7))
    }

    @Test fun repeatedExtremeAndAlternatingUpdatesAlwaysRespectBothClamps() {
        val model = SpatialModel(SpatialModel.Config(minimumSamples = 1, strongAlpha = 1f, strongUpdatesOffset = true))
        for (x in listOf(-0.75f, 0f, 0.75f)) for (y in listOf(-0.75f, 0f, 0.75f)) {
            repeat(100) {
                assertTrue(model.update(sample(x, y, strength = SpatialSampleStrength.STRONG), 7))
                val offset = model.offset(profile, a)
                assertTrue(abs(offset.dx) <= 0.20f)
                assertTrue(abs(offset.dy) <= 0.20f)
                assertTrue(sqrt(offset.dx * offset.dx + offset.dy * offset.dy) <= 0.250001f)
            }
        }
        model.update(sample(0.75f, 0f, strength = SpatialSampleStrength.STRONG), 7)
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
        repeat(4) { assertTrue(model.update(sample(source = a, target = b, strength = SpatialSampleStrength.STRONG), 7)) }
        assertEquals(0L, model.state(profile, b).count)
        assertEquals(0L, model.state(profile, a).count)
        assertEquals(mapOf(b to 2), model.state(profile, a).confusionCounts)
        assertEquals(2, model.confusionCount(profile, a, b))
        assertEquals(0, model.confusionCount(profile, a, c))
        assertEquals(0, model.confusionCount(profile, b, a))
        val version = model.version
        assertFalse(model.update(sample(source = a, target = c, strength = SpatialSampleStrength.STRONG, neighbors = listOf(c)), 7))
        assertEquals(version, model.version)
        assertEquals(mapOf(b to 2), model.state(profile, a).confusionCounts)
        val detached = model.records()
        assertThrows(UnsupportedOperationException::class.java) {
            (detached.first { it.keyId == a }.state.confusionCounts as MutableMap)[c] = 100
        }
        model.clear()
        assertEquals(0, model.confusionCount(profile, a, b))
        assertEquals(2, detached.first { it.keyId == a }.state.confusionCounts[b])
    }

    @Test fun capacityFailureDoesNotPartiallyTrainOrDropExistingProfiles() {
        val model = SpatialModel(SpatialModel.Config(maxProfiles = 1, maxKeysPerProfile = 1))
        assertFalse(model.update(sample(source = a, target = b), 7))
        assertTrue(model.records().isEmpty())
        assertTrue(model.update(sample(source = a, target = b, strength = SpatialSampleStrength.STRONG), 7))
        val before = model.records()
        assertFalse(model.update(sample(source = b, target = a, strength = SpatialSampleStrength.STRONG), 7))
        assertFalse(model.update(sample().copy(profile = profile.copy(floating = true)), 7))
        assertEquals(before, model.records())
    }

    @Test fun offsetWithShrinkageShrinksToWeightedClusterMeanAndRejectsInvalidInputs() {
        val model = SpatialModel()
        repeat(10) { assertTrue(model.update(sample(0.2f, 0f), 7)) }
        repeat(30) { assertTrue(model.update(sample(-0.1f, 0f, source = b, target = b), 7)) }
        assertEquals(10L, model.state(profile, a).count)
        assertEquals(30L, model.state(profile, b).count)
        // Cluster mean = (10 * 0.2 + 30 * -0.1) / 40 = -0.025.
        val shrunkA = model.offsetWithShrinkage(profile, a, listOf(a, b), 15f)
        assertEquals((10 * 0.2f + 15 * -0.025f) / 25f, shrunkA.dx, 0.00001f)
        assertEquals(0f, shrunkA.dy, 0.00001f)
        val shrunkB = model.offsetWithShrinkage(profile, b, listOf(a, b), 15f)
        assertEquals((30 * -0.1f + 15 * -0.025f) / 45f, shrunkB.dx, 0.00001f)
        assertEquals(shrunkA, model.offsetWithShrinkage(profile, a, listOf(a, b, a, b), 15f))
        assertEquals(-0.025f, model.offsetWithShrinkage(profile, c, listOf(a, b), 15f).dx, 0.00001f)
        assertEquals(SpatialOffset.ZERO, model.offsetWithShrinkage(profile, a, listOf(c), 15f))
        assertEquals(SpatialOffset.ZERO, model.offsetWithShrinkage(profile, a, emptyList(), 15f))
        for (weight in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals(SpatialOffset.ZERO, model.offsetWithShrinkage(profile, a, listOf(a, b), weight))
        }
        val cold = SpatialModel()
        assertTrue(cold.update(sample(source = a, target = b, strength = SpatialSampleStrength.STRONG), 7))
        assertEquals(SpatialOffset.ZERO, cold.offsetWithShrinkage(profile, a, listOf(a, b)))
        val extreme = SpatialModel(SpatialModel.Config(minimumSamples = 1))
        assertTrue(extreme.replaceRecords(listOf(
            SpatialModel.Record(profile, a, SpatialModel.KeyState(0.20f, 0f, 100)),
            SpatialModel.Record(profile, b, SpatialModel.KeyState(0f, 0.20f, 100)))))
        val bounded = extreme.offsetWithShrinkage(profile, a, listOf(a, b), 1f)
        assertTrue(abs(bounded.dx) <= SpatialModel.MAX_AXIS_OFFSET)
        assertTrue(abs(bounded.dy) <= SpatialModel.MAX_AXIS_OFFSET)
        assertTrue(sqrt(bounded.dx * bounded.dx + bounded.dy * bounded.dy) <= SpatialModel.MAX_VECTOR_OFFSET + 0.000001f)
    }

    @Test fun countSaturatesButAcceptedOffsetsKeepUpdating() {
        val model = SpatialModel(SpatialModel.Config(minimumSamples = 1, maxSampleCount = 2, effectiveWindow = 2))
        repeat(8) { assertTrue(model.update(sample(if (it % 2 == 0) 0.15f else 0.05f), 7)) }
        assertEquals(2L, model.state(profile, a).count)
        assertEquals(8L, model.version)
        assertEquals(0.08359375f, model.state(profile, a).dx, 0.00001f)
    }

    @Test fun detachedCopyPreservesVersionAndCannotMutateOwner() {
        val model = SpatialModel(SpatialModel.Config(effectiveWindow = 100))
        repeat(3) { assertTrue(model.update(sample(), 7)) }
        val copy = model.detachedCopy()
        assertEquals(model.version, copy.version)
        assertEquals(model.config, copy.config)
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
        assertThrows(IllegalArgumentException::class.java) { SpatialModel.Config(effectiveWindow = 0) }
        assertThrows(IllegalArgumentException::class.java) { SpatialModel.Config(maxSampleCount = 100, effectiveWindow = 101) }
        SpatialModel.Config(maxSampleCount = 100, effectiveWindow = 100)
        assertThrows(IllegalArgumentException::class.java) { SpatialKeyId(-1, 0) }
        assertThrows(IllegalArgumentException::class.java) { profile.copy(layoutFingerprint = "editor text") }
    }
}
