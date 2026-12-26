/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import android.content.Context
import timber.log.Timber
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min

/**
 * Bounded, privacy-isolated, time-decayed personal `(context, candidate)` selection bias store
 * for Stage 3 candidate reranking.
 *
 * - Stored strictly under `noBackupFilesDir/personal-context-prefs/pairs.tsv` (excluded from
 *   Android cloud backup, Rime userdb, and WebDAV sync).
 * - Requires confirmation count >= [MIN_CONFIRM_COUNT] and decayed score >= [MIN_ACTIVE_SCORE]
 *   so a single accidental tap never hijacks Top-1.
 * - Enforces same-length guard matching [ConservativePairReranker].
 * - All disk IO runs asynchronously on a single daemon executor; owner lookups are lock-free
 *   memory reads after lazy load.
 */
internal class PersonalContextPreferenceStore(
    private val storageFile: File,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val asyncIo: Boolean = true,
) {
    data class Entry(
        val count: Int,
        val score: Double,
        val lastUpdatedMs: Long,
    )

    private val lock = Any()
    private val loaded = AtomicBoolean(false)
    private val flushScheduled = AtomicBoolean(false)
    private val data = HashMap<String, HashMap<String, Entry>>()
    private var totalEntries = 0
    private val ioExecutor by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "personal-context-prefs-io").apply { isDaemon = true }
        }
    }

    private fun ensureLoaded() {
        if (loaded.get()) return
        synchronized(lock) {
            if (loaded.get()) return
            loadLocked()
            loaded.set(true)
        }
    }

    private fun loadLocked() {
        if (!storageFile.isFile) return
        val now = clockMs()
        try {
            storageFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.forEach { raw ->
                    if (raw.isEmpty() || totalEntries >= MAX_ENTRIES) return@forEach
                    val parts = raw.split('\t')
                    if (parts.size != 5) return@forEach
                    val ctx = parts[0]
                    val cand = parts[1]
                    val count = parts[2].toIntOrNull() ?: return@forEach
                    val score = parts[3].toDoubleOrNull() ?: return@forEach
                    val ts = parts[4].toLongOrNull() ?: return@forEach
                    if (!isValidKey(ctx, cand) || count < 1 || !score.isFinite() || score <= 0.0) return@forEach
                    val decayed = decay(score, ts, now)
                    if (decayed < MIN_RETAINED_SCORE) return@forEach
                    val bucket = data.getOrPut(ctx) { HashMap() }
                    if (!bucket.containsKey(cand)) totalEntries++
                    bucket[cand] = Entry(count, min(decayed, MAX_ITEM_SCORE), now)
                }
            }
        } catch (e: Exception) {
            Timber.w("Failed to load personal context prefs: %s", e.javaClass.simpleName)
            data.clear()
            totalEntries = 0
        }
    }

    /** Record one confirmed selection of [candidate] following validated [context]. */
    fun recordSelection(context: String, candidate: String, nowMs: Long = clockMs()) {
        if (!isValidKey(context, candidate)) return
        ensureLoaded()
        synchronized(lock) {
            val existing = data[context]?.get(candidate)
            if (existing == null) {
                if (totalEntries >= MAX_ENTRIES) evictOneLocked(nowMs)
                // Acquire bucket AFTER eviction so it can never be detached from `data`.
                val bucket = data.getOrPut(context) { HashMap() }
                bucket[candidate] = Entry(count = 1, score = 1.0, lastUpdatedMs = nowMs)
                totalEntries++
            } else {
                val bucket = data.getOrPut(context) { HashMap() }
                val decayed = decay(existing.score, existing.lastUpdatedMs, nowMs)
                val nextCount = (existing.count + 1).coerceAtMost(MAX_COUNT)
                val nextScore = min(decayed + 1.0, MAX_ITEM_SCORE)
                bucket[candidate] = Entry(count = nextCount, score = nextScore, lastUpdatedMs = nowMs)
            }
        }
        scheduleFlush()
    }

    /**
     * Compute a conservative Top-K permutation based purely on personal preference evidence.
     * Returns `null` when there is no strict same-length evidence beating Top-1.
     */
    fun computeTopKPermutation(
        context: String?,
        candidateTexts: Array<String>,
        topK: Int = ConservativePairReranker.DEFAULT_TOP_K,
        nowMs: Long = clockMs(),
    ): IntArray? {
        if (!ConservativePairReranker.isValidContext(context) || candidateTexts.size < 2 || topK < 2) return null
        ensureLoaded()
        val windowSize = minOf(topK, candidateTexts.size)
        val top1Length = candidateTexts[0].length
        val scores = DoubleArray(windowSize)
        var best = 0.0
        synchronized(lock) {
            val bucket = data[context!!] ?: return null
            for (i in 0 until windowSize) {
                val text = candidateTexts[i]
                if (text.length != top1Length) continue
                val entry = bucket[text] ?: continue
                if (entry.count < MIN_CONFIRM_COUNT) continue
                val s = decay(entry.score, entry.lastUpdatedMs, nowMs)
                if (s >= MIN_ACTIVE_SCORE) {
                    scores[i] = s
                    if (s > best) best = s
                }
            }
        }
        if (best < MIN_ACTIVE_SCORE || best <= scores[0]) return null
        // Stable insertion sort on <=5 elements (ties preserve original Rime order).
        val order = IntArray(windowSize) { it }
        for (i in 1 until windowSize) {
            val key = order[i]
            val keyScore = scores[key]
            var j = i - 1
            while (j >= 0 && scores[order[j]] < keyScore) {
                order[j + 1] = order[j]
                j--
            }
            order[j + 1] = key
        }
        return order
    }

    fun entryCount(): Int {
        ensureLoaded()
        synchronized(lock) { return totalEntries }
    }

    fun clear() {
        synchronized(lock) {
            data.clear()
            totalEntries = 0
            loaded.set(true)
        }
        val task = Runnable {
            runCatching {
                storageFile.delete()
                File(storageFile.parentFile, "${storageFile.name}.tmp").delete()
            }
        }
        if (asyncIo) ioExecutor.execute(task) else task.run()
    }

    fun flushBlocking() {
        val snapshot = snapshotLines()
        writeSnapshot(snapshot)
    }

    private fun scheduleFlush() {
        if (!asyncIo) {
            writeSnapshot(snapshotLines())
            return
        }
        if (!flushScheduled.compareAndSet(false, true)) return
        ioExecutor.execute {
            try {
                flushScheduled.set(false)
                writeSnapshot(snapshotLines())
            } catch (e: Exception) {
                Timber.w("Failed to flush personal context prefs: %s", e.javaClass.simpleName)
            }
        }
    }

    private fun snapshotLines(): List<String> {
        val now = clockMs()
        val lines = ArrayList<String>()
        synchronized(lock) {
            val ctxIt = data.entries.iterator()
            while (ctxIt.hasNext()) {
                val (ctx, bucket) = ctxIt.next()
                val candIt = bucket.entries.iterator()
                while (candIt.hasNext()) {
                    val (cand, entry) = candIt.next()
                    val decayed = decay(entry.score, entry.lastUpdatedMs, now)
                    if (decayed < MIN_RETAINED_SCORE) {
                        candIt.remove()
                        totalEntries--
                    } else {
                        lines.add("$ctx\t$cand\t${entry.count}\t$decayed\t$now")
                    }
                }
                if (bucket.isEmpty()) ctxIt.remove()
            }
        }
        return lines
    }

    private fun writeSnapshot(lines: List<String>) {
        val parent = storageFile.parentFile ?: return
        if (lines.isEmpty()) {
            runCatching {
                storageFile.delete()
                File(parent, "${storageFile.name}.tmp").delete()
            }
            return
        }
        parent.mkdirs()
        val tmp = File(parent, "${storageFile.name}.tmp")
        tmp.bufferedWriter(Charsets.UTF_8).use { writer ->
            for (line in lines) {
                writer.write(line)
                writer.newLine()
            }
        }
        if (!tmp.renameTo(storageFile)) {
            Timber.w("Failed to atomically replace personal context prefs file")
            runCatching { tmp.delete() }
        }
    }

    private fun evictOneLocked(nowMs: Long) {
        var worstCtx: String? = null
        var worstCand: String? = null
        var worstScore = Double.POSITIVE_INFINITY
        var worstTs = Long.MAX_VALUE
        for ((ctx, bucket) in data) {
            for ((cand, entry) in bucket) {
                val s = decay(entry.score, entry.lastUpdatedMs, nowMs)
                if (s < worstScore || (s == worstScore && entry.lastUpdatedMs < worstTs)) {
                    worstScore = s
                    worstTs = entry.lastUpdatedMs
                    worstCtx = ctx
                    worstCand = cand
                }
            }
        }
        if (worstCtx != null && worstCand != null) {
            val bucket = data[worstCtx]
            if (bucket != null && bucket.remove(worstCand) != null) {
                totalEntries--
                if (bucket.isEmpty()) data.remove(worstCtx)
            }
        }
    }

    companion object {
        const val DIR_NAME = "personal-context-prefs"
        const val FILE_NAME = "pairs.tsv"
        const val MAX_ENTRIES = 2_000
        const val HALF_LIFE_MS = 30L * 24 * 60 * 60 * 1000
        const val MIN_RETAINED_SCORE = 0.25
        const val MAX_ITEM_SCORE = 12.0
        const val MIN_CONFIRM_COUNT = 2
        const val MIN_ACTIVE_SCORE = 1.5
        private const val MAX_CANDIDATE_LEN = 16
        private const val MAX_COUNT = 1_000_000
        private val DECAY_LAMBDA = ln(2.0) / HALF_LIFE_MS.toDouble()

        @Volatile
        private var instance: PersonalContextPreferenceStore? = null

        fun get(context: Context): PersonalContextPreferenceStore {
            instance?.let { return it }
            return synchronized(this) {
                instance ?: PersonalContextPreferenceStore(
                    File(File(context.applicationContext.noBackupFilesDir, DIR_NAME), FILE_NAME)
                ).also { instance = it }
            }
        }

        internal fun decay(score: Double, lastUpdatedMs: Long, nowMs: Long): Double {
            val dt = (nowMs - lastUpdatedMs).coerceAtLeast(0L)
            if (dt == 0L) return score
            return score * exp(-DECAY_LAMBDA * dt.toDouble())
        }

        internal fun isValidKey(context: String, candidate: String): Boolean {
            if (!ConservativePairReranker.isValidContext(context)) return false
            if (candidate.isEmpty() || candidate.length > MAX_CANDIDATE_LEN) return false
            for (ch in candidate) {
                if (ch == '\t' || ch == '\n' || ch == '\r') return false
            }
            return true
        }
    }
}
