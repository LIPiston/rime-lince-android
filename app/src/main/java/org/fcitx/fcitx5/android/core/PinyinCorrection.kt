/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import kotlin.math.abs

private const val MAX_TAP_RESIDUAL = 0.75f

/**
 * Ephemeral normalized tap residual for one raw letter; never absolute pixels, text or persisted.
 * The scorer validates every entry and fails closed to static geometry unless all entries match.
 */
internal data class TapResidual(val letter: Char, val dx: Float, val dy: Float) {
    override fun toString(): String = "TapResidual(redacted)"
}

/** Pure numeric key geometry captured from the active keyboard layout. */
internal data class CorrectionKeyGeometry(
    val character: Char,
    val side: Int,
    val centerX: Float,
    val centerY: Float,
    val width: Float,
    val height: Float,
)

/** Static keyboard geometry normalized to median key size, independent of Android views. */
internal class CorrectionKeyLayout private constructor(
    val geometryEpoch: Long,
    private val keys: Map<Char, List<Key>>,
) {
    private data class Key(val x: Double, val y: Double, val side: Int)

    /** Same-side nearest normalized key-center delta (target - source); null without a same-side pair. */
    fun delta(a: Char, b: Char): Pair<Double, Double>? {
        val from = keys[a] ?: return null
        val to = keys[b] ?: return null
        var best: Pair<Double, Double>? = null
        var bestDistance = Double.POSITIVE_INFINITY
        for (p in from) for (q in to) {
            if (p.side != q.side) continue
            val dx = q.x - p.x
            val dy = q.y - p.y
            val d = dx * dx + dy * dy * 1.5
            if (d < bestDistance) {
                bestDistance = d
                best = dx to dy
            }
        }
        return best
    }

    /** Same-side squared key distance; missing or cross-side keys never match. */
    fun distance(a: Char, b: Char): Double {
        val from = keys[a] ?: return Double.POSITIVE_INFINITY
        val to = keys[b] ?: return Double.POSITIVE_INFINITY
        var best = Double.POSITIVE_INFINITY
        for (p in from) for (q in to) {
            if (p.side != q.side) continue
            val dx = p.x - q.x
            val dy = p.y - q.y
            val d = dx * dx + dy * dy * 1.5
            if (d < best) best = d
        }
        return best
    }

    companion object {
        private const val ROW_BAND_HEIGHT = 0.5
        private const val MIN_HORIZONTAL_STEP = 0.2
        private const val MAX_HORIZONTAL_STEP = 2.5
        private const val MIN_VERTICAL_STEP = 0.5
        private const val MAX_VERTICAL_STEP = 2.5
        private const val MAX_VERTICAL_STAGGER = 1.2

        fun fromGeometries(
            geometryEpoch: Long,
            geometries: List<CorrectionKeyGeometry>,
        ): CorrectionKeyLayout? {
            val entries = mutableMapOf<Char, MutableList<CorrectionKeyGeometry>>()
            val widths = ArrayList<Float>(geometries.size)
            val heights = ArrayList<Float>(geometries.size)
            for (geometry in geometries) {
                val cx = geometry.centerX
                val cy = geometry.centerY
                val width = geometry.width
                val height = geometry.height
                if (!cx.isFinite() || !cy.isFinite() || !width.isFinite() || !height.isFinite() ||
                    cx <= 0f || cy <= 0f || width <= 0f || height <= 0f) return null
                if (geometry.character !in 'a'..'z') continue
                entries.getOrPut(geometry.character) { mutableListOf() }.add(geometry)
                widths.add(width)
                heights.add(height)
            }
            if (entries.size != 26) return null
            val medianWidth = median(widths)
            val medianHeight = median(heights)
            if (!(medianWidth > 0.0) || !(medianHeight > 0.0)) return null
            val letters = entries.values.flatten()
            val horizontalPitch = horizontalPitch(letters, medianWidth, medianHeight)
            val verticalPitch = verticalPitch(letters, horizontalPitch, medianHeight)
            val keys = entries.mapValues { (_, list) ->
                list.map { geometry ->
                    Key(
                        x = geometry.centerX.toDouble() / horizontalPitch,
                        y = geometry.centerY.toDouble() / verticalPitch,
                        side = geometry.side,
                    )
                }
            }
            return CorrectionKeyLayout(geometryEpoch, keys)
        }

        // Drawn key boxes exclude the theme margins; adjacent key centers include them.
        private fun horizontalPitch(
            letters: List<CorrectionKeyGeometry>,
            medianWidth: Double,
            medianHeight: Double,
        ): Double {
            val minStep = MIN_HORIZONTAL_STEP * medianWidth
            val maxStep = MAX_HORIZONTAL_STEP * medianWidth
            val rowBand = ROW_BAND_HEIGHT * medianHeight
            val samples = ArrayList<Double>(letters.size)
            for (from in letters) {
                var best = Double.POSITIVE_INFINITY
                val fromX = from.centerX.toDouble()
                val fromY = from.centerY.toDouble()
                for (to in letters) {
                    if (to.side != from.side) continue
                    if (abs(to.centerY.toDouble() - fromY) > rowBand) continue
                    val dx = to.centerX.toDouble() - fromX
                    if (dx > minStep && dx <= maxStep && dx < best) best = dx
                }
                if (best.isFinite()) samples.add(best)
            }
            return medianOf(samples).takeIf { it > 0.0 && it.isFinite() } ?: medianWidth
        }

        private fun verticalPitch(
            letters: List<CorrectionKeyGeometry>,
            horizontalPitch: Double,
            medianHeight: Double,
        ): Double {
            val minStep = MIN_VERTICAL_STEP * medianHeight
            val maxStep = MAX_VERTICAL_STEP * medianHeight
            val maxStagger = MAX_VERTICAL_STAGGER * horizontalPitch
            val samples = ArrayList<Double>(letters.size)
            for (from in letters) {
                var best = Double.POSITIVE_INFINITY
                val fromX = from.centerX.toDouble()
                val fromY = from.centerY.toDouble()
                for (to in letters) {
                    if (to.side != from.side) continue
                    val dy = to.centerY.toDouble() - fromY
                    if (dy <= minStep || dy > maxStep) continue
                    if (abs(to.centerX.toDouble() - fromX) > maxStagger) continue
                    if (dy < best) best = dy
                }
                if (best.isFinite()) samples.add(best)
            }
            return medianOf(samples).takeIf { it > 0.0 && it.isFinite() } ?: medianHeight
        }

        private fun median(values: List<Float>): Double {
            val sorted = values.sorted()
            val middle = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[middle].toDouble()
                else (sorted[middle - 1].toDouble() + sorted[middle].toDouble()) / 2.0
        }

        private fun medianOf(values: List<Double>): Double {
            if (values.isEmpty()) return Double.NaN
            val sorted = values.sorted()
            val middle = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[middle]
                else (sorted[middle - 1] + sorted[middle]) / 2.0
        }
    }
}

