/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NeuralRerankTest {

    @Test
    fun catalogDefinesExplicitLicensesAndVerifiedReleaseUrls() {
        assertEquals(2, NeuralRerankModelCatalog.ALL.size)
        assertEquals(
            setOf("bge-small-zh-v15", "minirbt-h256"),
            NeuralRerankModelCatalog.ALL.map { it.id }.toSet(),
        )
        for (spec in NeuralRerankModelCatalog.ALL) {
            assertTrue(spec.license in setOf("MIT", "Apache-2.0"))
            assertEquals(64, spec.zipSha256.length)
            assertEquals(64, spec.modelSha256.length)
            assertEquals(64, spec.vocabSha256.length)
            assertEquals(
                "https://github.com/LIPiston/chinese-ime-tiny-rerank/releases/download/v1.0.0/${spec.zipFileName}",
                spec.downloadUrl,
            )
        }
    }

    @Test
    fun tokenizerEncodesBertCrossEncoderLayoutAccurately() {
        val vocab = listOf(
            "[PAD]", "[UNK]", "[CLS]", "[SEP]", "[MASK]",
            "a", "b", "他", "的", "处", "女", "作", "座",
            "0", "1", "2", "3", "4", "5", "6",
        )
        val tok = NeuralRerankTokenizer.load(vocab)
        assertNotNull(tok)
        val batch = tok!!.encodeBatch("他的", listOf("处女作", "处女座"))
        assertEquals(2, batch.batchSize)
        assertEquals(8, batch.seqLen) // [CLS] 他 的 [SEP] 处 女 作 [SEP]
        assertArrayEquals(
            longArrayOf(2, 7, 8, 3, 9, 10, 11, 3),
            batch.inputIds.sliceArray(0 until 8),
        )
        assertArrayEquals(
            longArrayOf(2, 7, 8, 3, 9, 10, 12, 3),
            batch.inputIds.sliceArray(8 until 16),
        )
        assertArrayEquals(
            longArrayOf(0, 0, 0, 0, 1, 1, 1, 1),
            batch.tokenTypeIds.sliceArray(0 until 8),
        )
        assertArrayEquals(
            longArrayOf(1, 1, 1, 1, 1, 1, 1, 1),
            batch.attentionMask.sliceArray(0 until 8),
        )
    }

    @Test
    fun tokenizerTruncatesContextAndLowercasesAscii() {
        val vocab = (listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]", "[MASK]") + ('a'..'z').map { it.toString() })
        val tok = NeuralRerankTokenizer.load(vocab)!!
        val longCtx = "abcdefghij" + "klmnopqrstuvwxyz" // 26 chars -> last 16 = klmnopqrstuvwxyz
        val ids = tok.encodeChars("AB" + longCtx.uppercase(), takeLast = NeuralRerankTokenizer.MAX_CONTEXT_TOKENS)
        assertEquals(16, ids.size)
        // 'k' is index 5 + 10 = 15, 'z' is 5 + 25 = 30
        assertEquals(15L, ids.first())
        assertEquals(30L, ids.last())
    }

    @Test
    fun modelStoreRejectsTamperedOrUnknownBundleZip() {
        val tmp = Files.createTempDirectory("neural-rerank-test").toFile()
        try {
            val store = NeuralRerankModelStore(tmp)
            val baos = ByteArrayOutputStream()
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("../evil.onnx"))
                zos.write("bad".toByteArray())
                zos.closeEntry()
            }
            val res = store.importBundleZip(ByteArrayInputStream(baos.toByteArray()))
            assertTrue(res is NeuralRerankModelStore.InstallResult.Failure)
            assertFalse(store.isInstalled(NeuralRerankModelCatalog.DEFAULT_MODEL_ID))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun modelStoreRefusesBlankOrInsecureDownloadUrl() {
        val tmp = Files.createTempDirectory("neural-rerank-dl-test").toFile()
        try {
            val store = NeuralRerankModelStore(tmp)
            val blankSpec = NeuralRerankModelCatalog.BGE_SMALL_ZH.copy(downloadUrl = "")
            val blankRes = store.downloadModel(blankSpec)
            assertTrue(blankRes is NeuralRerankModelStore.InstallResult.Failure)
            val httpSpec = NeuralRerankModelCatalog.BGE_SMALL_ZH.copy(downloadUrl = "http://example.com/m.zip")
            val httpRes = store.downloadModel(httpSpec)
            assertTrue(httpRes is NeuralRerankModelStore.InstallResult.Failure)
        } finally {
            tmp.deleteRecursively()
        }
    }
}
