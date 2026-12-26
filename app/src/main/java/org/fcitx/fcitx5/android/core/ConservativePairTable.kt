/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Immutable, zero-HashMap reader for the compact binary `LCP1` exact pair count table.
 *
 * Layout (little-endian):
 * - Header (20 bytes): magic "LCP1", version u16=1, minCount u16,
 *   contextCount u32, pairCount u32, stringPoolBytes u32.
 * - Context table (contextCount * 12 bytes, strictly sorted by raw UTF-8 unsigned):
 *   strOffset u32, strLen u16, entryCount u16, firstEntryIndex u32.
 * - Pair table (pairCount * 8 bytes, sorted within each context by raw UTF-8 unsigned):
 *   strOffset u32, strLen u16, count u16.
 * - String pool (stringPoolBytes): deduplicated UTF-8 slices.
 */
internal class ConservativePairTable private constructor(
    private val buf: ByteBuffer,
    val minCount: Int,
    val contextCount: Int,
    val pairCount: Int,
    private val ctxTableOffset: Int,
    private val pairTableOffset: Int,
    private val poolOffset: Int,
    private val poolBytes: Int,
) {

    fun containsContext(context: String): Boolean = findContextIndex(context) >= 0

    fun lookup(context: String, candidate: String): Int {
        val ctxIdx = findContextIndex(context)
        if (ctxIdx < 0) return 0
        return lookupInContext(ctxIdx, candidate)
    }

    /** Zero-allocation binary search comparing a Java String directly against UTF-8 pool bytes. */
    fun findContextIndex(context: String): Int {
        var lo = 0
        var hi = contextCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val recOff = ctxTableOffset + mid * CONTEXT_RECORD_BYTES
            val sOff = buf.getInt(recOff)
            val sLen = buf.getShort(recOff + 4).toInt() and 0xffff
            val cmp = comparePoolSliceWithString(sOff, sLen, context)
            when {
                cmp < 0 -> lo = mid + 1
                cmp > 0 -> hi = mid - 1
                else -> return mid
            }
        }
        return -1
    }

    /** Zero-allocation lookup of a candidate String inside a previously located context index. */
    fun lookupInContext(ctxIdx: Int, candidate: String): Int {
        if (ctxIdx < 0 || ctxIdx >= contextCount) return 0
        val recOff = ctxTableOffset + ctxIdx * CONTEXT_RECORD_BYTES
        val entryCount = buf.getShort(recOff + 6).toInt() and 0xffff
        val firstEntry = buf.getInt(recOff + 8)
        var lo = 0
        var hi = entryCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val pOff = pairTableOffset + (firstEntry + mid) * PAIR_RECORD_BYTES
            val sOff = buf.getInt(pOff)
            val sLen = buf.getShort(pOff + 4).toInt() and 0xffff
            val cmp = comparePoolSliceWithString(sOff, sLen, candidate)
            when {
                cmp < 0 -> lo = mid + 1
                cmp > 0 -> hi = mid - 1
                else -> return buf.getShort(pOff + 6).toInt() and 0xffff
            }
        }
        return 0
    }

    /**
     * Compares `data[poolOffset + poolSliceOffset .. +poolSliceLen)` directly against
     * `target` encoded as UTF-8 bytes without allocating a ByteArray.
     */
    private fun comparePoolSliceWithString(poolSliceOffset: Int, poolSliceLen: Int, target: String): Int {
        var pos = poolOffset + poolSliceOffset
        val end = pos + poolSliceLen
        val strLen = target.length
        var i = 0
        while (i < strLen) {
            val c = target[i++].code
            when {
                c < 0x80 -> {
                    if (pos >= end) return -1
                    val a = buf.get(pos++).toInt() and 0xff
                    if (a != c) return a - c
                }
                c < 0x800 -> {
                    if (pos >= end) return -1
                    val b0 = 0xc0 or (c ushr 6)
                    val a0 = buf.get(pos++).toInt() and 0xff
                    if (a0 != b0) return a0 - b0
                    if (pos >= end) return -1
                    val b1 = 0x80 or (c and 0x3f)
                    val a1 = buf.get(pos++).toInt() and 0xff
                    if (a1 != b1) return a1 - b1
                }
                c in 0xd800..0xdbff && i < strLen && target[i].code in 0xdc00..0xdfff -> {
                    val low = target[i++].code
                    val cp = 0x10000 + (((c - 0xd800) shl 10) or (low - 0xdc00))
                    val b0 = 0xf0 or (cp ushr 18)
                    val b1 = 0x80 or ((cp ushr 12) and 0x3f)
                    val b2 = 0x80 or ((cp ushr 6) and 0x3f)
                    val b3 = 0x80 or (cp and 0x3f)
                    if (pos >= end) return -1
                    val a0 = buf.get(pos++).toInt() and 0xff
                    if (a0 != b0) return a0 - b0
                    if (pos >= end) return -1
                    val a1 = buf.get(pos++).toInt() and 0xff
                    if (a1 != b1) return a1 - b1
                    if (pos >= end) return -1
                    val a2 = buf.get(pos++).toInt() and 0xff
                    if (a2 != b2) return a2 - b2
                    if (pos >= end) return -1
                    val a3 = buf.get(pos++).toInt() and 0xff
                    if (a3 != b3) return a3 - b3
                }
                else -> {
                    // BMP 3-byte UTF-8 (covers all common CJK unified ideographs U+4E00..U+9FFF)
                    val b0 = 0xe0 or (c ushr 12)
                    val b1 = 0x80 or ((c ushr 6) and 0x3f)
                    val b2 = 0x80 or (c and 0x3f)
                    if (pos >= end) return -1
                    val a0 = buf.get(pos++).toInt() and 0xff
                    if (a0 != b0) return a0 - b0
                    if (pos >= end) return -1
                    val a1 = buf.get(pos++).toInt() and 0xff
                    if (a1 != b1) return a1 - b1
                    if (pos >= end) return -1
                    val a2 = buf.get(pos++).toInt() and 0xff
                    if (a2 != b2) return a2 - b2
                }
            }
        }
        return if (pos < end) 1 else 0
    }

    companion object {
        const val ASSET_PATH = "candidate-rerank/lince-context-pairs.bin"
        private const val HEADER_BYTES = 20
        private const val CONTEXT_RECORD_BYTES = 12
        private const val PAIR_RECORD_BYTES = 8
        private const val SUPPORTED_VERSION = 1
        private const val MAX_DIRECT_ALLOC_BYTES = 16 * 1024 * 1024
        private const val STREAM_CHUNK_BYTES = 16 * 1024

        /**
         * Loads an `LCP1` table directly into an off-heap direct ByteBuffer when the stream
         * reports a trustworthy size (such as Android `AssetInputStream.available()`), avoiding
         * `readBytes()` buffer doubling and keeping the table off the ART Java heap to prevent
         * triggering a GC on first use.
         */
        fun loadFromStream(input: InputStream): ConservativePairTable? {
            val hint = runCatching { input.available() }.getOrDefault(0)
            if (hint in HEADER_BYTES..MAX_DIRECT_ALLOC_BYTES) {
                val direct = ByteBuffer.allocateDirect(hint)
                val chunk = ByteArray(STREAM_CHUNK_BYTES)
                var total = 0
                while (true) {
                    val remaining = hint - total
                    val want = if (remaining > 0) minOf(chunk.size, remaining) else chunk.size
                    val n = input.read(chunk, 0, want)
                    if (n < 0) break
                    if (n == 0) continue
                    if (total + n > hint) {
                        val merged = readBoundedFallback(direct, total, chunk, n, input) ?: return null
                        return parse(merged)
                    }
                    direct.put(chunk, 0, n)
                    total += n
                }
                direct.flip()
                return parse(direct)
            }
            val bytes = readBoundedStream(input) ?: return null
            return parse(bytes)
        }

        private fun readBoundedFallback(
            direct: ByteBuffer,
            directBytes: Int,
            chunk: ByteArray,
            chunkBytes: Int,
            input: InputStream,
        ): ByteArray? {
            if (directBytes.toLong() + chunkBytes.toLong() > MAX_DIRECT_ALLOC_BYTES.toLong()) return null
            val out = java.io.ByteArrayOutputStream(minOf(MAX_DIRECT_ALLOC_BYTES, directBytes + chunkBytes + STREAM_CHUNK_BYTES))
            val tmp = ByteArray(minOf(directBytes, STREAM_CHUNK_BYTES))
            direct.flip()
            var copied = 0
            while (copied < directBytes) {
                val len = minOf(tmp.size, directBytes - copied)
                direct.get(tmp, 0, len)
                out.write(tmp, 0, len)
                copied += len
            }
            out.write(chunk, 0, chunkBytes)
            val buf = ByteArray(STREAM_CHUNK_BYTES)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > MAX_DIRECT_ALLOC_BYTES) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun readBoundedStream(input: InputStream): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(STREAM_CHUNK_BYTES)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() + n > MAX_DIRECT_ALLOC_BYTES) return null
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        fun parse(bytes: ByteArray): ConservativePairTable? = parse(ByteBuffer.wrap(bytes))

        fun parse(rawBuffer: ByteBuffer): ConservativePairTable? {
            val size = rawBuffer.remaining()
            if (size < HEADER_BYTES) return null
            val buf = rawBuffer.slice().order(ByteOrder.LITTLE_ENDIAN)
            if (buf.get(0) != 'L'.code.toByte() ||
                buf.get(1) != 'C'.code.toByte() ||
                buf.get(2) != 'P'.code.toByte() ||
                buf.get(3) != '1'.code.toByte()
            ) return null

            val version = buf.getShort(4).toInt() and 0xffff
            val minCount = buf.getShort(6).toInt() and 0xffff
            val ctxCountLong = buf.getInt(8).toLong() and 0xffffffffL
            val pairCountLong = buf.getInt(12).toLong() and 0xffffffffL
            val poolBytesLong = buf.getInt(16).toLong() and 0xffffffffL
            if (version != SUPPORTED_VERSION || minCount <= 0) return null

            val ctxTableOffset = HEADER_BYTES.toLong()
            val pairTableOffset = ctxTableOffset + ctxCountLong * CONTEXT_RECORD_BYTES
            val poolOffset = pairTableOffset + pairCountLong * PAIR_RECORD_BYTES
            val totalExpected = poolOffset + poolBytesLong
            if (totalExpected != size.toLong()) return null

            val ctxCount = ctxCountLong.toInt()
            val pairCount = pairCountLong.toInt()
            val poolBytes = poolBytesLong.toInt()

            // Validate record bounds once on load so runtime lookup stays allocation-free and safe.
            var i = 0
            while (i < ctxCount) {
                val recOff = ctxTableOffset.toInt() + i * CONTEXT_RECORD_BYTES
                val sOff = buf.getInt(recOff).toLong() and 0xffffffffL
                val sLen = buf.getShort(recOff + 4).toInt() and 0xffff
                val eCnt = buf.getShort(recOff + 6).toInt() and 0xffff
                val first = buf.getInt(recOff + 8).toLong() and 0xffffffffL
                if (sOff + sLen > poolBytesLong || first + eCnt > pairCountLong) return null
                i++
            }
            var j = 0
            while (j < pairCount) {
                val pOff = pairTableOffset.toInt() + j * PAIR_RECORD_BYTES
                val sOff = buf.getInt(pOff).toLong() and 0xffffffffL
                val sLen = buf.getShort(pOff + 4).toInt() and 0xffff
                if (sOff + sLen > poolBytesLong) return null
                j++
            }

            return ConservativePairTable(
                buf = buf,
                minCount = minCount,
                contextCount = ctxCount,
                pairCount = pairCount,
                ctxTableOffset = ctxTableOffset.toInt(),
                pairTableOffset = pairTableOffset.toInt(),
                poolOffset = poolOffset.toInt(),
                poolBytes = poolBytes,
            )
        }
    }
}