/** Frontend spelling edits. The active schema, not a hardcoded double-pinyin table, decodes them. */
internal object PinyinCorrection {
    const val MAX_VARIANTS = 96
    const val MAX_FULL_PINYIN_VARIANTS = 32
    const val MAX_DOUBLE_PINYIN_LENGTH_VARIANTS = 16
    const val DEFAULT_DIAGONAL_SLOPE = 0.5
    const val MODEL_DIAGONAL_SLOPE = 0.15
    private const val MAX_EDITS = 3
    // Prefer a nearby key completing one syllable over splitting it into several fragments.
    private const val SYLLABLE_COST = 1.25
    private const val MIN_SUBSTITUTION_COST = 0.5
    private const val MAX_SUBSTITUTION_COST = 2.0
    private const val RESIDUAL_PROJECTION_LIMIT = 0.5
    private const val RESIDUAL_COST_WEIGHT = 0.5
    private data class EditCosts(
        val duplicate: Double,
        val deletion: Double,
        val insertion: Double,
        val nearbyDeletion: Double = deletion,
        val transposition: Double = 1.8,
    )
    private val doublePinyinCosts = EditCosts(2.0, 3.0, 3.5)
    // An extra/missing key must compete with a nearby substitution. Otherwise mekiyou
    // prefers me-ku-you to mei-you, and the native probe may exhaust its time budget
    // before it reaches the intended two-syllable spelling. Double pinyin keeps its
    // existing costs: changing the number of keys there also changes pair alignment.
    private val fullPinyinCosts = EditCosts(
        duplicate = 1.0, deletion = 1.5, insertion = 1.75,
        nearbyDeletion = 1.25, transposition = 1.25,
    )
    private val schemas = setOf(
        "lince", "double_pinyin", "double_pinyin_flypy", "double_pinyin_shoudao",
    )
    fun supports(schema: String) = schema in schemas

