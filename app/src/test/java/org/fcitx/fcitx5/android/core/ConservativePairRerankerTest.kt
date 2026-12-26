/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.fcitx.fcitx5.android.core.ConservativePairReranker.CandidateItem
import org.fcitx.fcitx5.android.core.ConservativePairReranker.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConservativePairRerankerTest {
    private fun snapshot(
        generation: Long = 10L,
        revision: Long = 3L,
        candidateVersion: Long = 7L,
        schema: String = "lince",
        permissionAllowed: Boolean = true,
        permissionRevision: Long = 2L,
        context: String? = "不动产",
        candidates: List<CandidateItem> = listOf(
            CandidateItem("等级", 0),
            CandidateItem("登记", 1),
            CandidateItem("等及", 4),
        ),
    ) = Snapshot(
        generation = generation,
        revision = revision,
        candidateVersion = candidateVersion,
        schema = schema,
        permissionAllowed = permissionAllowed,
        permissionRevision = permissionRevision,
        context = context,
        candidates = candidates,
    )

    @Test
    fun reordersOnlyWithStrictEvidenceAndPreservesNativeIndex() {
        val table = mapOf("不动产" to mapOf("登记" to 41, "等级" to 1))
        val snap = snapshot()
        val proposal = ConservativePairReranker.shadowRerank(snap, table, minCount = 2)
        assertTrue(proposal.applied)
        assertEquals(listOf(1, 0, 4), proposal.displayOrder.map { it.nativeIndex })
        assertEquals(listOf("登记", "等级", "等及"), proposal.displayOrder.map { it.text })

        val applied = ConservativePairReranker.applyIfCurrent(snap, proposal)
        assertTrue(applied.applied)
        assertEquals(1, applied.displayOrder.first().nativeIndex)
    }

    @Test
    fun tiesAndBelowMinCountKeepOriginalOrder() {
        val snap = snapshot()
        val tie = ConservativePairReranker.shadowRerank(snap, mapOf("不动产" to mapOf("等级" to 5, "登记" to 5)))
        assertFalse(tie.applied)
        assertEquals("no-strict-evidence-over-top1", tie.reason)

        val belowMin = ConservativePairReranker.shadowRerank(snap, mapOf("不动产" to mapOf("登记" to 1)), minCount = 2)
        assertFalse(belowMin.applied)
        assertEquals("no-strict-evidence-over-top1", belowMin.reason)
    }

    @Test
    fun rejectsPermissionDeniedInvalidContextAndDuplicateNativeIndices() {
        val table = mapOf("不动产" to mapOf("登记" to 41))
        assertEquals(
            "permission-denied",
            ConservativePairReranker.shadowRerank(snapshot(permissionAllowed = false), table).reason
        )
        assertEquals(
            "invalid-context",
            ConservativePairReranker.shadowRerank(snapshot(context = "abc"), table).reason
        )
        assertEquals(
            "invalid-native-index",
            ConservativePairReranker.shadowRerank(
                snapshot(candidates = listOf(CandidateItem("等级", 1), CandidateItem("登记", 1))),
                table
            ).reason
        )
    }

    @Test
    fun applyIfCurrentRejectsStaleRevokedOrMismatchedSnapshots() {
        val table = mapOf("不动产" to mapOf("登记" to 41))
        val proposal = ConservativePairReranker.shadowRerank(snapshot(), table)

        assertEquals("stale-generation", ConservativePairReranker.applyIfCurrent(snapshot(generation = 11L), proposal).reason)
        assertEquals("stale-revision", ConservativePairReranker.applyIfCurrent(snapshot(revision = 4L), proposal).reason)
        assertEquals("stale-candidateVersion", ConservativePairReranker.applyIfCurrent(snapshot(candidateVersion = 8L), proposal).reason)
        assertEquals("stale-schema", ConservativePairReranker.applyIfCurrent(snapshot(schema = "double_pinyin"), proposal).reason)
        assertEquals("stale-permissionRevision", ConservativePairReranker.applyIfCurrent(snapshot(permissionRevision = 3L), proposal).reason)
        assertEquals("permission-revoked", ConservativePairReranker.applyIfCurrent(snapshot(permissionAllowed = false), proposal).reason)
        assertEquals(
            "candidate-set-mismatch",
            ConservativePairReranker.applyIfCurrent(
                snapshot(candidates = listOf(CandidateItem("等级", 0), CandidateItem("别的", 1))),
                proposal
            ).reason
        )
    }

    @Test
    fun shorterPrefixCandidateNeverJumpsOverLongerTop1() {
        val snap = snapshot(
            context = "地址",
            candidates = listOf(
                CandidateItem("在那里", 0),
                CandidateItem("在哪里", 1),
                CandidateItem("在哪", 2),
            ),
        )
        val table = mapOf("地址" to mapOf("在哪" to 500, "在哪里" to 42))
        val proposal = ConservativePairReranker.shadowRerank(snap, table, minCount = 2)
        assertTrue(proposal.applied)
        assertEquals(listOf("在哪里", "在那里", "在哪"), proposal.displayOrder.map { it.text })
        assertEquals(listOf(1, 0, 2), proposal.displayOrder.map { it.nativeIndex })
        assertEquals(42, proposal.top1Score)

        val prefixOnlyTable = mapOf("总部" to mapOf("在哪里" to 6))
        val prefixOnlySnap = snapshot(
            context = "总部",
            candidates = listOf(
                CandidateItem("在哪里呢", 0),
                CandidateItem("在哪里", 1),
            ),
        )
        val unchanged = ConservativePairReranker.shadowRerank(prefixOnlySnap, prefixOnlyTable, minCount = 2)
        assertFalse(unchanged.applied)
        assertEquals("no-strict-evidence-over-top1", unchanged.reason)
    }
}
