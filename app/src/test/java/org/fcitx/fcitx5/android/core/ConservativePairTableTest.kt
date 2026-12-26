/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.fcitx.fcitx5.android.core.ConservativePairReranker.CandidateItem
import org.fcitx.fcitx5.android.core.ConservativePairReranker.Snapshot
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ConservativePairTableTest {
    private fun loadBundledTable(): ConservativePairTable {
        val candidates = listOf(
            File("src/main/assets/${ConservativePairTable.ASSET_PATH}"),
            File("app/src/main/assets/${ConservativePairTable.ASSET_PATH}"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Missing bundled table ${ConservativePairTable.ASSET_PATH}")
        return requireNotNull(ConservativePairTable.parse(file.readBytes())) {
            "Bundled LCP1 table failed to parse"
        }
    }

    @Test
    fun parsesBundledBinaryTableAndMatchesKnownPairs() {
        val table = loadBundledTable()
        assertEquals(2, table.minCount)
        assertTrue(table.contextCount > 15_000)
        assertTrue(table.pairCount > 40_000)

        assertTrue(table.lookup("不动产", "登记") >= 2)
        assertTrue(table.lookup("二十一", "世纪") >= 2)
        assertTrue(table.lookup("周边", "景点") >= 2)
        assertTrue(table.lookup("老字号", "餐馆") >= 2)
        assertEquals(0, table.lookup("绝不存在的前文", "登记"))
    }

    @Test
    fun shadowRerankAndTopKPermutationEnforceSameLengthAndStrictEvidence() {
        val table = loadBundledTable()
        val snap = Snapshot(
            generation = 1L, revision = 2L, candidateVersion = 3L, schema = "lince",
            permissionAllowed = true, permissionRevision = 4L, context = "地址",
            candidates = listOf(
                CandidateItem("在那里", 0),
                CandidateItem("在哪里", 1),
                CandidateItem("在哪", 2),
            ),
        )
        val proposal = ConservativePairReranker.shadowRerank(snap, table)
        assertTrue(proposal.applied)
        assertEquals(listOf("在哪里", "在那里", "在哪"), proposal.displayOrder.map { it.text })
        assertEquals(listOf(1, 0, 2), proposal.displayOrder.map { it.nativeIndex })

        val perm = ConservativePairReranker.computeTopKPermutation(
            "地址", arrayOf("在那里", "在哪里", "在哪"), table,
        )
        assertArrayEquals(intArrayOf(1, 0, 2), perm)

        // Shorter prefix candidate must not jump over longer Top-1.
        assertNull(
            ConservativePairReranker.computeTopKPermutation(
                "总部", arrayOf("在哪里呢", "在哪里"), table,
            )
        )
        // Denied permission always returns unchanged order.
        val denied = ConservativePairReranker.shadowRerank(snap.copy(permissionAllowed = false), table)
        assertFalse(denied.applied)
        assertEquals("permission-denied", denied.reason)
    }

    @Test
    fun parseRejectsCorruptHeaderAndTruncation() {
        val valid = loadBundledTable()
        assertNotNull(valid)
        val file = listOf(
            File("src/main/assets/${ConservativePairTable.ASSET_PATH}"),
            File("app/src/main/assets/${ConservativePairTable.ASSET_PATH}"),
        ).first { it.isFile }
        val bytes = file.readBytes()
        assertNull(ConservativePairTable.parse(bytes.copyOf(10)))
        assertNull(ConservativePairTable.parse(bytes.copyOf(bytes.size - 1)))
        val badMagic = bytes.copyOf()
        badMagic[0] = 'X'.code.toByte()
        assertNull(ConservativePairTable.parse(badMagic))
        val badVersion = bytes.copyOf()
        badVersion[4] = 99
        assertNull(ConservativePairTable.parse(badVersion))
    }

    @Test
    fun loadFromStreamWorksWithDirectBufferAndFallback() {
        val file = listOf(
            File("src/main/assets/${ConservativePairTable.ASSET_PATH}"),
            File("app/src/main/assets/${ConservativePairTable.ASSET_PATH}"),
        ).first { it.isFile }
        val bytes = file.readBytes()

        // Exact available() -> off-heap direct ByteBuffer fast path.
        val directTable = requireNotNull(ConservativePairTable.loadFromStream(ByteArrayInputStream(bytes)))
        assertTrue(directTable.lookup("不动产", "登记") >= 2)
        assertTrue(directTable.lookup("老字号", "餐馆") >= 2)
        assertEquals(0, directTable.lookup("绝不存在的前文", "登记"))

        // Under-reported available() -> clean merge fallback.
        val lyingStream = object : FilterInputStream(ByteArrayInputStream(bytes)) {
            override fun available(): Int = 32
        }
        val fallbackTable = requireNotNull(ConservativePairTable.loadFromStream(lyingStream))
        assertEquals(directTable.contextCount, fallbackTable.contextCount)
        assertTrue(fallbackTable.lookup("二十一", "世纪") >= 2)
    }

    @Test
    fun fallbackRejectsFirstMergedChunkOverLimitEvenAtEof() {
        val limit = 16 * 1024 * 1024
        val bytes = emptyTableBytes(limit + 1)
        // Keep the header valid so rejection cannot be attributed to malformed data.
        assertNotNull(ConservativePairTable.parse(bytes))
        val stream = object : FilterInputStream(ByteArrayInputStream(bytes)) {
            override fun available(): Int = limit
        }

        assertNull(ConservativePairTable.loadFromStream(stream))
    }

    @Test
    fun fallbackAcceptsFirstMergedChunkExactlyAtLimit() {
        val limit = 16 * 1024 * 1024
        val bytes = emptyTableBytes(limit)
        val stream = object : FilterInputStream(ByteArrayInputStream(bytes)) {
            override fun available(): Int = limit - 1
        }

        assertNotNull(ConservativePairTable.loadFromStream(stream))
    }

    private fun emptyTableBytes(size: Int): ByteArray = ByteArray(size).also { bytes ->
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(byteArrayOf('L'.code.toByte(), 'C'.code.toByte(), 'P'.code.toByte(), '1'.code.toByte()))
            putShort(1.toShort())
            putShort(2.toShort())
            putInt(0)
            putInt(0)
            putInt(size - 20)
        }
    }
}
