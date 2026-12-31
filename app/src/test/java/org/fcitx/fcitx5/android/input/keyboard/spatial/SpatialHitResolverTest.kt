/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard.spatial

import org.junit.Assert.*
import org.junit.Test

class SpatialHitResolverTest {
    private val profile = SpatialProfileKey(SpatialOrientation.PORTRAIT, SpatialLayoutVariant.DOCKED,
        SpatialOneHandMode.OFF, false, "0123456789abcdef")
    private val a = SpatialKeyId(0, 0)
    private val b = SpatialKeyId(0, 1)
    private val c = SpatialKeyId(0, 2)
    private fun geometry(id: SpatialKeyId, char: Char? = 'a', x: Float = 50f,
        letters: Boolean = true, neighbors: List<SpatialKeyId> = listOf(b)) =
        KeyHitGeometry(id, char, x, 50f, 100f, 100f, letters, neighbors)
    private fun resolver(config: SpatialHitResolver.Config = SpatialHitResolver.Config()) =
        SpatialHitResolver(listOf(geometry(a), geometry(b, 'b', 150f, neighbors = listOf(a))), config)
    private fun trained(dxA: Float = 0.2f, dxB: Float = -0.2f): SpatialModel = SpatialModel().also {
        assertTrue(it.replaceRecords(listOf(SpatialModel.Record(profile, a, SpatialModel.KeyState(dxA, 0f, 30)),
            SpatialModel.Record(profile, b, SpatialModel.KeyState(dxB, 0f, 30)))))
    }
    private fun unshifted(confusions: Map<SpatialKeyId, Int> = emptyMap(),
        targets: List<SpatialKeyId> = listOf(b)): SpatialModel = SpatialModel().also { model ->
        assertTrue(model.replaceRecords(listOf(SpatialModel.Record(profile, a,
            SpatialModel.KeyState(0f, 0f, 30, confusions))) +
            targets.map { SpatialModel.Record(profile, it, SpatialModel.KeyState(0f, 0f, 30)) }))
    }

    @Test fun noModelColdStartAndZeroOffsetsExactlyPreserveProvidedBaseline() {
        val resolver = resolver()
        val cold = trained().also { model -> model.replaceRecords(model.records().map { it.copy(state = it.state.copy(count = 29)) }) }
        for (model in listOf(SpatialModel(), cold, trained(0f, 0f), trained(-0f, -0f))) {
            for (x in listOf(-1f, 0f, 49f, 98f, 100f, 120f, Float.NaN, Float.POSITIVE_INFINITY)) {
                assertEquals(a, resolver.resolve(profile, model, a, x, 50f, 2, 7, 7).keyId)
                assertEquals(SpatialDecisionSource.BASELINE, resolver.resolve(profile, model, a, x, 50f).decisionSource)
            }
        }
    }

    @Test fun learnedOffsetsCanChangeOnlyAnEligibleBoundaryTap() {
        assertEquals(a, resolver().resolve(profile, trained(), a, 99f, 50f).keyId)
        val asymmetric = trained(-0.2f, -0.2f)
        val changed = resolver().resolve(profile, asymmetric, a, 99f, 50f)
        assertEquals(b, changed.keyId)
        assertEquals('b', changed.character)
        assertEquals(SpatialDecisionSource.SPATIAL, changed.decisionSource)
        assertEquals(asymmetric.version, changed.modelVersion)
    }

    @Test fun defaultConfusionPriorRetargetsZeroOffsetBoundaryTapOnlyAtSaturation() {
        val r = resolver()
        assertEquals(a, r.resolve(profile, unshifted(), a, 99.9f, 50f).keyId)
        for (count in 1..7) {
            assertEquals(a, r.resolve(profile, unshifted(mapOf(b to count)), a, 99.9f, 50f).keyId)
        }
        val changed = r.resolve(profile, unshifted(mapOf(b to 8)), a, 99.9f, 50f)
        assertEquals(b, changed.keyId)
        assertEquals('b', changed.character)
        assertEquals(SpatialDecisionSource.SPATIAL, changed.decisionSource)
    }

