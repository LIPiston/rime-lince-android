/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

/**
 * Candidate/probe policy for the full-pinyin `lince` correction path only.
 *
 * Long unsegmentable inputs are generated with [RELAXED_MAX_EDITS],
 * [RELAXED_MAX_FULL_VARIANTS], `priorInDp = true` and `priorWeight = PRIOR_WEIGHT`.
 * Only rows satisfying [shouldRelax] may send `editCost > BASE_PROBE_CAP` variants and
 * raise the native full-pinyin probe cap from [BASE_PROBE_CAP] to [RELAXED_PROBE_CAP].
 * Double-pinyin schemas bypass this policy unchanged.
 */
internal object CorrectionVariantPolicy {
    const val RELAXED_HEADER = "#relax-unsegmentable"
    const val RELAXED_MIN_LENGTH = 16
    const val RELAXED_MAX_EDITS = 4
    const val RELAXED_MAX_FULL_VARIANTS = 48
    const val PRIOR_WEIGHT = 0.1
    const val BASE_PROBE_CAP = 2.0
    const val RELAXED_PROBE_CAP = 4.5
    const val EXTRA_OVER2_LIMIT = 16
    const val UNRELAXED_VARIANT_CAP = 32

    /** Strict syntactic gate: full-pinyin `lince`, model active, not fully segmentable, long enough. */
    fun shouldRelax(
        modelActive: Boolean,
        schema: String,
        raw: String,
        fullySegmentable: Boolean,
    ): Boolean = schema == "lince" && modelActive && !fullySegmentable &&
        raw.length >= RELAXED_MIN_LENGTH

    /**
     * Selects the variants sent to the native probe.
     *
     * Unrelaxed rows keep only `editCost <= BASE_PROBE_CAP` and at most the first
     * [UNRELAXED_VARIANT_CAP] ranked entries, matching the production probe budget. Relaxed rows
     * keep every `editCost <= BASE_PROBE_CAP` entry plus at most [EXTRA_OVER2_LIMIT] entries with
     * `editCost` in `(BASE_PROBE_CAP, RELAXED_PROBE_CAP]`, choosing the lowest `editCost` first
     * (rank order breaks ties) while preserving the original candidate order. Entries above
     * [RELAXED_PROBE_CAP] are dropped before the quota is consumed.
     */
    fun forEngine(
        variants: List<PinyinCorrection.Variant>,
        relaxed: Boolean,
    ): List<PinyinCorrection.Variant> {
        if (!relaxed) {
            val kept = ArrayList<PinyinCorrection.Variant>(
                minOf(variants.size, UNRELAXED_VARIANT_CAP),
            )
            for (variant in variants) {
                if (variant.editCost <= BASE_PROBE_CAP) {
                    kept.add(variant)
                    if (kept.size == UNRELAXED_VARIANT_CAP) break
                }
            }
            return kept
        }
        val expensive = ArrayList<Int>()
        for (index in variants.indices) {
            val editCost = variants[index].editCost
            if (editCost > BASE_PROBE_CAP && editCost <= RELAXED_PROBE_CAP) expensive.add(index)
        }
        val selected = expensive.sortedWith(
            compareBy({ variants[it].editCost }, { it }),
        ).take(EXTRA_OVER2_LIMIT).toHashSet()
        val kept = ArrayList<PinyinCorrection.Variant>(
            minOf(variants.size, UNRELAXED_VARIANT_CAP + EXTRA_OVER2_LIMIT),
        )
        for (index in variants.indices) {
            val editCost = variants[index].editCost
            if (editCost <= BASE_PROBE_CAP || index in selected) kept.add(variants[index])
        }
        return kept
    }

    /**
     * Formats the `act(19)` payload. Only relaxed `lince` rows with a non-empty selection get
     * the native relax header; other schemas pass every variant through unchanged.
     */
    fun formatPayload(
        schema: String,
        variants: List<PinyinCorrection.Variant>,
        relaxed: Boolean,
    ): String {
        if (schema != "lince") {
            return variants.joinToString("\n") { "${it.input}\t${it.editCost}" }
        }
        val filtered = forEngine(variants, relaxed)
        if (filtered.isEmpty()) return ""
        val body = filtered.joinToString("\n") { "${it.input}\t${it.editCost}" }
        return if (relaxed) "$RELAXED_HEADER\n$body" else body
    }
}
