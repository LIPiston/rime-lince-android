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
        return rerankWithLookup(snapshot, candidates, minCount, topK) { text -> contextCounts[text] ?: 0 }
    }

    /**
     * Compact `LCP1` binary table overload sharing the exact same safety rules:
     * default-deny permission, CJK 1..16 context, unique non-negative native indices,
     * same-length guard against shorter prefix promotion, and strict evidence over Top-1.
     */
    fun shadowRerank(
        snapshot: Snapshot,
        table: ConservativePairTable,
        minCount: Int = table.minCount,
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

        val ctxIdx = table.findContextIndex(context!!)
        if (ctxIdx < 0) return unchanged("unknown-context")
        return rerankWithLookup(snapshot, candidates, minCount, topK) { text ->
            table.lookupInContext(ctxIdx, text)
        }
    }

    /**
     * Fast path for page 0 display permutation on the single owner.
     * Returns an IntArray of original native indices (length = min(topK, candidates.size))
     * if strict same-length evidence improves Top-1, or null to keep original Rime order.
     */
    fun computeTopKPermutation(
        context: String?,
        candidateTexts: Array<String>,
        table: ConservativePairTable,
        minCount: Int = table.minCount,
        topK: Int = DEFAULT_TOP_K,
    ): IntArray? {
        if (!isValidContext(context) || candidateTexts.size < 2 || topK < 2) return null
        val ctxIdx = table.findContextIndex(context!!)
        if (ctxIdx < 0) return null
        val windowSize = minOf(topK, candidateTexts.size)
        val top1Length = candidateTexts[0].length
        val scores = IntArray(windowSize)
        var best = 0
        for (i in 0 until windowSize) {
            val s = if (candidateTexts[i].length == top1Length) {
                table.lookupInContext(ctxIdx, candidateTexts[i])
            } else 0
            scores[i] = s
            if (s > best) best = s
        }
        if (best < minCount || best <= scores[0]) return null
        // Insertion sort on <=5 elements avoids boxing/Comparator allocations.
        val order = IntArray(windowSize) { it }
        for (i in 1 until windowSize) {
            val key = order[i]
            val keyScore = scores[key]
            var j = i - 1
            while (j >= 0 && scores[order[j]] < keyScore) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = key
        }
        return order
    }

    private inline fun rerankWithLookup(
        snapshot: Snapshot,
        candidates: List<CandidateItem>,
        minCount: Int,
        topK: Int,
        scoreOf: (String) -> Int,
    ): Proposal {
        val windowSize = minOf(topK, candidates.size)
        val window = candidates.subList(0, windowSize)
        val tail = candidates.subList(windowSize, candidates.size)
        // Compare only candidates matching Top-1 character length so a shorter
        // prefix candidate can never be promoted over a longer full-coverage word.
        val top1Length = window[0].text.length
        val scores = IntArray(windowSize) { i ->
            if (window[i].text.length == top1Length) scoreOf(window[i].text) else 0
        }
        val best = scores.maxOrNull() ?: 0
        if (best < minCount || best <= scores[0]) {
            return Proposal(
                generation = snapshot.generation,
                revision = snapshot.revision,
                candidateVersion = snapshot.candidateVersion,
                schema = snapshot.schema,
                permissionRevision = snapshot.permissionRevision,
                applied = false,
                reason = "no-strict-evidence-over-top1",
                displayOrder = candidates,
            )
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