    /** Syntactic segmentability only; a legal spelling can still be the wrong word. */
    fun fullySegmentable(raw: String): Boolean {
        if (raw.isEmpty() || raw.length > 64 || raw.any { it !in 'a'..'z' && it != '\'' }) return false
        return raw.split('\'').all { part ->
            if (part.isEmpty()) return@all false
            val reachable = BooleanArray(part.length + 1)
            reachable[0] = true
            for (end in 1..part.length) {
                reachable[end] = (maxOf(0, end - 6) until end).any {
                    reachable[it] && part.substring(it, end) in syllables
                }
            }
            reachable[part.length]
        }
    }

    // Standard QWERTY fallback.
    private val positions = buildMap {
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { row, keys ->
            keys.forEachIndexed { column, key -> put(key, (column + row * 0.5) to row) }
        }
    }
    private fun distance(a: Char, b: Char, layout: CorrectionKeyLayout?): Double =
        if (layout != null) layout.distance(a, b) else distance(a, b)

    private fun distance(a: Char, b: Char): Double {
        val p = positions[a] ?: return Double.POSITIVE_INFINITY
        val q = positions[b] ?: return Double.POSITIVE_INFINITY
        return (p.first - q.first) * (p.first - q.first) + (p.second - q.second) * (p.second - q.second) * 1.5
    }

    private fun keyDelta(a: Char, b: Char, layout: CorrectionKeyLayout?): Pair<Double, Double>? {
        if (layout != null) return layout.delta(a, b)
        val p = positions[a] ?: return null
        val q = positions[b] ?: return null
        return (q.first - p.first) to (q.second.toDouble() - p.second.toDouble())
    }

    /** Strict fail-closed validation: any mismatch or non-finite/out-of-range entry disables all residuals. */
    private fun validatedResiduals(raw: String, residuals: List<TapResidual>?): List<TapResidual>? {
        if (residuals == null || residuals.size != raw.length || '\'' in raw) return null
        for (i in raw.indices) {
            val residual = residuals[i]
            if (residual.letter != raw[i] || residual.letter !in 'a'..'z') return null
            if (!residual.dx.isFinite() || !residual.dy.isFinite()) return null
            if (abs(residual.dx) > MAX_TAP_RESIDUAL || abs(residual.dy) > MAX_TAP_RESIDUAL) return null
        }
        return residuals
    }

    /** Bounded substitution adjustment along the source-to-target key direction; never changes eligibility. */
    private fun substitutionCost(
        base: Double,
        from: Char,
        to: Char,
        residual: TapResidual?,
        layout: CorrectionKeyLayout?,
    ): Double {
        if (residual == null) return base
        val vector = keyDelta(from, to, layout) ?: return base
        val lengthSquared = vector.first * vector.first + vector.second * vector.second
        if (!(lengthSquared > 0.0) || !lengthSquared.isFinite()) return base
        val projection = (residual.dx.toDouble() * vector.first +
            residual.dy.toDouble() * vector.second) / lengthSquared
        if (!projection.isFinite()) return base
        val delta = -RESIDUAL_COST_WEIGHT * projection.coerceIn(-RESIDUAL_PROJECTION_LIMIT, RESIDUAL_PROJECTION_LIMIT)
        val adjusted = base + delta
        return if (adjusted.isFinite()) adjusted.coerceIn(MIN_SUBSTITUTION_COST, MAX_SUBSTITUTION_COST) else base
    }

    data class Variant(val input: String, val cost: Double, val editCost: Double = cost)

    fun variants(raw: String, schema: String): List<String> = rankedVariants(raw, schema).map { it.input }

