/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard.spatial

import org.fcitx.fcitx5.android.core.SpatialLearningPermit
import org.fcitx.fcitx5.android.core.SpatialSessionIdentity
import org.junit.Assert.*
import org.junit.Test

class SpatialTouchControllerTest {
    private val profile = SpatialProfileKey(SpatialOrientation.PORTRAIT, SpatialLayoutVariant.DOCKED,
        SpatialOneHandMode.OFF, false, "0123456789abcdef")
    private val identity = SpatialSessionIdentity(1, 2, 3, 4)
    private val permit = SpatialLearningPermit(true, 1, 2, 3, 4)
    private val a = SpatialKeyId(0, 0)
    private val b = SpatialKeyId(0, 1)
    private fun controller(): SpatialTouchController {
        val model = SpatialModel()
        model.replaceRecords(listOf(SpatialModel.Record(profile, a, SpatialModel.KeyState(-0.2f, 0f, 30)),
            SpatialModel.Record(profile, b, SpatialModel.KeyState(-0.2f, 0f, 30))))
        return SpatialTouchController(SpatialHitResolver(listOf(
            KeyHitGeometry(a, 'a', 50f, 50f, 100f, 100f, true, listOf(b)),
            KeyHitGeometry(b, 'b', 150f, 50f, 100f, 100f, true, listOf(a)))), model)
    }
    private fun down(c: SpatialTouchController, p: SpatialLearningPermit = permit,
        i: SpatialSessionIdentity = identity, kind: SpatialTouchKind = SpatialTouchKind.TAP,
        pointer: Int = 0, count: Int = 1, x: Float = 99f, key: SpatialKeyId? = a) =
        c.onDown(10, pointer, 100, x, 50f, 7, profile, key, p, i, count, kind)
    private fun up(c: SpatialTouchController, p: SpatialLearningPermit = permit,
        i: SpatialSessionIdentity = identity, epoch: Long = 7, time: Long = 150,
        profile: SpatialProfileKey = this.profile, pointer: Int = 0, slop: Boolean = true,
        kind: SpatialTouchKind = SpatialTouchKind.TAP) =
        c.onUp(pointer, time, epoch, profile, p, i, slop, kind = kind)

    @Test fun downLocksTargetUntilUpAndPreservesOriginalCoordinates() {
        val c = controller()
        assertEquals(b, down(c).keyId)
        assertEquals(b, c.lockedTarget(0))
        assertTrue(c.hasPendingOrigin)
        c.onMove(0, 120, 7, profile, permit, identity, true)
        val origin = up(c)!!
        assertEquals(b, origin.physicalKeyId)
        assertEquals(99f, origin.rawX, 0f)
        assertEquals('a', origin.baselineChar)
        assertEquals('b', origin.resolvedChar)
        assertEquals(100L, origin.monotonicTimeMs)
        assertEquals(10L, origin.touchId)
        assertEquals(SpatialDecisionSource.SPATIAL, origin.decisionSource)
        assertFalse(origin.toString().contains("99"))
        assertFalse(c.hasPendingOrigin)
        assertNull(c.lockedTarget(0))
        assertNull(up(c))
    }

    @Test fun deniedUnknownAndStalePermitsNeverRecord() {
        val identities = listOf(identity.copy(generation = 2), identity.copy(inputEpoch = 9),
            identity.copy(policyRevision = 4), identity.copy(consentToken = 5), identity.copy(generation = 0),
            identity.copy(consentToken = 0), identity.copy(inputEpoch = -1))
        for (current in identities) {
            val c = controller()
            assertEquals(a, down(c, i = current).keyId)
            assertFalse(c.hasPendingOrigin)
            assertNull(up(c, i = current))
        }
        val c = controller()
        assertFalse(SpatialLearningPermit.DENIED.matches(-1, -1, -1, -1))
        assertEquals(a, down(c, p = SpatialLearningPermit.DENIED).keyId)
        assertFalse(c.hasPendingOrigin)
    }

    @Test fun multipointerDiscardsEvidenceWithoutRetargetingDispatchedDown() {
        val c = controller()
        down(c)
        c.onPointerCountChanged(2)
        assertFalse(c.hasPendingOrigin)
        assertEquals(b, c.lockedTarget(0))
        assertEquals(a, down(c, pointer = 1, count = 2).keyId)
        assertNull(up(c, pointer = 1))
        assertNull(up(c))
        c.onPointerCountChanged(0)
        down(c)
        assertNotNull(up(c))
    }

    @Test fun unsupportedGesturesAndMultiplePointersNeverRecord() {
        for (kind in SpatialTouchKind.entries.filter { it != SpatialTouchKind.TAP }) {
            val c = controller()
            assertEquals(a, down(c, kind = kind).keyId)
            assertFalse(c.hasPendingOrigin)
            assertNull(up(c))
            c.onCancel()
            down(c)
            assertNull(up(c, kind = kind))
        }
        val c = controller()
        down(c, count = 2)
        assertFalse(c.hasPendingOrigin)
    }

    @Test fun cancelSlopEscapeAndBackwardsTimeProduceNoOrigins() {
        val c = controller()
        down(c)
        c.onCancel()
        assertNull(up(c))
        down(c)
        assertNull(up(c, slop = false))
        down(c)
        assertNull(up(c, time = 99))
        down(c)
        c.onMove(0, 160, 7, profile, permit, identity, true)
        assertNull(up(c, time = 150))
        down(c)
        c.disqualify()
        assertNull(up(c))
    }

    @Test fun invalidPointsAndUnknownTargetsDirectlyPassThrough() {
        for (x in listOf(Float.NaN, Float.POSITIVE_INFINITY, -1f)) {
            val c = controller()
            assertEquals(a, down(c, x = x).keyId)
            assertFalse(c.hasPendingOrigin)
        }
        val c = controller()
        assertNull(down(c, key = null).keyId)
        val unknown = SpatialKeyId(4, 5)
        assertEquals(unknown, down(c, key = unknown).keyId)
        assertFalse(c.hasPendingOrigin)
    }

    @Test fun unrelatedUpCannotReleaseTheLockedPointer() {
        val c = controller()
        down(c)
        assertNull(up(c, pointer = 99))
        assertEquals(b, c.lockedTarget(0))
        assertNotNull(up(c))
    }

    @Test fun revocationAndSessionGeometryChangesEraseEvidence() {
        for (current in listOf(identity.copy(generation = 2), identity.copy(inputEpoch = 3),
            identity.copy(policyRevision = 4), identity.copy(consentToken = 5))) {
            val c = controller()
            down(c)
            assertNull(up(c, i = current))
            assertFalse(c.hasPendingOrigin)
        }
        val c = controller()
        down(c)
        assertNull(up(c, epoch = 8))
        down(c)
        assertNull(up(c, profile = profile.copy(floating = true)))
        down(c)
        assertNull(up(c, p = permit.copy(allowed = false)))
    }

    @Test fun disallowingRetargetPreservesBaselineOriginForLearning() {
        val c = controller()
        val decision = c.onDown(20, 0, 100, 99f, 50f, 7, profile, a, permit, identity, allowRetarget = false)
        assertEquals(a, decision.keyId)
        assertEquals(SpatialDecisionSource.BASELINE, decision.decisionSource)
        assertTrue(c.hasPendingOrigin)
        val origin = checkNotNull(up(c))
        assertEquals(a, origin.physicalKeyId)
        assertEquals('a', origin.baselineChar)
        assertEquals('a', origin.resolvedChar)
        assertEquals(SpatialDecisionSource.BASELINE, origin.decisionSource)
    }
}
