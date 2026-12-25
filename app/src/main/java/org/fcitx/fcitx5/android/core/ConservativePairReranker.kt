/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

/**
 * Pure, immutable A2 conservative Top-K exact (context, candidate) pair reranker.
 *
 * Holds no live binding, native snapshot, input gate, thread, or lifecycle state.
 * Not wired into normal candidate ordering until independent device/energy gates pass.
 */
internal object ConservativePairReranker {
    const val DEFAULT_MIN_COUNT = 2
    const val DEFAULT_TOP_K = 5
    const val MAX_CONTEXT_CHARS = 16

    data class CandidateItem(
        val text: String,
        val nativeIndex: Int,
    )

    data class Snapshot(
        val generation: Long,
        val revision: Long,
        val candidateVersion: Long,
        val schema: String,
        val permissionAllowed: Boolean,
        val permissionRevision: Long,
        val context: String?,
        val candidates: List<CandidateItem>,
    )

    data class Proposal(
        val generation: Long,
        val revision: Long,
        val candidateVersion: Long,
        val schema: String,
        val permissionRevision: Long,
        val applied: Boolean,
        val reason: String,
        val displayOrder: List<CandidateItem>,
        val top1Score: Int? = null,
        val originalTop1Score: Int? = null,
    )

    data class ApplyResult(
        val applied: Boolean,
        val reason: String,
        val displayOrder: List<CandidateItem>,
    )

    fun isValidContext(context: String?): Boolean {
        if (context.isNullOrEmpty() || context.length > MAX_CONTEXT_CHARS) return false
        return context.all { it in '\u4e00'..'\u9fff' }
    }

    fun shadowRerank(
        snapshot: Snapshot,
        pairTable: Map<String, Map<String, Int>>,
        minCount: Int = DEFAULT_MIN_COUNT,
        topK: Int = DEFAULT_TOP_K,
    ): Proposal {
        val candidates = snapshot.candidates
        fun unchanged(reason: String) = Proposal(
            generation = snapshot.generation,
            revision = snapshot.revision,
            candidateVersion = snapshot.candidateVersion,
            schema = snapshot.schema,
            permissionRevision = snapshot.permissionRevision,
            applied = false,
            reason = reason,
            displayOrder = candidates,
        )

        if (!snapshot.permissionAllowed) return unchanged("permission-denied")
        val context = snapshot.context
        if (!isValidContext(context)) return unchanged("invalid-context")
        if (candidates.size < 2 || topK < 2) return unchanged("too-few-candidates")

        val seenNative = HashSet<Int>(candidates.size)
        for (item in candidates) {
            if (item.nativeIndex < 0 || !seenNative.add(item.nativeIndex)) {
                return unchanged("invalid-native-index")
            }
        }

        val contextCounts = pairTable[context] ?: return unchanged("unknown-context")
        val windowSize = minOf(topK, candidates.size)
        val window = candidates.subList(0, windowSize)
        val tail = candidates.subList(windowSize, candidates.size)
        val scores = IntArray(windowSize) { i -> contextCounts[window[i].text] ?: 0 }
        val best = scores.maxOrNull() ?: 0
        if (best < minCount || best <= scores[0]) {
            return unchanged("no-strict-evidence-over-top1")
        }

        val orderedIndices = (0 until windowSize).sortedWith(
            compareByDescending<Int> { scores[it] }.thenBy { it }
        )
        val reordered = orderedIndices.map { window[it] } + tail
        return Proposal(
            generation = snapshot.generation,
            revision = snapshot.revision,
            candidateVersion = snapshot.candidateVersion,
            schema = snapshot.schema,
            permissionRevision = snapshot.permissionRevision,
            applied = true,
            reason = "strict-pair-evidence",
            displayOrder = reordered,
            top1Score = best,
            originalTop1Score = scores[0],
        )
    }

    fun applyIfCurrent(current: Snapshot, proposal: Proposal): ApplyResult {
        fun rejected(reason: String) = ApplyResult(false, reason, current.candidates)
        if (current.generation != proposal.generation) return rejected("stale-generation")
        if (current.revision != proposal.revision) return rejected("stale-revision")
        if (current.candidateVersion != proposal.candidateVersion) return rejected("stale-candidateVersion")
        if (current.schema != proposal.schema) return rejected("stale-schema")
        if (current.permissionRevision != proposal.permissionRevision) return rejected("stale-permissionRevision")
        if (!current.permissionAllowed) return rejected("permission-revoked")
        if (!proposal.applied) return rejected(proposal.reason)

        val currentPairs = current.candidates.sortedWith(compareBy({ it.nativeIndex }, { it.text }))
        val proposedPairs = proposal.displayOrder.sortedWith(compareBy({ it.nativeIndex }, { it.text }))
        if (currentPairs != proposedPairs) return rejected("candidate-set-mismatch")
        return ApplyResult(true, proposal.reason, proposal.displayOrder)
    }
}