    // Keep the search's keyboard/syllable cost when comparing decoded Chinese
    // explanations; counting all edits equally loses useful noise information.
    fun rankedVariants(raw: String, schema: String, prior: PinyinCorrectionPrior? = null,
                       layout: CorrectionKeyLayout? = null,
                       allowDoublePinyinLengthEdits: Boolean = false,
                       tapResiduals: List<TapResidual>? = null,
                       diagonalSlope: Double = DEFAULT_DIAGONAL_SLOPE,
                       checkActive: () -> Unit = {}): List<Variant> {
        checkActive()
        if (!supports(schema) || raw.length !in (if (schema == "lince") 3 else 2)..24 || raw.any { it !in 'a'..'z' && it != '\'' } ||
            raw.first() == '\'' || raw.last() == '\'' || "''" in raw) return emptyList()
        val double = schema != "lince"
        val alphabet = "abcdefghijklmnopqrstuvwxyz"
        val residuals = validatedResiduals(raw, tapResiduals)
        val slope = if (diagonalSlope.isFinite() && diagonalSlope >= 0.0) diagonalSlope else DEFAULT_DIAGONAL_SLOPE
        if (!double) {
            val variants = fullPinyinVariants(raw, checkActive, layout, residuals, slope)
            if (prior == null) return variants
            // Keep the strongest keyboard path first: a short native budget may end
            // before the prior's order reaches it. Use the prior for the remaining
            // probes only; it is deliberately absent from final Chinese scoring.
            val ranked = variants.map { variant ->
                checkActive()
                variant.copy(cost = variant.editCost + 0.1 *
                    (prior.cost(variant.input) - 3.0 * variant.input.length))
            }
            return ranked.take(1) + ranked.drop(1).sortedBy { it.cost }
        }
        val edits = mutableMapOf<String, Double>()
        val lengthEdits = mutableMapOf<String, Double>()
        fun add(value: String, cost: Double, lengthEdit: Boolean) {
            if (value == raw || value.length !in 2..25) return
            // Keep explicit syllable boundaries. For double pinyin only complete pairs are queried.
            val parts = value.split('\'')
            if (parts.any { it.isEmpty() }) return
            if (parts.all { it.length % 2 == 0 }) {
                edits[value] = minOf(edits[value] ?: Double.POSITIVE_INFINITY, cost)
            } else if (allowDoublePinyinLengthEdits && lengthEdit) {
                // Single-key delete/insert flips one pair to an odd segment. Keep these in a
                // separate quota so they never displace complete-pair edits.
                lengthEdits[value] = minOf(lengthEdits[value] ?: Double.POSITIVE_INFINITY, cost)
            }
        }
        singleEdits(raw, alphabet, doublePinyinCosts, layout, residuals, slope, ::add)
        val result = ArrayList<Variant>(MAX_VARIANTS)
        edits.entries.sortedWith(compareBy({ it.value }, { it.key })).take(MAX_VARIANTS)
            .mapTo(result) { Variant(it.key, it.value) }
        if (allowDoublePinyinLengthEdits && result.size < MAX_VARIANTS) {
            val quota = minOf(MAX_DOUBLE_PINYIN_LENGTH_VARIANTS, MAX_VARIANTS - result.size)
            lengthEdits.entries.sortedWith(compareBy({ it.value }, { it.key })).take(quota)
                .mapTo(result) { Variant(it.key, it.value) }
        }
        return result
    }

    private inline fun singleEdits(
        raw: String,
        alphabet: String,
        costs: EditCosts,
        layout: CorrectionKeyLayout?,
        residuals: List<TapResidual>?,
        diagonalSlope: Double,
        add: (String, Double, Boolean) -> Unit,
    ) {
        for (i in raw.indices) {
            val c = raw[i]
            if (c == '\'') continue
            val duplicate = raw.getOrNull(i - 1) == c || raw.getOrNull(i + 1) == c
            // Nearby accidental keys and repeated taps are likelier than arbitrary extras.
            // Apostrophes are not keys in the position map, so this never crosses a boundary.
            val nearby = costs.nearbyDeletion < costs.deletion &&
                (raw.getOrNull(i - 1)?.let { distance(c, it, layout) <= 2.0 } == true ||
                    raw.getOrNull(i + 1)?.let { distance(c, it, layout) <= 2.0 } == true)
            add(raw.removeRange(i, i + 1), when {
                duplicate -> costs.duplicate
                nearby -> costs.nearbyDeletion
                else -> costs.deletion
            }, true)
            val next = raw.getOrNull(i + 1)
            if (next != null && next in alphabet && next != c) {
                add(raw.take(i) + next + c + raw.drop(i + 2), costs.transposition, false)
            }
            for (replacement in alphabet) {
                val d = distance(c, replacement, layout)
                if (replacement != c && d <= 2.0) {
                    val base = 1.0 + (d - 1.0) * diagonalSlope
                    add(raw.take(i) + replacement + raw.drop(i + 1),
                        substitutionCost(base, c, replacement, residuals?.getOrNull(i), layout), false)
                }
            }
        }
        for (i in 0..raw.length) for (c in alphabet) {
            add(raw.take(i) + c + raw.drop(i), costs.insertion, true)
        }
    }

