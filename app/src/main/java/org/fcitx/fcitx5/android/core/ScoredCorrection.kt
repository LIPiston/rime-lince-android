/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

/**
 * Kotlin glue for the private lince scored-decode C ABI (LSD1 payload).
 * Not a user-visible feature: guarded by AppPrefs.Internal.scoredLatticeEnabled (default false).
 */
internal object ScoredCorrection {
    const val MAX_SPELLINGS = 32
    const val MAX_SENTENCES = 16
    const val BEAM_WIDTH = 64
    const val BUDGET_MS = 12
    const val QUERY_MODEL_ACTIVE = 1

    fun eligible(schema: String, raw: String): Boolean =
        schema == "lince" && raw.length in 3..24 && raw.all { it in 'a'..'z' }

    /**
     * Builds the LSD1 payload with the legacy fallback bytes at the tail so the native
     * parser can recover them even when the scored header is malformed. Returns null when
     * the input cannot be encoded; callers then keep the legacy action path.
     */
    fun formatPayload(
        raw: String,
        keys: List<List<PinyinCorrection.KeyCandidate>>,
        legacyPayload: String,
        modelActive: Boolean,
    ): String? {
        if (!eligible("lince", raw) || legacyPayload.isEmpty() || keys.size != raw.length) return null
        val legacyBytes = legacyPayload.toByteArray(Charsets.UTF_8).size
        if (legacyBytes > 4096) return null
        val costs = PinyinCorrection.fullPinyinEditCosts()
        val builder = StringBuilder(256 + legacyBytes)
        builder.append("LSD1\n")
        builder.append("legacy_bytes=").append(legacyBytes).append('\n')
        builder.append("raw=").append(raw).append('\n')
        builder.append("params=")
            .append(MAX_SPELLINGS).append(',')
            .append(MAX_SENTENCES).append(',')
            .append(BEAM_WIDTH).append(',')
            .append(BUDGET_MS).append(',')
            .append(if (modelActive) QUERY_MODEL_ACTIVE else 0).append(',')
        costs.forEachIndexed { index, cost ->
            if (index > 0) builder.append(',')
            if (!cost.isFinite() || cost < 0.0 || cost > 100.0) return null
            builder.append(cost)
        }
        builder.append('\n')
        builder.append("keys=").append(raw.length).append('\n')
        for (i in keys.indices) {
            val candidates = keys[i]
            if (candidates.isEmpty() || candidates.size > 4) return null
            val actual = candidates.filter { it.flags and PinyinCorrection.KEY_FLAG_ACTUAL != 0 }
            if (actual.size != 1 || actual[0].char != raw[i] || actual[0].cost != 0.0) return null
            builder.append("k=").append(i).append(';')
            candidates.forEachIndexed { index, candidate ->
                if (candidate.char !in 'a'..'z') return null
                if (!candidate.cost.isFinite() || candidate.cost < 0.0 || candidate.cost > 100.0) return null
                if (candidate.flags <= 0 || candidate.flags > 0xF) return null
                if (index > 0) builder.append(',')
                builder.append(candidate.char).append(':')
                    .append(candidate.cost).append(':')
                    .append(candidate.flags)
            }
            builder.append('\n')
        }
        builder.append(legacyPayload)
        return builder.toString()
    }
}
