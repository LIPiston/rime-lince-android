/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * End-to-end on-device test verifying real `NeuralRerankModelStore` SHA-256 import,
 * `NeuralRerankTokenizer`, and live `onnxruntime-android` inference inside the IME process.
 *
 * Push a verified bundle zip to `cache/neural-rerank-test/<zipFileName>` before running.
 */
@RunWith(AndroidJUnit4::class)
class NeuralRerankDeviceTest {

    private fun runBlockingSubmit(
        reranker: NeuralContextReranker,
        modelId: String,
        context: String,
        candidates: Array<String>,
    ): IntArray? {
        val latch = CountDownLatch(1)
        val out = AtomicReference<NeuralContextReranker.Result?>(null)
        reranker.submit(
            modelId = modelId,
            generation = 1L,
            candidateVersion = 1L,
            page = 0,
            schema = "lince",
            permissionRevision = 1L,
            context = context,
            candidates = candidates,
        ) { res ->
            out.set(res)
            latch.countDown()
        }
        assertTrue("Neural reranker timed out for $modelId", latch.await(15, TimeUnit.SECONDS))
        return out.get()?.permutation
    }

    @Test
    fun importsAndRunsRealOnnxBundlesEndToEnd() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val cacheDir = File(context.cacheDir, "neural-rerank-test")
        val tmpRoot = File(context.noBackupFilesDir, "neural-rerank-device-test-${System.nanoTime()}")
        val store = NeuralRerankModelStore(tmpRoot)
        val reranker = NeuralContextReranker(store)
        try {
            var tested = 0
            for (spec in NeuralRerankModelCatalog.ALL) {
                val zip = File(cacheDir, spec.zipFileName)
                if (!zip.isFile) continue
                tested++

                val res = zip.inputStream().use { store.importBundleZip(it, expectedModelId = spec.id) }
                assertTrue("Import failed for ${spec.id}: $res", res is NeuralRerankModelStore.InstallResult.Success)
                assertTrue(store.isInstalled(spec.id))

                // Real unambiguous homophone disambiguation checks (both models exceed margin 2.0)
                val perm1 = runBlockingSubmit(reranker, spec.id, "制作成本", arrayOf("高大", "高达"))
                assertNotNull("Expected reorder for 制作成本|高大/高达 on ${spec.id}", perm1)
                assertEquals("高达", arrayOf("高大", "高达")[perm1!![0]])

                val perm2 = runBlockingSubmit(reranker, spec.id, "年轻", arrayOf("跑着", "跑者"))
                assertNotNull("Expected reorder for 年轻|跑着/跑者 on ${spec.id}", perm2)
                assertEquals("跑者", arrayOf("跑着", "跑者")[perm2!![0]])

                // Same-length guard: shorter candidate must never jump over longer Top-1
                val permShort = runBlockingSubmit(reranker, spec.id, "他在", arrayOf("在哪里", "在哪"))
                assertNull("Same-length guard violated on ${spec.id}", permShort)

                // Invalid context must be rejected synchronously without invoking ONNX or callback
                var invalidCalled = false
                reranker.submit(spec.id, 1L, 1L, 0, "lince", 1L, "hello", arrayOf("高大", "高达")) {
                    invalidCalled = true
                }
                assertTrue("Invalid context must not invoke callback on ${spec.id}", !invalidCalled)
            }
            assertTrue("Expected at least one pushed model bundle in $cacheDir", tested > 0)
        } finally {
            reranker.unload()
            tmpRoot.deleteRecursively()
        }
    }
}
