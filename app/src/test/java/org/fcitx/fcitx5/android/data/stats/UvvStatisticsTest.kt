/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.stats

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class UvvStatisticsTest {
    private val today = LocalDate.of(2026, 12, 18)
    private fun parse(vararg lines: String) = UvvStatisticsSnapshot.parse("lince-uvv-v1\n" + lines.joinToString("\n"), today)
    @Test fun sharesUvvCountsAndSpeedWithCalendarRanges() {
        val s = parse("lince\t20261218\t12\t3\t10\t20000\t80\t22000",
            "double_pinyin\t20261217\t8\t2\t8\t16000\t90\t17000",
            "lince\t20261215\t5\t1\t2\t3000\t0\t4000")!!
        assertEquals(listOf("double_pinyin", "lince"), s.schemas())
        assertEquals(20L, s.aggregate(today.minusDays(2), today).characters)
        assertEquals(25L, s.aggregate(today.minusDays(29), today).characters)
        assertEquals(12L, s.aggregate(today.minusDays(2), today, "lince").characters)
        assertEquals(30L, s.aggregate(today, today).averageCharactersPerMinute)
        assertEquals(90L, s.aggregate(today.minusDays(2), today).peak)
        assertEquals(39_000L, s.aggregate(today.minusDays(2), today).inputMilliseconds)
    }
    @Test fun noSamplesAndUnavailableAreDistinct() {
        assertEquals(emptyList<UvvDailyStats>(), UvvStatisticsSnapshot.parse("lince-uvv-v1", today)?.days)
        assertNull(parse("lince\t20261218\t1\t1\t1\t1000\t0\t1000")!!.aggregate(today, today).averageCharactersPerMinute)
        assertNull(UvvStatisticsSnapshot.parse("", today))
        assertEquals(35L, parse("lince\t20261218\t11\t1\t11\t19000\t0\t19000")!!
            .aggregate(today, today).averageCharactersPerMinute)
    }
    @Test fun rejectsCorruptionDuplicatesOutOfRangeAndUnsafeNumbers() {
        val row = "lince\t20261218\t12\t3\t10\t20000\t80\t22000"
        for (bad in listOf(row.replace("20261218", "20261301"), row.replace("20261218", "20261118"),
            row.replace("20261218", "20261219"), row.replace("\t12\t", "\t-1\t"),
            row.replace("\t12\t", "\t9007199254740992\t"), row.replace("lince", "bad/schema"),
            row + "\n" + row, row.substringBeforeLast('\t'))) {
            assertNull(bad, parse(bad))
        }
    }
    @Test fun aggregateOverflowCannotWrapToNegative() {
        val max = UvvStatisticsSnapshot.MAX_SAFE_INTEGER
        assertNull(parse("lince\t20261218\t$max\t0\t0\t0\t0\t0",
            "other\t20261218\t1\t0\t0\t0\t0\t0"))
    }
}
