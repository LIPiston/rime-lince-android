/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Lazy, single-thread on-device ONNX Runtime neural reranker for Top-5 same-length candidates.
 *
 * Strictly stateless per query and isolated from the `DirectRimeBackend` owner thread:
 * - Holds no live binding, native snapshot, input gate, or editor context.
 * - Never blocks key processing; stale requests are superseded via monotonic request token.
 * - Never logs context or candidate text.
 */
internal class NeuralContextReranker(
    private val store: NeuralRerankModelStore,
) {
    data class Request(
        val token: Long,
        val modelId: String,
        val generation: Long,
        val candidateVersion: Long,
        val page: Int,
        val schema: String,
        val permissionRevision: Long,
        val context: String,
        val candidates: Array<String>,
        val margin: Float,
    )

    data class Result(
        val request: Request,
        val permutation: IntArray?,
    )

    private class LoadedEngine(
        val modelId: String,
        val spec: NeuralRerankModelCatalog.ModelSpec,
        val env: OrtEnvironment,
        val session: OrtSession,
        val tokenizer: NeuralRerankTokenizer,
    ) {
        fun close() {
            runCatching { session.close() }
        }
    }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "lince-neural-rerank").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val latestToken = AtomicLong(0L)
    @Volatile
    private var loaded: LoadedEngine? = null
    @Volatile
    private var disabledForProcess = false

    fun cancelPending() {
        latestToken.incrementAndGet()
    }

    fun submit(
        modelId: String,
        generation: Long,
        candidateVersion: Long,
        page: Int,
        schema: String,
        permissionRevision: Long,
        context: String,
        candidates: Array<String>,
        onComplete: (Result) -> Unit,
    ) {
        if (disabledForProcess || !isRuntimeSupported() ||
            !ConservativePairReranker.isValidContext(context) || candidates.size < 2
        ) return
        val spec = NeuralRerankModelCatalog.byId(modelId)
        val token = latestToken.incrementAndGet()
        val req = Request(
            token = token,
            modelId = spec.id,
            generation = generation,
            candidateVersion = candidateVersion,
            page = page,
            schema = schema,
            permissionRevision = permissionRevision,
            context = context,
            candidates = candidates,
            margin = spec.defaultMargin,
        )
        executor.execute {
            if (disabledForProcess || latestToken.get() != token) return@execute
            val perm = try {
                computePermutation(req)
            } catch (e: LinkageError) {
                Timber.e(e, "Neural rerank runtime linkage error; disabling for this process")
                disabledForProcess = true
                unloadInternal()
                null
            } catch (e: Exception) {
                Timber.w("Neural rerank failed: %s", e.javaClass.simpleName)
                null
            } catch (e: OutOfMemoryError) {
                Timber.w("Neural rerank OOM; disabling for this process")
                disabledForProcess = true
                unloadInternal()
                null
            }
            if (latestToken.get() != token) return@execute
            onComplete(Result(req, perm))
        }
    }

    fun unload() {
        latestToken.incrementAndGet()
        executor.execute { unloadInternal() }
    }

    private fun unloadInternal() {
        val prev = loaded
        loaded = null
        prev?.close()
    }

    private fun ensureLoaded(modelId: String): LoadedEngine? {
        val current = loaded
        if (current != null && current.modelId == modelId) {
            if (store.isInstalled(modelId)) return current
            unloadInternal()
            return null
        }
        unloadInternal()
        val installed = store.installed(modelId) ?: return null
        val tokenizer = NeuralRerankTokenizer.load(installed.vocabFile) ?: return null
        val env = OrtEnvironment.getEnvironment()
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(installed.spec.recommendedThreads)
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        }
        val session = try {
            env.createSession(installed.modelFile.absolutePath, opts)
        } catch (e: Exception) {
            Timber.w("Failed to open ONNX session: %s", e.javaClass.simpleName)
            runCatching { opts.close() }
            return null
        }
        runCatching { opts.close() }
        return LoadedEngine(modelId, installed.spec, env, session, tokenizer).also { loaded = it }
    }

    private fun computePermutation(req: Request): IntArray? {
        val engine = ensureLoaded(req.modelId) ?: return null
        val windowSize = minOf(ConservativePairReranker.DEFAULT_TOP_K, req.candidates.size)
        if (windowSize < 2) return null
        val top1Len = req.candidates[0].length
        // Same-length guard: only score candidates matching Top-1 character length.
        val eligibleSlots = ArrayList<Int>(windowSize)
        val eligibleTexts = ArrayList<String>(windowSize)
        for (i in 0 until windowSize) {
            if (req.candidates[i].length == top1Len) {
                eligibleSlots.add(i)
                eligibleTexts.add(req.candidates[i])
            }
        }
        if (eligibleTexts.size < 2) return null

        val batch = engine.tokenizer.encodeBatch(req.context, eligibleTexts)
        val shape = longArrayOf(batch.batchSize.toLong(), batch.seqLen.toLong())
        fun toDirectLongBuffer(values: LongArray): LongBuffer =
            ByteBuffer.allocateDirect(values.size * Long.SIZE_BYTES)
                .order(ByteOrder.nativeOrder())
                .asLongBuffer()
                .apply {
                    put(values)
                    rewind()
                }
        val scores = OnnxTensor.createTensor(engine.env, toDirectLongBuffer(batch.inputIds), shape).use { inp ->
            OnnxTensor.createTensor(engine.env, toDirectLongBuffer(batch.attentionMask), shape).use { msk ->
                OnnxTensor.createTensor(engine.env, toDirectLongBuffer(batch.tokenTypeIds), shape).use { tt ->
                    engine.session.run(
                        mapOf(
                            "input_ids" to inp,
                            "attention_mask" to msk,
                            "token_type_ids" to tt,
                        )
                    ).use { out ->
                        when (val raw = out[0].value) {
                            is FloatArray -> raw
                            is Array<*> -> FloatArray(batch.batchSize) { (raw[it] as Number).toFloat() }
                            else -> return null
                        }
                    }
                }
            }
        }
        if (scores.size != eligibleTexts.size) return null
        for (s in scores) {
            if (!s.isFinite()) return null
        }
        val bestScore = scores.maxOrNull() ?: return null
        if (bestScore - scores[0] < req.margin) return null

        // Build full Top-K permutation preserving ineligible slots and stable tie order.
        val orderedEligible = eligibleSlots.indices.sortedWith(
            compareByDescending<Int> { scores[it] }.thenBy { it }
        )
        val result = IntArray(windowSize) { it }
        for (k in eligibleSlots.indices) {
            result[eligibleSlots[k]] = eligibleSlots[orderedEligible[k]]
        }
        // Only emit permutation if it actually changes the order.
        return if (result.indices.any { result[it] != it }) result else null
    }

    companion object {
        fun isRuntimeSupported(): Boolean = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N

        @Volatile
        private var instance: NeuralContextReranker? = null

        fun get(context: android.content.Context): NeuralContextReranker =
            instance ?: synchronized(this) {
                instance ?: NeuralContextReranker(NeuralRerankModelStore.get(context)).also {
                    instance = it
                }
            }
    }
}