    private data class SyllableEdit(val end: Int, val text: String, val cost: Double, val edits: Int)

    // Search the small syllable lexicon directly instead of allocating every possible
    // insertion/replacement string (almost all of which are not valid syllables).
    private fun syllableEditCost(
        raw: String,
        target: String,
        layout: CorrectionKeyLayout?,
        residuals: List<TapResidual>?,
        offset: Int,
        diagonalSlope: Double,
    ): Double? {
        var first = 0
        val common = minOf(raw.length, target.length)
        while (first < common && raw[first] == target[first]) first++
        fun sameTail(rawStart: Int, targetStart: Int): Boolean {
            var i = rawStart
            var j = targetStart
            while (i < raw.length && j < target.length) {
                if (raw[i++] != target[j++]) return false
            }
            return i == raw.length && j == target.length
        }
        return when (raw.length - target.length) {
            0 -> {
                if (first == common) return null // Already added as an unedited syllable.
                val d = distance(raw[first], target[first], layout)
                if (d <= 2.0 && sameTail(first + 1, first + 1))
                    substitutionCost(1.0 + (d - 1.0) * diagonalSlope, raw[first], target[first],
                        residuals?.getOrNull(offset + first), layout)
                else if (first + 1 < common && raw[first] == target[first + 1] &&
                    raw[first + 1] == target[first] && sameTail(first + 2, first + 2)) fullPinyinCosts.transposition
                else null
            }
            1 -> {
                if (!sameTail(first + 1, first)) return null
                val c = raw[first]
                when {
                    raw.getOrNull(first - 1) == c || raw.getOrNull(first + 1) == c -> fullPinyinCosts.duplicate
                    raw.getOrNull(first - 1)?.let { distance(c, it, layout) <= 2.0 } == true ||
                        raw.getOrNull(first + 1)?.let { distance(c, it, layout) <= 2.0 } == true -> fullPinyinCosts.nearbyDeletion
                    else -> fullPinyinCosts.deletion
                }
            }
            -1 -> if (sameTail(first, first + 1)) fullPinyinCosts.insertion else null
            else -> null
        }
    }

    private fun fullPinyinVariants(
        raw: String,
        checkActive: () -> Unit,
        layout: CorrectionKeyLayout?,
        residuals: List<TapResidual>?,
        diagonalSlope: Double,
    ): List<Variant> {
        // A bounded lattice combines local edits across syllables, including inputs whose
        // intermediate spelling is still invalid. Each bucket retains separate edit budgets.
        val paths = Array(raw.length + 1) { Array(MAX_EDITS + 1) { mutableMapOf<String, Double>() } }
        paths[0][0][""] = 0.0
        for (start in raw.indices) {
            checkActive()
            val matches = mutableListOf<SyllableEdit>()
            if (raw[start] == '\'') {
                matches.add(SyllableEdit(start + 1, "'", 0.0, 0))
            } else {
                val boundary = raw.indexOf('\'', start).let { if (it < 0) raw.length else it }
                for (end in start + 1..minOf(boundary, start + 7)) {
                    val part = raw.substring(start, end)
                    if (part in syllables) matches.add(SyllableEdit(end, part, SYLLABLE_COST, 0))
                    for (length in maxOf(1, part.length - 1)..part.length + 1) {
                        for (value in syllablesByLength[length].orEmpty()) {
                            val cost = syllableEditCost(part, value, layout, residuals, start, diagonalSlope) ?: continue
                            // For equally close keys, retain the onset of a valid syllable
                            // or short fragment. Longer invalid fragments may have a mistyped
                            // onset or span several syllables, so do not anchor their first key.
                            val initialCost = if (part.first() != value.first()) {
                                (if (part in syllables) 0.125 else if (part.length <= 2) 0.0625 else 0.0) +
                                    (if (part.first() !in "aeiouv" && value.first() in "aeiouv") 0.25 else 0.0)
                            } else 0.0
                            matches.add(SyllableEdit(end, value, cost + initialCost + SYLLABLE_COST, 1))
                        }
                    }
                }
            }
            for (used in 0..MAX_EDITS) {
                checkActive()
                val best = paths[start][used].entries.sortedWith(compareBy({ it.value }, { it.key }))
                    .take(MAX_FULL_PINYIN_VARIANTS)
                for ((prefix, cost) in best) for (match in matches) {
                    if (used + match.edits > MAX_EDITS || prefix.length + match.text.length > 25) continue
                    val bucket = paths[match.end][used + match.edits]
                    val value = prefix + match.text
                    bucket[value] = minOf(bucket[value] ?: Double.POSITIVE_INFINITY, cost + match.cost)
                }
                paths[start][used].clear()
            }
        }
        val results = mutableMapOf<String, Double>()
        paths.last().forEach { bucket -> bucket.forEach { (value, cost) ->
            if (value != raw && value.length in 2..25) results[value] = minOf(results[value] ?: Double.POSITIVE_INFINITY, cost)
        } }
        return results.entries.sortedWith(compareBy({ it.value }, { it.key })).take(MAX_FULL_PINYIN_VARIANTS)
            .map { Variant(it.key, it.value, keyboardEditCost(raw, it.key, layout, residuals, diagonalSlope)) }
    }

