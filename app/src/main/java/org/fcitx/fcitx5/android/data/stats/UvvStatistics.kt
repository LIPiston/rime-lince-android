/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.stats

import java.time.LocalDate

data class UvvDailyStats(
    val schema: String,
    val day: LocalDate,
    val characters: Long,
    val commits: Long,
    val speedCharacters: Long,
    val milliseconds: Long,
    val peak: Long,
    val inputMilliseconds: Long
)

data class UvvAggregate(
    val characters: Long = 0,
    val commits: Long = 0,
    val speedCharacters: Long = 0,
    val milliseconds: Long = 0,
    val peak: Long = 0,
    val inputMilliseconds: Long = 0
) {
    val averageCharactersPerMinute: Long?
        get() = if (milliseconds >= 15_000) (speedCharacters * 60_000.0 / milliseconds + 0.5).toLong() else null

    operator fun plus(day: UvvDailyStats) = UvvAggregate(
        UvvStatisticsSnapshot.safeAdd(characters, day.characters), UvvStatisticsSnapshot.safeAdd(commits, day.commits),
        UvvStatisticsSnapshot.safeAdd(speedCharacters, day.speedCharacters), UvvStatisticsSnapshot.safeAdd(milliseconds, day.milliseconds),
        maxOf(peak, day.peak), UvvStatisticsSnapshot.safeAdd(inputMilliseconds, day.inputMilliseconds)
    )
}

data class UvvStatisticsSnapshot(val days: List<UvvDailyStats>) {
    fun aggregate(from: LocalDate, through: LocalDate, schema: String? = null): UvvAggregate =
        days.asSequence().filter { it.day in from..through && (schema == null || it.schema == schema) }
            .fold(UvvAggregate()) { total, day -> total + day }

    fun schemas(): List<String> = days.map { it.schema }.distinct().sorted()

    companion object {
        const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
        private val schemaPattern = Regex("[A-Za-z0-9_-]{1,80}")
        private val dayPattern = Regex("\\d{8}")

        fun parse(source: String, today: LocalDate = LocalDate.now()): UvvStatisticsSnapshot? {
            if (source.length > 262_144 || source != "lince-uvv-v1" && !source.startsWith("lince-uvv-v1\n")) return null
            val firstNewline = source.indexOf('\n')
            val records = if (firstNewline < 0) emptyList() else source.substring(firstNewline + 1).split('\n')
            if (records.size > 2048) return null
            val earliest = today.minusDays(29)
            val result = mutableListOf<UvvDailyStats>()
            val seen = mutableSetOf<Pair<String, LocalDate>>()
            for (line in records) {
                if (line.isEmpty()) continue
                val parts = line.split('\t')
                if (parts.size != 8 || !schemaPattern.matches(parts[0]) || !dayPattern.matches(parts[1])) return null
                val day = runCatching {
                    LocalDate.of(parts[1].substring(0, 4).toInt(), parts[1].substring(4, 6).toInt(), parts[1].substring(6, 8).toInt())
                }.getOrNull() ?: return null
                if (day !in earliest..today || !seen.add(parts[0] to day)) return null
                val n = parts.drop(2).map { it.toLongOrNull()?.takeIf { value -> value in 0..MAX_SAFE_INTEGER } ?: return null }
                result += UvvDailyStats(parts[0], day, n[0], n[1], n[2], n[3], n[4], n[5])
            }
            // Reject corrupt totals before the UI can select a wider range.
            if (runCatching { result.fold(UvvAggregate()) { total, day -> total + day } }.isFailure) return null
            return UvvStatisticsSnapshot(result.sortedWith(compareBy<UvvDailyStats> { it.day }.thenBy { it.schema }))
        }

        fun safeAdd(a: Long, b: Long): Long {
            require(a <= MAX_SAFE_INTEGER - b) { "uvv aggregate exceeds exact integer range" }
            return a + b
        }
    }
}
