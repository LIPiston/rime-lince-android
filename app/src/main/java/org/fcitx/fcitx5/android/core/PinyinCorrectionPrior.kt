/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import java.io.DataInputStream
import java.io.InputStream

/** Immutable pinyin bigrams. Only orders probes; Rime still decodes and scores every suggestion. */
internal class PinyinCorrectionPrior private constructor(
    private val syllables: Map<String, Int>,
    private val costs: IntArray,
) {
    fun cost(raw: String): Double {
        val width = syllables.size
        val paths = Array(raw.length + 1) { mutableMapOf<Int, Double>() }
        paths[0][0] = 0.0 // Row zero contains unigram costs.
        for (start in raw.indices) {
            if (raw[start] == '\'') {
                paths[start + 1].putAll(paths[start])
                continue
            }
            for (end in start + 1..minOf(raw.length, start + 6)) {
                val id = syllables[raw.substring(start, end)] ?: continue
                for ((previous, score) in paths[start]) {
                    val next = score + costs[previous * width + id] / 256.0
                    val row = paths[end]
                    row[id + 1] = minOf(row[id + 1] ?: Double.POSITIVE_INFINITY, next)
                }
            }
        }
        return paths.last().values.minOrNull() ?: Double.POSITIVE_INFINITY
    }

    companion object {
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
