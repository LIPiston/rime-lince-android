/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.fcitx.fcitx5.android.input.keyboard.spatial.*
import org.junit.Assert.*
import org.junit.Test

class SpatialSampleAlignerTest {
    private val profile = SpatialProfileKey(SpatialOrientation.PORTRAIT, SpatialLayoutVariant.DOCKED,
        SpatialOneHandMode.OFF, false, "0123456789abcdef")
    private val identity = SpatialSessionIdentity(1, 2, 3, 4)
    private val permit = SpatialLearningPermit(true, 1, 2, 3, 4)
    private val context = SpatialCompositionContext(9, profile, 7, identity)
    private val a = SpatialKeyId(0, 0)
    private val b = SpatialKeyId(0, 1)
    private val c = SpatialKeyId(0, 2)
    private val ga = KeyHitGeometry(a, 97.toChar(), 50f, 50f, 100f, 100f, true, listOf(b))
    private val gb = KeyHitGeometry(b, 98.toChar(), 150f, 50f, 100f, 100f, true, listOf(a))
    private val gc = KeyHitGeometry(c, 99.toChar(), 250f, 50f, 100f, 100f, true)
    private fun origin(key: KeyHitGeometry = ga, time: Long = 100, id: Long = time, x: Float = 99f) =
        TouchOrigin(id, 0, time, x, 50f, 7, key.keyId, key.character!!, key.character, 1, SpatialDecisionSource.BASELINE)
    private fun tap(aligner: SpatialSampleAligner, key: KeyHitGeometry = ga, before: String = "", time: Long = 100,
        ctx: SpatialCompositionContext = context, p: SpatialLearningPermit = permit, point: TouchOrigin = origin(key, time)) =
        aligner.observeTap(ctx, point, key, before, before + key.character, before.length, before.length + 1, p)
    private fun delete(aligner: SpatialSampleAligner, time: Long = 200, handled: Boolean = true,
        repeated: Boolean = false, sliding: Boolean = false, ctx: SpatialCompositionContext = context,
        before: String = "a", after: String = "", caret: Int = before.length) =
        aligner.observeBackspace(ctx, before, after, caret, after.length, time, handled, permit, repeated, sliding)
    private fun correct(aligner: SpatialSampleAligner, raw: String = "a", corrected: String = "b",
        ctx: SpatialCompositionContext = context, p: SpatialLearningPermit = permit,
        geometries: List<KeyHitGeometry> = listOf(ga, gb, gc), explicit: Boolean = true,
        whole: Boolean = true, accepted: Boolean = true) =
        aligner.alignCorrection(ctx, raw, corrected, raw.length, geometries, p, explicit, whole, accepted)

    @Test fun trueDeletionAndNeighborReplacementYieldNormalizedStrongEvidence() {
        val aligner = SpatialSampleAligner()
        assertTrue(tap(aligner).isEmpty())
        assertTrue(delete(aligner))
        val sample = tap(aligner, gb, time = 300, point = origin(gb, 300, x = 150f)).single()
        assertEquals(a, sample.sourceKeyId)
        assertEquals(b, sample.targetKeyId)
        assertEquals(-0.51f, sample.residualX, 0.00001f)
        assertEquals(0f, sample.residualY, 0f)
        assertEquals(SpatialSampleStrength.STRONG, sample.strength)
        val model = SpatialModel()
        assertTrue(model.update(sample, 7))
        assertEquals(mapOf(b to 1), model.state(profile, a).confusionCounts)
        assertEquals(0L, model.state(profile, b).count)
        assertEquals(SpatialOffset.ZERO, model.offset(profile, b))
    }

    @Test fun inclusiveTimingLimitsAndConfigurableWindow() {
        val aligner = SpatialSampleAligner(correctionWindowMs = 500)
        tap(aligner)
        assertTrue(delete(aligner, time = 600))
        assertEquals(1, tap(aligner, gb, time = 1100).size)
        val short = SpatialSampleAligner(correctionWindowMs = 10)
        tap(short)
        assertFalse(delete(short, time = 111))
    }