    @Test fun confusionBonusIsBoundedBySaturation() {
        val saturated = resolver(SpatialHitResolver.Config(confusionBonus = 0.03f, confusionSaturation = 8))
        val atSaturation = saturated.resolve(profile, unshifted(mapOf(b to 8)), a, 99.9f, 50f)
        assertEquals(b, atSaturation.keyId)
        assertEquals(atSaturation, saturated.resolve(profile, unshifted(mapOf(b to 65_535)), a, 99.9f, 50f))
        val wide = resolver(SpatialHitResolver.Config(confusionBonus = 0.03f, confusionSaturation = 64))
        assertEquals(a, wide.resolve(profile, unshifted(mapOf(b to 8)), a, 99.9f, 50f).keyId)
        assertEquals(b, wide.resolve(profile, unshifted(mapOf(b to 64)), a, 99.9f, 50f).keyId)
        assertEquals(b, wide.resolve(profile, unshifted(mapOf(b to 65_535)), a, 99.9f, 50f).keyId)
    }

    @Test fun centeredAndInteriorTapsIgnoreConfusionEvidence() {
        val model = unshifted(mapOf(b to 8))
        for (x in listOf(45f, 50f, 60f, 75f, 84f)) {
            assertEquals(a, resolver(SpatialHitResolver.Config(confusionBonus = 0.03f))
                .resolve(profile, model, a, x, 50f).keyId)
        }
    }

    @Test fun confusionEvidenceRequiresConfiguredNeighborAndPhysicalGeometry() {
        val config = SpatialHitResolver.Config(confusionBonus = 0.03f)
        val confusedB = unshifted(mapOf(b to 8))
        val noNeighbor = SpatialHitResolver(listOf(geometry(a, neighbors = emptyList()),
            geometry(b, 'b', 150f, neighbors = listOf(a))), config)
        assertEquals(a, noNeighbor.resolve(profile, confusedB, a, 99.9f, 50f).keyId)
        val largeGap = SpatialHitResolver(listOf(geometry(a),
            geometry(b, 'b', 170f, neighbors = listOf(a))), config)
        assertEquals(a, largeGap.resolve(profile, confusedB, a, 99.9f, 50f).keyId)
        val functionNeighbor = SpatialHitResolver(listOf(geometry(a),
            geometry(b, null, 150f, letters = false, neighbors = listOf(a))), config)
        assertEquals(a, functionNeighbor.resolve(profile, confusedB, a, 99.9f, 50f).keyId)
        val inactiveNeighbor = SpatialModel().also {
            assertTrue(it.replaceRecords(listOf(
                SpatialModel.Record(profile, a, SpatialModel.KeyState(0f, 0f, 30, mapOf(b to 8))),
                SpatialModel.Record(profile, b, SpatialModel.KeyState(0f, 0f, 29)))))
        }
        assertEquals(a, resolver(config).resolve(profile, inactiveNeighbor, a, 99.9f, 50f).keyId)
        val confusedNonNeighbor = unshifted(mapOf(c to 8), targets = listOf(b, c))
        val nonNeighbor = SpatialHitResolver(listOf(
            geometry(a, neighbors = listOf(b)),
            geometry(c, 'c', 150f, neighbors = listOf(a)),
            geometry(b, 'b', 250f, neighbors = listOf(a)),
        ), config)
        assertEquals(a, nonNeighbor.resolve(profile, confusedNonNeighbor, a, 99.9f, 50f).keyId)
    }

    @Test fun centeredAndInteriorTapsRemainLockedToTheOriginalKey() {
        val model = trained(-0.2f, -0.2f)
        for (x in listOf(45f, 50f, 60f, 75f, 84f)) assertEquals(a, resolver().resolve(profile, model, a, x, 50f).keyId)
    }

    @Test fun nullGapFunctionPlaceholderAndOuterMarginCannotBeClaimed() {
        val model = trained(-0.2f, -0.2f)
        assertNull(resolver().resolve(profile, model, null, 99f, 50f).keyId)
        assertEquals(a, resolver().resolve(profile, model, a, -1f, 50f).keyId)
        assertEquals(a, resolver().resolve(profile, model, a, 100f, 50f).keyId)
        for (key in listOf(geometry(a, char = null), geometry(a, letters = false), geometry(a, char = ' '))) {
            val r = SpatialHitResolver(listOf(key, geometry(b, 'b', 150f, neighbors = listOf(a))))
            assertEquals(a, r.resolve(profile, model, a, 99f, 50f).keyId)
        }
    }

