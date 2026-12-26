/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import java.io.File

/**
 * Zero-dependency single-character BERT tokenizer matching `export_tiny_reranker_onnx.py`.
 *
 * Input sequence format: `[CLS] + trailing(context, 16) + [SEP] + candidate(<=6) + [SEP]`
 * Token type IDs: `0` for `[CLS] context [SEP]`, `1` for `candidate [SEP]`.
 */
internal class NeuralRerankTokenizer private constructor(
    private val charToId: Map<Int, Int>,
    val padId: Long,
    val unkId: Long,
    val clsId: Long,
    val sepId: Long,
) {
    data class EncodedBatch(
        val inputIds: LongArray,
        val attentionMask: LongArray,
        val tokenTypeIds: LongArray,
        val batchSize: Int,
        val seqLen: Int,
    )

    /** Encode a list of `(context, candidate)` pairs into contiguous padded row-major arrays. */
    fun encodeBatch(context: String, candidates: List<String>): EncodedBatch {
        val ctxIds = encodeChars(context, takeLast = MAX_CONTEXT_TOKENS)
        val candIdsList = candidates.map { encodeChars(it, takeFirst = MAX_CAND_TOKENS) }
        val maxLen = candIdsList.maxOfOrNull { 1 + ctxIds.size + 1 + it.size + 1 } ?: 3
        val bsz = candidates.size
        val inputIds = LongArray(bsz * maxLen) { padId }
        val attentionMask = LongArray(bsz * maxLen)
        val tokenTypeIds = LongArray(bsz * maxLen)

        for (r in 0 until bsz) {
            val base = r * maxLen
            var p = 0
            inputIds[base + p] = clsId
            attentionMask[base + p] = 1L
            p++
            for (cid in ctxIds) {
                inputIds[base + p] = cid
                attentionMask[base + p] = 1L
                p++
            }
            inputIds[base + p] = sepId
            attentionMask[base + p] = 1L
            p++
            val cids = candIdsList[r]
            for (wid in cids) {
                inputIds[base + p] = wid
                attentionMask[base + p] = 1L
                tokenTypeIds[base + p] = 1L
                p++
            }
            inputIds[base + p] = sepId
            attentionMask[base + p] = 1L
            tokenTypeIds[base + p] = 1L
        }
        return EncodedBatch(inputIds, attentionMask, tokenTypeIds, bsz, maxLen)
    }

    internal fun encodeChars(text: String, takeFirst: Int = Int.MAX_VALUE, takeLast: Int = Int.MAX_VALUE): LongArray {
        val cps = ArrayList<Long>(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            val key = if (cp in 'A'.code..'Z'.code) cp + ('a'.code - 'A'.code) else cp
            cps.add((charToId[key] ?: unkId.toInt()).toLong())
        }
        val sliced = when {
            cps.size > takeLast -> cps.subList(cps.size - takeLast, cps.size)
            cps.size > takeFirst -> cps.subList(0, takeFirst)
            else -> cps
        }
        return LongArray(sliced.size) { sliced[it] }
    }

    companion object {
        const val MAX_CONTEXT_TOKENS = 16
        const val MAX_CAND_TOKENS = 6

        fun load(vocabFile: File): NeuralRerankTokenizer? = load(vocabFile.readLines(Charsets.UTF_8))

        fun load(lines: List<String>): NeuralRerankTokenizer? {
            if (lines.size < 16) return null
            var padId = -1L
            var unkId = -1L
            var clsId = -1L
            var sepId = -1L
            val map = HashMap<Int, Int>(lines.size * 2)
            for ((idx, raw) in lines.withIndex()) {
                val tok = raw.trimEnd('\r')
                when (tok) {
                    "[PAD]" -> padId = idx.toLong()
                    "[UNK]" -> unkId = idx.toLong()
                    "[CLS]" -> clsId = idx.toLong()
                    "[SEP]" -> sepId = idx.toLong()
                    else -> if (tok.isNotEmpty() && tok.codePointCount(0, tok.length) == 1) {
                        val cp = tok.codePointAt(0)
                        map.putIfAbsent(cp, idx)
                    }
                }
            }
            if (padId < 0 || unkId < 0 || clsId < 0 || sepId < 0) return null
            return NeuralRerankTokenizer(map, padId, unkId, clsId, sepId)
        }
    }
}