    @Test fun swallowedSlidingRepeatedNonSuffixAndLateDeletionsDiscardLedger() {
        for (kind in 0..5) {
            val aligner = SpatialSampleAligner()
            tap(aligner)
            val result = when (kind) {
                0 -> delete(aligner, handled = false)
                1 -> delete(aligner, repeated = true)
                2 -> delete(aligner, sliding = true)
                3 -> delete(aligner, after = "a")
                4 -> delete(aligner, caret = 0)
                else -> delete(aligner, time = 601)
            }
            assertFalse(result)
            assertEquals(0, aligner.pendingTouchCount)
            assertTrue(tap(aligner, gb, time = 700).isEmpty())
        }
    }

    @Test fun lateNonNeighborAndSameLetterReplacementDoNotTeach() {
        for ((key, time) in listOf(gb to 701L, gc to 300L, ga to 300L)) {
            val aligner = SpatialSampleAligner()
            tap(aligner)
            delete(aligner)
            assertTrue(tap(aligner, key, time = time).isEmpty())
        }
    }

    @Test fun explicitAcceptedUniqueSubstitutionConsumesEvidenceOnce() {
        val aligner = SpatialSampleAligner()
        tap(aligner)
        assertEquals(b, correct(aligner).single().targetKeyId)
        assertEquals(0, aligner.pendingTouchCount)
        assertTrue(correct(aligner).isEmpty())
    }

    @Test fun insertionDeletionTransposeAndMultipleEditsProduceNoPositiveSamples() {
        for ((raw, corrected) in listOf("a" to "ab", "a" to "", "aa" to "a", "ab" to "ba", "ab" to "cc", "a" to "a")) {
            val aligner = SpatialSampleAligner()
            var before = ""
            for ((index, letter) in raw.withIndex()) {
                val geometry = if (letter == 97.toChar()) ga else gb
                tap(aligner, geometry, before, 100L + index)
                before += letter
            }
            assertTrue(correct(aligner, raw, corrected).isEmpty())
            assertEquals(0, aligner.pendingTouchCount)
        }
    }

    @Test fun ambiguousPhysicalReplacementIsRejected() {
        val aligner = SpatialSampleAligner()
        val duplicate = gb.copy(keyId = b.copy(occurrence = 1))
        val source = ga.copy(neighborIds = listOf(b, duplicate.keyId))
        tap(aligner, source)
        assertTrue(correct(aligner, geometries = listOf(source, gb, duplicate)).isEmpty())
    }

    @Test fun correctionRequiresExplicitWholeAcceptedSelection() {
        for (kind in 0..2) {
            val aligner = SpatialSampleAligner()
            tap(aligner)
            assertTrue(correct(aligner, explicit = kind != 0, whole = kind != 1, accepted = kind != 2).isEmpty())
            assertEquals(0, aligner.pendingTouchCount)
        }
    }

    @Test fun sessionCompositionProfileAndGeometryChangesCannotReuseOldEvidence() {
        val contexts = listOf(context.copy(compositionId = 10), context.copy(profile = profile.copy(floating = true)),
            context.copy(geometryEpoch = 8), context.copy(identity = identity.copy(generation = 2)),
            context.copy(identity = identity.copy(inputEpoch = 3)), context.copy(identity = identity.copy(policyRevision = 4)),
            context.copy(identity = identity.copy(consentToken = 5)))
        for (current in contexts) {
            val aligner = SpatialSampleAligner()
            tap(aligner)
            assertTrue(correct(aligner, ctx = current).isEmpty())
            assertEquals(0, aligner.pendingTouchCount)
        }
    }

    @Test fun revokeClearAndInvalidPermissionEraseTemporaryQueue() {
        val aligner = SpatialSampleAligner()
        tap(aligner)
        assertTrue(correct(aligner, p = SpatialLearningPermit.DENIED).isEmpty())
        assertEquals(0, aligner.pendingTouchCount)
        tap(aligner)
        aligner.clear()
        assertEquals(0, aligner.pendingTouchCount)
        assertFalse(delete(aligner))
    }

