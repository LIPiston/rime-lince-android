/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import java.io.DataInputStream
import java.io.InputStream

/**
 * Immutable pinyin bigrams. Only orders probes; Rime still decodes and scores every suggestion.
 *
 * Exposes O(1) syllable lookup / pair cost so the variant lattice can accumulate the prior
 * incrementally along its own syllable path instead of re-running `cost(prefix)` for every beam state.
 */
internal class PinyinCorrectionPrior private constructor(
    private val syllables: Map<String, Int>,
    private val costs: IntArray,
) {
    private val width = syllables.size

    /** 0-based syllable index, or -1 when the spelling is absent from the prior table. */
    fun syllableId(syllable: String): Int = syllables[syllable] ?: -1

    /**
     * Raw integer pair weight. Row 0 is the unigram row; a previous syllable with index [p]
     * uses row `p + 1`. Column [id] is a 0-based syllable index from [syllableId].
     */
    fun pairCostUnits(prevId: Int, id: Int): Int {
        require(prevId in 0..width) { "Invalid previous syllable row" }
        require(id in 0 until width) { "Invalid syllable id" }
        return costs[prevId * width + id]
    }

    /** Bigram/unigram cost in the same units the old `cost(raw)` accumulated. */
    fun pairCost(prevId: Int, id: Int): Double = pairCostUnits(prevId, id) / 256.0

    /** Exact minimum prior cost of [raw], ignoring apostrophes; +infinity when unsegmentable. */
    fun cost(raw: String): Double {
        val length = raw.length
        // Every position only receives states whose last syllable ends there. A syllable is at
        // most 6 bytes long, so at most six distinct last-syllable ids (rows) reach one position.
        val stride = 8
        val rows = IntArray((length + 1) * stride)
        val scores = IntArray((length + 1) * stride) { INF }
        val counts = IntArray(length + 1)
        fun add(position: Int, row: Int, score: Int) {
            val base = position * stride
            for (k in 0 until counts[position]) {
                if (rows[base + k] == row) {
                    if (score < scores[base + k]) scores[base + k] = score
                    return
                }
            }
            val slot = counts[position]
            check(slot < stride) { "Prior state overflow" }
            rows[base + slot] = row
            scores[base + slot] = score
            counts[position] = slot + 1
        }
        add(0, 0, 0)
        for (start in 0 until length) {
            val count = counts[start]
            if (count == 0) continue
            val base = start * stride
            if (raw[start] == '\'') {
                for (k in 0 until count) add(start + 1, rows[base + k], scores[base + k])
                continue
            }
            val last = minOf(length, start + 6)
            for (end in start + 1..last) {
                val id = syllables[raw.substring(start, end)] ?: continue
                var best = INF
                for (k in 0 until count) {
                    val candidate = scores[base + k] + costs[rows[base + k] * width + id]
                    if (candidate < best) best = candidate
                }
                add(end, id + 1, best)
            }
        }
        var best = INF
        val endBase = length * stride
        for (k in 0 until counts[length]) {
            if (scores[endBase + k] < best) best = scores[endBase + k]
        }
        return if (best >= INF) Double.POSITIVE_INFINITY else best / 256.0
    }

    companion object {
        private const val INF = 1_000_000_000

        fun read(input: InputStream): PinyinCorrectionPrior {
            val data = DataInputStream(input.buffered())
            require(data.readInt() == 0x4c435031) { "Invalid correction prior" }
            val count = data.readUnsignedShort()
            require(count in 1..512)
            val labels = buildMap {
                repeat(count) { id ->
                    val size = data.readUnsignedByte()
                    require(size in 1..6)
                    val bytes = ByteArray(size).also { data.readFully(it) }
                    require(bytes.all { it.toInt() in 97..122 })
                    require(put(String(bytes, Charsets.US_ASCII), id) == null)
                }
            }
            val costs = IntArray((count + 1) * count) {
                data.readUnsignedShort().also { require(it <= 16384) }
            }
            require(data.read() == -1) { "Trailing correction prior data" }
            return PinyinCorrectionPrior(labels, costs)
        }
    }
}
