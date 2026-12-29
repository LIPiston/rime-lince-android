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
 * Bounded, privacy-isolated, time-decayed personal `(context, candidate)` ordering store.
 *
 * - Stored strictly under `noBackupFilesDir/personal-context-prefs/pairs.tsv` (excluded from
 *   Android cloud backup, Rime userdb, and WebDAV sync).
 * - Separates deliberate non-first choices from routine acceptance of the current first choice.
 * - Same-code-point-length guard and a minimum score margin prevent short-word jumps and jitter.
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
    fun recordSelection(
        context: String,
        candidate: String,
        displayedRank: Int = 2,
        competingTop1: String? = null,
        nowMs: Long = clockMs(),
    ) {
        if (!isValidKey(context, candidate)) return
        if (displayedRank < 1) return
        ensureLoaded()
        synchronized(lock) {
            if (displayedRank >= 2 && competingTop1 != null && competingTop1 != candidate &&
                codePointCount(competingTop1) == codePointCount(candidate)
            ) {
                val bucket = data[context]
                val rival = bucket?.get(competingTop1)
                if (rival != null) {
                    val downweighted = decay(rival.score, rival.lastUpdatedMs, nowMs) * COMPETITOR_DECAY
                    if (downweighted < MIN_RETAINED_SCORE) {
                        bucket.remove(competingTop1)
                        totalEntries--
                        if (bucket.isEmpty()) data.remove(context)
                    } else {
                        bucket[competingTop1] = rival.copy(score = downweighted, lastUpdatedMs = nowMs)
                    }
                }
            }
            val existing = data[context]?.get(candidate)
            val weight = if (displayedRank >= 2) ACTIVE_SELECTION_WEIGHT else ROUTINE_ACCEPTANCE_WEIGHT
            if (existing == null) {
                if (totalEntries >= MAX_ENTRIES) evictOneLocked(nowMs)
                // Acquire bucket AFTER eviction so it can never be detached from `data`.
                val bucket = data.getOrPut(context) { HashMap() }
                bucket[candidate] = Entry(count = 1, score = weight, lastUpdatedMs = nowMs)
                totalEntries++
            } else {
                val bucket = data.getOrPut(context) { HashMap() }
                val decayed = decay(existing.score, existing.lastUpdatedMs, nowMs)
                val nextCount = (existing.count + 1).coerceAtMost(MAX_COUNT)
                val nextScore = min(decayed + weight, MAX_ITEM_SCORE)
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
        topK: Int = DEFAULT_TOP_K,
        nowMs: Long = clockMs(),
    ): IntArray? {
        if (!isValidContext(context) || candidateTexts.size < 2 || topK < 2) return null
        ensureLoaded()
        val windowSize = minOf(topK, candidateTexts.size)
        val top1Length = codePointCount(candidateTexts[0])
        val scores = DoubleArray(windowSize)
        var best = 0.0
        synchronized(lock) {
            val bucket = data[context!!] ?: return null
            for (i in 0 until windowSize) {
                val text = candidateTexts[i]
                if (codePointCount(text) != top1Length) continue
                val entry = bucket[text] ?: continue
                if (entry.count < MIN_CONFIRM_COUNT) continue
                val s = decay(entry.score, entry.lastUpdatedMs, nowMs)
                if (s >= MIN_ACTIVE_SCORE) {
                    scores[i] = s
                    if (s > best) best = s
                }
            }
        }
        if (best < MIN_ACTIVE_SCORE || best - scores[0] < MIN_ACTIVE_MARGIN) return null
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
        const val DEFAULT_TOP_K = 5
        const val DIR_NAME = "personal-context-prefs"
        const val FILE_NAME = "pairs.tsv"
        const val MAX_ENTRIES = 2_000
        const val HALF_LIFE_MS = 30L * 24 * 60 * 60 * 1000
        const val MIN_RETAINED_SCORE = 0.25
        const val MAX_ITEM_SCORE = 12.0
        const val MIN_CONFIRM_COUNT = 2
        const val MIN_ACTIVE_SCORE = 1.5
        const val MIN_ACTIVE_MARGIN = 0.5
        const val ACTIVE_SELECTION_WEIGHT = 1.5
        const val ROUTINE_ACCEPTANCE_WEIGHT = 0.25
        const val COMPETITOR_DECAY = 0.6
        private const val MAX_CANDIDATE_CODE_POINTS = 16
        private const val MAX_COUNT = 1_000_000
        private val COMMON_SINGLE_CHARACTER_CONTEXTS = setOf(
            '的', '了', '是', '在', '我', '你', '他', '她', '它', '就', '都', '也', '很', '和', '与',
            '把', '被', '给', '到', '有', '不', '没', '这', '那', '吗', '呢', '吧', '啊', '哦', '着', '过',
        ).map(Char::code).toSet()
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

        internal fun isValidContext(context: String?): Boolean {
            if (context.isNullOrEmpty()) return false
            val count = codePointCount(context)
            if (count !in 1..MAX_CANDIDATE_CODE_POINTS) return false
            var offset = 0
            while (offset < context.length) {
                val codePoint = context.codePointAt(offset)
                if (Character.UnicodeScript.of(codePoint) != Character.UnicodeScript.HAN) return false
                offset += Character.charCount(codePoint)
            }
            return count != 1 || context.codePointAt(0) !in COMMON_SINGLE_CHARACTER_CONTEXTS
        }

        private fun codePointCount(value: String): Int = value.codePointCount(0, value.length)

        internal fun decay(score: Double, lastUpdatedMs: Long, nowMs: Long): Double {
            val dt = (nowMs - lastUpdatedMs).coerceAtLeast(0L)
            if (dt == 0L) return score
            return score * exp(-DECAY_LAMBDA * dt.toDouble())
        }

        internal fun isValidKey(context: String, candidate: String): Boolean {
            if (!isValidContext(context)) return false
            if (candidate.isEmpty() || codePointCount(candidate) > MAX_CANDIDATE_CODE_POINTS) return false
            for (ch in candidate) {
                if (Character.isISOControl(ch)) return false
            }
            return true
        }
    }
}