    @Test fun unsupportedProvenanceOutliersAndUnobservedInputCannotTeach() {
        for (point in listOf(origin().copy(rawX = Float.NaN), origin().copy(geometryEpoch = 8),
            origin().copy(baselineChar = 98.toChar()), origin().copy(decisionSource = SpatialDecisionSource.SPATIAL),
            origin().copy(rawX = -500f))) {
            val aligner = SpatialSampleAligner()
            tap(aligner, point = point)
            assertTrue(correct(aligner).isEmpty())
        }
        val aligner = SpatialSampleAligner()
        tap(aligner, before = "n")
        assertEquals(0, aligner.pendingTouchCount)
        assertTrue(correct(aligner, raw = "na", corrected = "nb").isEmpty())
    }

    @Test fun boundedLedgerRejectsOverflowDuplicateTouchAndBackwardsTime() {
        val aligner = SpatialSampleAligner(maximumPendingTouches = 1)
        tap(aligner)
        tap(aligner, gb, "a", 200)
        assertEquals(0, aligner.pendingTouchCount)
        val duplicate = SpatialSampleAligner()
        tap(duplicate)
        tap(duplicate, gb, "a", 200, point = origin(gb, 200, id = 100))
        assertEquals(0, duplicate.pendingTouchCount)
        val reverse = SpatialSampleAligner()
        tap(reverse)
        tap(reverse, gb, "a", 99)
        assertEquals(0, reverse.pendingTouchCount)
        assertThrows(IllegalArgumentException::class.java) { SpatialSampleAligner(maximumInputLength = 65) }
    }

    @Test fun consecutiveBackspacesAreNotSingleReplacementSignal() {
        val aligner = SpatialSampleAligner()
        tap(aligner)
        tap(aligner, ga, "a", 150)
        assertTrue(delete(aligner, before = "aa", after = "a"))
        assertFalse(delete(aligner, time = 250))
        assertEquals(0, aligner.pendingTouchCount)
    }

    private fun collect(aligner: SpatialSampleAligner, raw: String = "a",
        ctx: SpatialCompositionContext = context, p: SpatialLearningPermit = permit) =
        aligner.collectCleanCommitWeakSamples(ctx, raw, p)

    @Test fun cleanCommitProducesOneWeakSamplePerBaselineTapAndConsumesLedger() {
        val aligner = SpatialSampleAligner()
        tap(aligner, ga, "", 100, point = origin(ga, 100, x = 99f))
        tap(aligner, gb, "a", 200, point = origin(gb, 200, x = 149f))
        val samples = collect(aligner, "ab")
        assertEquals(2, samples.size)
        val first = samples[0]
        assertEquals(profile, first.profile)
        assertEquals(7L, first.geometryEpoch)
        assertEquals(a, first.sourceKeyId)
        assertEquals(a, first.targetKeyId)
        assertEquals(0.49f, first.residualX, 0.00001f)
        assertEquals(0f, first.residualY, 0.00001f)
        assertEquals(listOf(b), first.neighborIds)
        assertEquals(SpatialSampleStrength.WEAK, first.strength)
        val second = samples[1]
        assertEquals(b, second.sourceKeyId)
        assertEquals(b, second.targetKeyId)
        assertEquals(-0.01f, second.residualX, 0.00001f)
        assertEquals(listOf(a), second.neighborIds)
        assertEquals(SpatialSampleStrength.WEAK, second.strength)
        assertEquals(0, aligner.pendingTouchCount)
        assertTrue(collect(aligner, "ab").isEmpty())
        val model = SpatialModel()
        samples.forEach { assertTrue(model.update(it, 7)) }
        assertEquals(1L, model.state(profile, a).count)
        assertEquals(1L, model.state(profile, b).count)
    }

