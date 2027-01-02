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
    const val MAX_EDITS = 3
    // Prefer a nearby key completing one syllable over splitting it into several fragments.
    private const val SYLLABLE_COST = 1.25
    private const val MIN_SUBSTITUTION_COST = 0.5
    private const val MAX_SUBSTITUTION_COST = 2.0
    // Fixed non-adjacent single-letter confusions typed -> intended; layout-independent.
    private const val EXPLICIT_SUBSTITUTION_COST = 1.25
    private val explicitSubstitutions = mapOf('h' to 'f', 'l' to 'n', 'n' to 'l')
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

    /**
     * Syntactic segmentability only; a legal spelling can still be the wrong word.
     * Exact spelling check: every apostrophe-delimited part must be fully covered by valid syllables.
     */
    fun isFullySegmentable(raw: String): Boolean {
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

    /** Kept for existing callers; identical to [isFullySegmentable]. */
    fun fullySegmentable(raw: String): Boolean = isFullySegmentable(raw)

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

    /**
     * Substitution cost from [from] to [to]: nearby keyboard geometry wins when d <= 2.0,
     * otherwise a fixed non-adjacent confusion applies without residual projection.
     */
    private fun substitutionEditCost(
        from: Char,
        to: Char,
        layout: CorrectionKeyLayout?,
        residuals: List<TapResidual>?,
        sourceIndex: Int,
        diagonalSlope: Double,
    ): Double? {
        val d = distance(from, to, layout)
        if (d <= 2.0) {
            return substitutionCost(1.0 + (d - 1.0) * diagonalSlope, from, to,
                residuals?.getOrNull(sourceIndex), layout)
        }
        return if (explicitSubstitutions[from] == to) EXPLICIT_SUBSTITUTION_COST else null
    }

    data class Variant(val input: String, val cost: Double, val editCost: Double = cost)

    // Private scored-decode key candidate flags (C ABI v1).
    const val KEY_FLAG_ACTUAL = 1
    const val KEY_FLAG_ADJACENT = 2
    const val KEY_FLAG_EXPLICIT = 4
    const val KEY_FLAG_RESIDUAL = 8

    data class KeyCandidate(val char: Char, val cost: Double, val flags: Int)

    fun fullPinyinEditCosts(): DoubleArray = doubleArrayOf(
        fullPinyinCosts.duplicate, fullPinyinCosts.deletion, fullPinyinCosts.insertion,
        fullPinyinCosts.nearbyDeletion, fullPinyinCosts.transposition,
    )

    private fun residualProjected(
        from: Char,
        to: Char,
        residual: TapResidual?,
        layout: CorrectionKeyLayout?,
    ): Boolean {
        if (residual == null) return false
        val vector = keyDelta(from, to, layout) ?: return false
        val lengthSquared = vector.first * vector.first + vector.second * vector.second
        if (!(lengthSquared > 0.0) || !lengthSquared.isFinite()) return false
        val projection = (residual.dx.toDouble() * vector.first +
            residual.dy.toDouble() * vector.second) / lengthSquared
        return projection.isFinite()
    }

    /**
     * Per-key candidates for the private scored decoder. Uses the same layout, residual and
     * explicit-substitution costs as [rankedVariants]; actual key costs 0, at most 8 per key.
     * Returns emptyList when raw is not a bounded pure a-z spelling.
     */
    fun keyCandidates(
        raw: String,
        layout: CorrectionKeyLayout?,
        tapResiduals: List<TapResidual>?,
        diagonalSlope: Double,
    ): List<List<KeyCandidate>> {
        if (raw.isEmpty() || raw.length > 24 || raw.any { it !in 'a'..'z' }) return emptyList()
        val residuals = validatedResiduals(raw, tapResiduals)
        val slope = if (diagonalSlope.isFinite() && diagonalSlope >= 0.0) diagonalSlope
            else DEFAULT_DIAGONAL_SLOPE
        val keys = ArrayList<List<KeyCandidate>>(raw.length)
        for (i in raw.indices) {
            val from = raw[i]
            val residual = residuals?.getOrNull(i)
            val best = HashMap<Char, KeyCandidate>(8)
            fun offer(char: Char, cost: Double, flags: Int) {
                if (!cost.isFinite()) return
                val clamped = cost.coerceIn(0.0, 100.0)
                val existing = best[char]
                if (existing == null || clamped < existing.cost)
                    best[char] = KeyCandidate(char, clamped, flags)
            }
            offer(from, 0.0, KEY_FLAG_ACTUAL)
            for (to in 'a'..'z') {
                if (to == from) continue
                val d = distance(from, to, layout)
                if (d <= 2.0) {
                    val cost = substitutionCost(1.0 + (d - 1.0) * slope, from, to, residual, layout)
                    var flags = KEY_FLAG_ADJACENT
                    if (residualProjected(from, to, residual, layout)) flags = flags or KEY_FLAG_RESIDUAL
                    offer(to, cost, flags)
                } else if (explicitSubstitutions[from] == to) {
                    offer(to, EXPLICIT_SUBSTITUTION_COST, KEY_FLAG_EXPLICIT)
                }
            }
            keys += best.values.sortedWith(compareBy({ it.cost }, { it.char })).take(8)
        }
        return keys
    }

    fun variants(raw: String, schema: String): List<String> = rankedVariants(raw, schema).map { it.input }

    // Keep the search's keyboard/syllable cost when comparing decoded Chinese
    // explanations; counting all edits equally loses useful noise information.
    fun rankedVariants(raw: String, schema: String, prior: PinyinCorrectionPrior? = null,
                       layout: CorrectionKeyLayout? = null,
                       allowDoublePinyinLengthEdits: Boolean = false,
                       tapResiduals: List<TapResidual>? = null,
                       diagonalSlope: Double = DEFAULT_DIAGONAL_SLOPE,
                       maxEdits: Int = MAX_EDITS,
                       maxFullVariants: Int = MAX_FULL_PINYIN_VARIANTS,
                       priorInDp: Boolean = false,
                       priorWeight: Double = 0.1,
                       checkActive: () -> Unit = {}): List<Variant> {
        checkActive()
        if (!supports(schema) || raw.length !in (if (schema == "lince") 3 else 2)..24 || raw.any { it !in 'a'..'z' && it != '\'' } ||
            raw.first() == '\'' || raw.last() == '\'' || "''" in raw) return emptyList()
        val double = schema != "lince"
        val alphabet = "abcdefghijklmnopqrstuvwxyz"
        val residuals = validatedResiduals(raw, tapResiduals)
        val slope = if (diagonalSlope.isFinite() && diagonalSlope >= 0.0) diagonalSlope else DEFAULT_DIAGONAL_SLOPE
        if (!double) {
            // Invalid tuning values fail closed to the production defaults.
            val edits = if (maxEdits in 0..8) maxEdits else MAX_EDITS
            val variantsLimit = if (maxFullVariants in 1..MAX_VARIANTS) maxFullVariants
                else MAX_FULL_PINYIN_VARIANTS
            val weight = if (priorWeight.isFinite() && priorWeight >= 0.0) priorWeight else 0.1
            val variants = fullPinyinVariants(raw, checkActive, layout, residuals, slope,
                edits, variantsLimit, prior, priorInDp, weight)
            if (prior == null) return variants
            // Keep the strongest keyboard path first: a short native budget may end
            // before the prior's order reaches it. Use the prior for the remaining
            // probes only; it is deliberately absent from final Chinese scoring.
            val ranked = variants.map { variant ->
                checkActive()
                variant.copy(cost = variant.editCost + weight *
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
                if (replacement == c) continue
                val cost = substitutionEditCost(c, replacement, layout, residuals, i,
                    diagonalSlope) ?: continue
                add(raw.take(i) + replacement + raw.drop(i + 1), cost, false)
            }
        }
        for (i in 0..raw.length) for (c in alphabet) {
            add(raw.take(i) + c + raw.drop(i), costs.insertion, true)
        }
    }

    private data class SyllableEdit(
        val end: Int,
        val text: String,
        val cost: Double,
        val edits: Int,
        val priorId: Int = -1,
    )

    private class DpState(
        val key: String,
        var cost: Double,
        var row: Int,
        var priorUnits: Int,
        var rank: Double,
    ) {
        var heapIndex = -1
    }

    private fun rankOf(
        cost: Double,
        priorUnits: Int,
        length: Int,
        priorActive: Boolean,
        priorWeight: Double,
    ): Double = if (!priorActive) cost
    else if (priorUnits < 0) Double.POSITIVE_INFINITY
    else cost + priorWeight * (priorUnits / 256.0 - 3.0 * length)

    /**
     * Bounded top-K bucket. [limit] is small (32..64): a binary max-heap keeps the worst
     * retained entry at the root, so a candidate worse than the current K-th entry is dropped
     * before any map/state allocation. Rank only improves as better paths arrive, so dropping
     * a non-top-K spelling is exact: a later better path to the same spelling re-enters.
     */
    private class DpBucket(private val limit: Int) {
        private val map = HashMap<String, DpState>((limit * 4) / 3 + 8)
        private val heap = arrayOfNulls<DpState>(limit)
        var size = 0
            private set

        fun stateAt(index: Int): DpState = heap[index]!!

        private fun isWorse(a: DpState, b: DpState): Boolean {
            val cmp = a.rank.compareTo(b.rank)
            return cmp > 0 || (cmp == 0 && a.key > b.key)
        }

        private fun isBetter(rank: Double, key: String, other: DpState): Boolean {
            val cmp = rank.compareTo(other.rank)
            return cmp < 0 || (cmp == 0 && key < other.key)
        }

        private fun swap(a: Int, b: Int) {
            val first = heap[a]!!
            val second = heap[b]!!
            heap[a] = second
            heap[b] = first
            second.heapIndex = a
            first.heapIndex = b
        }

        private fun siftUp(index: Int) {
            var child = index
            while (child > 0) {
                val parent = (child - 1) ushr 1
                if (!isWorse(heap[child]!!, heap[parent]!!)) break
                swap(child, parent)
                child = parent
            }
        }

        private fun siftDown(index: Int) {
            var parent = index
            while (true) {
                val left = parent * 2 + 1
                if (left >= size) break
                val right = left + 1
                var worst = left
                if (right < size && isWorse(heap[right]!!, heap[left]!!)) worst = right
                if (!isWorse(heap[worst]!!, heap[parent]!!)) break
                swap(worst, parent)
                parent = worst
            }
        }

        fun add(key: String, cost: Double, row: Int, priorUnits: Int, rank: Double) {
            val existing = map[key]
            if (existing != null) {
                val cmp = rank.compareTo(existing.rank)
                if (cmp < 0 || (cmp == 0 && cost < existing.cost)) {
                    existing.cost = cost
                    existing.row = row
                    existing.priorUnits = priorUnits
                    existing.rank = rank
                    siftDown(existing.heapIndex)
                }
                return
            }
            if (size < limit) {
                val state = DpState(key, cost, row, priorUnits, rank)
                map[key] = state
                state.heapIndex = size
                heap[size] = state
                size++
                siftUp(state.heapIndex)
                return
            }
            val worst = heap[0]!!
            if (!isBetter(rank, key, worst)) return
            map.remove(worst.key)
            val state = DpState(key, cost, row, priorUnits, rank)
            map[key] = state
            heap[0] = state
            state.heapIndex = 0
            siftDown(0)
        }
    }

    private val dpStateOrder = Comparator<DpState> { a, b ->
        val cmp = a.rank.compareTo(b.rank)
        if (cmp != 0) cmp else a.key.compareTo(b.key)
    }

    private fun editableMatch(
        part: String,
        partIsSyllable: Boolean,
        value: String,
        end: Int,
        cost: Double,
        prior: PinyinCorrectionPrior?,
        cachePriorId: Boolean,
    ): SyllableEdit {
        // For equally close keys, retain the onset of a valid syllable or short fragment.
        // Longer invalid fragments may have a mistyped onset or span several syllables,
        // so do not anchor their first key.
        val initialCost = if (part[0] != value[0]) {
            (if (partIsSyllable) 0.125 else if (part.length <= 2) 0.0625 else 0.0) +
                (if (part[0] !in "aeiouv" && value[0] in "aeiouv") 0.25 else 0.0)
        } else 0.0
        val id = if (cachePriorId) prior?.syllableId(value) ?: -1 else -1
        return SyllableEdit(end, value, cost + initialCost + SYLLABLE_COST, 1, id)
    }

    private fun oneCharInsertion(part: String, value: String): Boolean {
        val length = part.length
        if (value.length != length + 1) return false
        var i = 0
        while (i < length && part[i] == value[i]) i++
        while (i < length && part[i] == value[i + 1]) i++
        return i == length
    }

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
                if (sameTail(first + 1, first + 1))
                    substitutionEditCost(raw[first], target[first], layout, residuals,
                        offset + first, diagonalSlope)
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

    // Generate the small set of one-edit candidate spellings and look them up in the
    // syllable set, instead of testing every same-length syllable against every fragment.
    private fun syllableMatches(
        raw: String,
        start: Int,
        layout: CorrectionKeyLayout?,
        residuals: List<TapResidual>?,
        diagonalSlope: Double,
        prior: PinyinCorrectionPrior?,
        cachePriorId: Boolean,
    ): MutableList<SyllableEdit> {
        val matches = ArrayList<SyllableEdit>(24)
        if (raw[start] == '\'') {
            matches.add(SyllableEdit(start + 1, "'", 0.0, 0, -2))
            return matches
        }
        val alphabet = "abcdefghijklmnopqrstuvwxyz"
        val boundary = raw.indexOf('\'', start).let { if (it < 0) raw.length else it }
        for (end in start + 1..minOf(boundary, start + 7)) {
            val part = raw.substring(start, end)
            val length = part.length
            val partIsSyllable = part in syllables
            if (partIsSyllable) {
                val id = if (cachePriorId) prior?.syllableId(part) ?: -1 else -1
                matches.add(SyllableEdit(end, part, SYLLABLE_COST, 0, id))
            }
            // Same-length edits: single substitution or adjacent transposition.
            if (length in 1..MAX_SYLLABLE_LENGTH) {
                for (i in 0 until length) {
                    val from = part[i]
                    val prefix = part.substring(0, i)
                    val suffix = part.substring(i + 1)
                    for (c in alphabet) {
                        if (c == from) continue
                        val candidate = prefix + c + suffix
                        if (candidate !in syllables) continue
                        val cost = substitutionEditCost(from, c, layout, residuals, start + i,
                            diagonalSlope) ?: continue
                        matches.add(editableMatch(part, partIsSyllable, candidate, end, cost, prior, cachePriorId))
                    }
                    if (i + 1 < length) {
                        val next = part[i + 1]
                        if (next != from) {
                            val candidate = part.substring(0, i) + next + from + part.substring(i + 2)
                            if (candidate in syllables) {
                                matches.add(editableMatch(part, partIsSyllable, candidate, end,
                                    fullPinyinCosts.transposition, prior, cachePriorId))
                            }
                        }
                    }
                }
            }
            // Deletion: remove one byte (first mismatch is always at the deleted byte or
            // the first duplicate it collapses into; syllableEditCost computes that exactly).
            if (length >= 2 && length - 1 <= MAX_SYLLABLE_LENGTH) {
                for (i in 0 until length) {
                    if (i > 0 && part[i] == part[i - 1]) continue
                    val candidate = part.substring(0, i) + part.substring(i + 1)
                    if (candidate !in syllables) continue
                    val cost = syllableEditCost(part, candidate, layout, residuals, start, diagonalSlope) ?: continue
                    matches.add(editableMatch(part, partIsSyllable, candidate, end, cost, prior, cachePriorId))
                }
            }
            // Insertion: either generate every one-byte insertion or scan the shorter
            // destination bucket, whichever is cheaper.
            val insertedLength = length + 1
            if (insertedLength <= MAX_SYLLABLE_LENGTH) {
                val bucket = syllablesByLength[insertedLength]
                if (bucket.size <= alphabet.length * insertedLength) {
                    for (value in bucket) {
                        if (!oneCharInsertion(part, value)) continue
                        matches.add(editableMatch(part, partIsSyllable, value, end,
                            fullPinyinCosts.insertion, prior, cachePriorId))
                    }
                } else {
                    for (i in 0..length) {
                        val prefix = part.substring(0, i)
                        val suffix = part.substring(i)
                        for (c in alphabet) {
                            if (i > 0 && part[i - 1] == c) continue
                            val candidate = prefix + c + suffix
                            if (candidate !in syllables) continue
                            matches.add(editableMatch(part, partIsSyllable, candidate, end,
                                fullPinyinCosts.insertion, prior, cachePriorId))
                        }
                    }
                }
            }
        }
        return matches
    }

    private fun fullPinyinVariants(
        raw: String,
        checkActive: () -> Unit,
        layout: CorrectionKeyLayout?,
        residuals: List<TapResidual>?,
        diagonalSlope: Double,
        maxEdits: Int,
        maxFullVariants: Int,
        prior: PinyinCorrectionPrior?,
        priorInDp: Boolean,
        priorWeight: Double,
    ): List<Variant> {
        // A bounded lattice combines local edits across syllables, including inputs whose
        // intermediate spelling is still invalid. Each bucket retains separate edit budgets.
        val priorTable = if (priorInDp) prior else null
        val priorActive = priorTable != null
        val bands = Array(raw.length + 1) { arrayOfNulls<DpBucket>(maxEdits + 1) }
        val initial = DpBucket(maxFullVariants)
        initial.add("", 0.0, 0, 0, 0.0)
        bands[0][0] = initial
        for (start in raw.indices) {
            checkActive()
            val matches = syllableMatches(raw, start, layout, residuals, diagonalSlope,
                priorTable, priorActive)
            for (used in 0..maxEdits) {
                checkActive()
                val bucket = bands[start][used] ?: continue
                for (index in 0 until bucket.size) {
                    val state = bucket.stateAt(index)
                    val prefix = state.key
                    for (match in matches) {
                        val nextUsed = used + match.edits
                        if (nextUsed > maxEdits) continue
                        val nextLength = prefix.length + match.text.length
                        if (nextLength > 25) continue
                        val nextCost = state.cost + match.cost
                        var nextRow = 0
                        var nextPrior = 0
                        if (priorTable != null) {
                            if (match.text == "'") {
                                nextRow = state.row
                                nextPrior = state.priorUnits
                            } else if (state.priorUnits >= 0 && match.priorId >= 0) {
                                nextRow = match.priorId + 1
                                nextPrior = state.priorUnits +
                                    priorTable.pairCostUnits(state.row, match.priorId)
                            } else {
                                nextRow = -1
                                nextPrior = -1
                            }
                        }
                        val nextRank = rankOf(nextCost, nextPrior, nextLength,
                            priorActive, priorWeight)
                        val value = prefix + match.text
                        var target = bands[match.end][nextUsed]
                        if (target == null) {
                            target = DpBucket(maxFullVariants)
                            bands[match.end][nextUsed] = target
                        }
                        target.add(value, nextCost, nextRow, nextPrior, nextRank)
                    }
                }
                bands[start][used] = null
            }
        }
        val results = DpBucket(maxFullVariants)
        for (used in 0..maxEdits) {
            val bucket = bands[raw.length][used] ?: continue
            for (index in 0 until bucket.size) {
                val state = bucket.stateAt(index)
                val value = state.key
                if (value == raw || value.length !in 2..25) continue
                results.add(value, state.cost, state.row, state.priorUnits, state.rank)
            }
        }
        val ranked = ArrayList<DpState>(results.size)
        for (index in 0 until results.size) ranked.add(results.stateAt(index))
        ranked.sortWith(dpStateOrder)
        val limit = minOf(ranked.size, maxFullVariants)
        val out = ArrayList<Variant>(limit)
        for (index in 0 until limit) {
            val state = ranked[index]
            out.add(Variant(state.key, state.cost,
                keyboardEditCost(raw, state.key, layout, residuals, diagonalSlope)))
        }
        return out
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
        val rawLength = raw.length
        val targetLength = target.length
        // The deletion cost only depends on the raw byte, not on the target prefix.
        val deletions = DoubleArray(rawLength)
        for (i in 0 until rawLength) {
            val c = raw[i]
            deletions[i] = if (c == '\'') Double.POSITIVE_INFINITY
            // Search gives repeated taps an early probe, but decoded ranking treats
            // repeated and nearby accidental extras alike. A cheap search edge
            // alone is not evidence for deleting a letter from the final sentence.
            else if (raw.getOrNull(i - 1) == c || raw.getOrNull(i + 1) == c) costs.nearbyDeletion
            else if (raw.getOrNull(i - 1)?.let { distance(c, it, layout) <= 2.0 } == true ||
                raw.getOrNull(i + 1)?.let { distance(c, it, layout) <= 2.0 } == true) costs.nearbyDeletion
            else costs.deletion
        }
        val dp = Array(rawLength + 1) { DoubleArray(targetLength + 1) { Double.POSITIVE_INFINITY } }
        dp[0][0] = 0.0
        for (i in 0..rawLength) for (j in 0..targetLength) {
            val cost = dp[i][j]
            if (i < rawLength) dp[i + 1][j] = minOf(dp[i + 1][j], cost + deletions[i])
            if (j < targetLength && target[j] != '\'')
                dp[i][j + 1] = minOf(dp[i][j + 1], cost + costs.insertion)
            if (i < rawLength && j < targetLength) {
                val same = raw[i] == target[j]
                val substitution = if (same) 0.0 else {
                    substitutionEditCost(raw[i], target[j], layout, residuals, i, diagonalSlope)
                        ?: Double.POSITIVE_INFINITY
                }
                dp[i + 1][j + 1] = minOf(dp[i + 1][j + 1], cost + substitution)
                if (i + 1 < rawLength && j + 1 < targetLength && raw[i] != '\'' && raw[i + 1] != '\'' &&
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
    private const val MAX_SYLLABLE_LENGTH = 6
    private val syllablesByLength: Array<List<String>> = run {
        val grouped = syllables.groupBy { it.length }
        Array(MAX_SYLLABLE_LENGTH + 1) { length -> grouped[length] ?: emptyList() }
    }
}