    @Test fun neighborOptInAndExistingPhysicalGeometryAreBothRequired() {
        val model = trained(-0.2f, -0.2f)
        val noNeighbor = SpatialHitResolver(listOf(geometry(a, neighbors = emptyList()), geometry(b, 'b', 150f, neighbors = listOf(a))))
        assertEquals(a, noNeighbor.resolve(profile, model, a, 99f, 50f).keyId)
        val largeGap = SpatialHitResolver(listOf(geometry(a), geometry(b, 'b', 170f, neighbors = listOf(a))))
        assertEquals(a, largeGap.resolve(profile, model, a, 99f, 50f).keyId)
        val functionNeighbor = SpatialHitResolver(listOf(geometry(a), geometry(b, null, 150f, letters = false, neighbors = listOf(a))))
        assertEquals(a, functionNeighbor.resolve(profile, model, a, 99f, 50f).keyId)
        val unknown = SpatialKeyId(31, 511)
        assertEquals(unknown, resolver().resolve(profile, model, unknown, 99f, 50f).keyId)
    }

    @Test fun minimumDifferenceAndTiesKeepTheBaseline() {
        val model = trained(-0.2f, -0.2f)
        assertEquals(a, resolver(SpatialHitResolver.Config(minimumScoreDifference = 10f)).resolve(profile, model, a, 99f, 50f).keyId)
        assertEquals(a, resolver().resolve(profile, trained(), a, 100f, 50f).keyId)
    }

    @Test fun freshMaskIsASoftBonusAndStaleEmptyOrInvalidMasksFallBack() {
        val model = trained(0f, -0.02f)
        val r = resolver()
        val unassisted = r.resolve(profile, model, a, 99.5f, 50f)
        assertEquals(a, unassisted.keyId)
        val bitB = 1 shl ('b' - 'a')
        val changed = r.resolve(profile, model, a, 99.5f, 50f, bitB, 8, 8)
        assertEquals(b, changed.keyId)
        assertEquals(SpatialDecisionSource.SPATIAL_WITH_PRIOR, changed.decisionSource)
        for ((mask, prior, current) in listOf(Triple(bitB, 7L, 8L), Triple(0, 8L, 8L),
            Triple(bitB, -1L, -1L), Triple(1 shl 30, 8L, 8L))) {
            assertEquals(unassisted, r.resolve(profile, model, a, 99.5f, 50f, mask, prior, current))
        }
        assertEquals(b, r.resolve(profile, trained(-0.2f, -0.2f), a, 99f, 50f, 1, 9, 9).keyId)
    }

    @Test fun physicalCopiesAndProfileChangesAreNeverConflated() {
        val copyB = b.copy(side = SpatialSide.RIGHT, occurrence = 1)
        val r = SpatialHitResolver(listOf(geometry(a), geometry(b, 'b', 150f, neighbors = listOf(a)),
            geometry(copyB, 'b', 100f, neighbors = emptyList())))
        assertEquals(b, r.resolve(profile, trained(-0.2f, -0.2f), a, 99f, 50f).keyId)
        assertEquals(a, r.resolve(profile.copy(floating = true), trained(-0.2f, -0.2f), a, 99f, 50f).keyId)
    }

    @Test fun geometryNeighborsAreDefensivelyCopiedAtConstruction() {
        val neighbors = mutableListOf(b)
        val r = SpatialHitResolver(listOf(geometry(a, neighbors = neighbors), geometry(b, 'b', 150f, neighbors = listOf(a))))
        neighbors.clear()
        neighbors.add(c)
        assertEquals(b, r.resolve(profile, trained(-0.2f, -0.2f), a, 99f, 50f).keyId)
        assertThrows(UnsupportedOperationException::class.java) { (r.geometry(a)!!.neighborIds as MutableList).clear() }
    }

    @Test fun invalidGeometryAndUnsafeConfigurationFailEarly() {
        assertThrows(IllegalArgumentException::class.java) { geometry(a, x = Float.NaN) }
        assertThrows(IllegalArgumentException::class.java) { geometry(a).copy(width = 0f) }
        assertThrows(IllegalArgumentException::class.java) { SpatialHitResolver(listOf(geometry(a), geometry(a))) }
        assertThrows(IllegalArgumentException::class.java) { SpatialHitResolver.Config(letterPriorBonus = 1f) }
        assertThrows(IllegalArgumentException::class.java) { SpatialHitResolver.Config(minimumScoreDifference = 0f) }
        for (bonus in listOf(-0.001f, 0.0301f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException::class.java) { SpatialHitResolver.Config(confusionBonus = bonus) }
        }
        for (saturation in listOf(0, 65, -8)) {
            assertThrows(IllegalArgumentException::class.java) { SpatialHitResolver.Config(confusionSaturation = saturation) }
        }
        SpatialHitResolver.Config(confusionBonus = 0f, confusionSaturation = 1)
        SpatialHitResolver.Config(confusionBonus = 0.03f, confusionSaturation = 64)
    }
}