    @Test fun anyBackspaceHistoryRejectsCleanCommitAndClearsLedger() {
        val consumed = SpatialSampleAligner()
        tap(consumed, ga, "", 100)
        tap(consumed, ga, "a", 150)
        assertTrue(delete(consumed, time = 200, before = "aa", after = "a"))
        tap(consumed, gb, "a", 300, point = origin(gb, 300, x = 149f))
        assertEquals(2, consumed.pendingTouchCount)
        assertTrue(collect(consumed, "ab").isEmpty())
        assertEquals(0, consumed.pendingTouchCount)

        val pending = SpatialSampleAligner()
        tap(pending, ga, "", 100)
        tap(pending, gb, "a", 150, point = origin(gb, 150, x = 149f))
        assertTrue(delete(pending, time = 200, before = "ab", after = "a"))
        assertTrue(collect(pending, "a").isEmpty())
        assertEquals(0, pending.pendingTouchCount)
    }

    @Test fun cleanCommitRejectsLengthMismatchInvalidRawAndUnobservedInput() {
        for (raw in listOf("ab", "", "A", "a ")) {
            val aligner = SpatialSampleAligner()
            tap(aligner, ga, "", 100)
            assertTrue(collect(aligner, raw).isEmpty())
            assertEquals(0, aligner.pendingTouchCount)
        }
        val unobserved = SpatialSampleAligner()
        tap(unobserved, ga, before = "n", time = 100)
        assertEquals(0, unobserved.pendingTouchCount)
        assertTrue(collect(unobserved, "na").isEmpty())
        assertEquals(0, unobserved.pendingTouchCount)
    }

    @Test fun cleanCommitRejectsRevokedPermissionAndContextChanges() {
        val aligner = SpatialSampleAligner()
        tap(aligner, ga, "", 100)
        assertTrue(collect(aligner, "a", p = SpatialLearningPermit.DENIED).isEmpty())
        assertEquals(0, aligner.pendingTouchCount)
        tap(aligner, ga, "", 100)
        assertTrue(collect(aligner, "a", ctx = context.copy(geometryEpoch = 8)).isEmpty())
        assertEquals(0, aligner.pendingTouchCount)
        tap(aligner, ga, "", 100)
        assertTrue(collect(aligner, "a", ctx = context.copy(identity = identity.copy(consentToken = 5))).isEmpty())
        assertEquals(0, aligner.pendingTouchCount)
    }

    @Test fun cleanCommitRejectsRedirectedProvenanceAndNonLetterGeometry() {
        for (point in listOf(
            origin().copy(decisionSource = SpatialDecisionSource.SPATIAL),
            origin().copy(decisionSource = SpatialDecisionSource.SPATIAL_WITH_PRIOR),
            origin().copy(baselineChar = 98.toChar()),
            origin().copy(geometryEpoch = 8),
            origin().copy(physicalKeyId = b),
        )) {
            val aligner = SpatialSampleAligner()
            tap(aligner, point = point)
            assertTrue(collect(aligner, "a").isEmpty())
            assertEquals(0, aligner.pendingTouchCount)
        }
        val nonLetter = KeyHitGeometry(c, null, 250f, 50f, 100f, 100f, true)
        val point = TouchOrigin(100, 0, 100, 250f, 50f, 7, c, 'c', 'c', 1, SpatialDecisionSource.BASELINE)
        val aligner = SpatialSampleAligner()
        tap(aligner, nonLetter, "", 100, point = point)
        assertTrue(collect(aligner, "a").isEmpty())
        assertEquals(0, aligner.pendingTouchCount)
    }

    @Test fun cleanCommitRejectsWholeBatchOnAnyOutOfRangeResidual() {
        val aligner = SpatialSampleAligner()
        tap(aligner, ga, "", 100, point = origin(ga, 100, x = 99f))
        tap(aligner, gb, "a", 200, point = origin(gb, 200, x = 500f))
        assertEquals(2, aligner.pendingTouchCount)
        assertTrue(collect(aligner, "ab").isEmpty())
        assertEquals(0, aligner.pendingTouchCount)
    }
}