    // The search's syllable-count penalty prunes fragmented spellings, but must
    // not favor shorter Chinese text once real candidates are available.
    private fun keyboardEditCost(
        raw: String,
        target: String,
        layout: CorrectionKeyLayout?,
        residuals: List<TapResidual>?,
        diagonalSlope: Double,
    ): Double {
        val costs = fullPinyinCosts
        val dp = Array(raw.length + 1) { DoubleArray(target.length + 1) { Double.POSITIVE_INFINITY } }
        dp[0][0] = 0.0
        fun deletion(i: Int): Double {
            val c = raw[i]
            if (c == '\'') return Double.POSITIVE_INFINITY
            // Search gives repeated taps an early probe, but decoded ranking treats
            // repeated and nearby accidental extras alike. A cheap search edge
            // alone is not evidence for deleting a letter from the final sentence.
            if (raw.getOrNull(i - 1) == c || raw.getOrNull(i + 1) == c) return costs.nearbyDeletion
            return if (raw.getOrNull(i - 1)?.let { distance(c, it, layout) <= 2.0 } == true ||
                raw.getOrNull(i + 1)?.let { distance(c, it, layout) <= 2.0 } == true) costs.nearbyDeletion else costs.deletion
        }
        for (i in 0..raw.length) for (j in 0..target.length) {
            val cost = dp[i][j]
            if (i < raw.length) dp[i + 1][j] = minOf(dp[i + 1][j], cost + deletion(i))
            if (j < target.length && target[j] != '\'')
                dp[i][j + 1] = minOf(dp[i][j + 1], cost + costs.insertion)
            if (i < raw.length && j < target.length) {
                val d = distance(raw[i], target[j], layout)
                val substitution = if (raw[i] == target[j]) 0.0 else if (d <= 2.0)
                    substitutionCost(1.0 + (d - 1.0) * diagonalSlope, raw[i], target[j],
                        residuals?.getOrNull(i), layout)
                    else Double.POSITIVE_INFINITY
                dp[i + 1][j + 1] = minOf(dp[i + 1][j + 1], cost + substitution)
                if (i + 1 < raw.length && j + 1 < target.length && raw[i] != '\'' && raw[i + 1] != '\'' &&
                    raw[i] == target[j + 1] && raw[i + 1] == target[j])
                    dp[i + 2][j + 2] = minOf(dp[i + 2][j + 2], cost + costs.transposition)
            }
        }
        return dp.last().last()
    }

    // Standard Mandarin spellings; v represents ü. These only prune full-pinyin probes.
    private val syllables = ("""
        a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu
        ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo
        da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo e ei en eng er
        fa fan fang fei fen feng fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo
        ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo
        ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo
        la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve lue
        ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu
        na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve nue
        o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu
        qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng ri rong rou ru ruan rui run ruo
        sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo
        ta tai tan tang tao te teng ti tian tiao tie ting tong tou tu tuan tui tun tuo
        wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun
        ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun
        za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo
    """).trim().split(Regex("\\s+")).toSet()
    private val syllablesByLength = syllables.groupBy { it.length }
}
