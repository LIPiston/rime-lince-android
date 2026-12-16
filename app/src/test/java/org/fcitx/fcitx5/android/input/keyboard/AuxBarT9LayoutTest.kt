/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random

/** Full-source, Android-free tests: no replacement config, allocator or JUnit stubs. */
class AuxBarT9LayoutTest {
    private val invalid = listOf<Float?>(null, Float.NaN, Float.POSITIVE_INFINITY,
        Float.NEGATIVE_INFINITY, -100f, 0f, 0.5f, 100.01f, Float.MAX_VALUE)
    private val counts = (6..18).map { it / 2f }
    private fun items(h: Int, n: Int, v: Float = 6.5f) = AuxBarT9Layout.itemHeights(h, n, v)
    private fun keys(h: Int, p: List<Float?>, rows: Int = 4, last: Float = 25f) =
        AuxBarT9Layout.functionKeyHeights(h, rows, p, last)
    private fun IntArray.total() = sumOf { it.toLong() }

    @Test fun emptyAndNegativeItemCountsStayEmpty() {
        for (n in listOf(Int.MIN_VALUE, -1, 0)) assertArrayEquals(intArrayOf(), items(400, n))
    }
    @Test fun nonPositiveViewportKeepsEveryItemAtZero() {
        for (h in listOf(Int.MIN_VALUE, -1, 0)) assertArrayEquals(IntArray(19), items(h, 19))
    }
    @Test fun everyHalfStepFromThreeToNineIsAccepted() {
        counts.forEach { v -> assertEquals(v, AuxBarConfig.normalizeTabVisibleCount(v), 0f) }
    }
    @Test fun invalidVisibleCountsUseTheStandardDefault() {
        for (v in listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertArrayEquals(items(403, 30), items(403, 30, v))
        }
    }
    @Test fun finiteVisibleCountsClampAtBothEndpoints() {
        assertArrayEquals(items(403, 30, 3f), items(403, 30, -Float.MAX_VALUE))
        assertArrayEquals(items(403, 30, 9f), items(403, 30, Float.MAX_VALUE))
    }
    @Test fun customFiniteVisibleCountsAreNotSilentlySnapped() {
        val v = 4.2f
        assertEquals(v, AuxBarConfig.normalizeTabVisibleCount(v), 0f)
        val h = items(1000, 20, v)
        assertTrue(h.all { it in 238..239 })
    }
    @Test fun integerRemaindersFillEveryWindowWithoutAnExtraItemSliver() {
        for (v in 3..9) for (height in listOf(9, 127, 401, 403, 407, Int.MAX_VALUE)) {
            val h = items(height, 40, v.toFloat())
            for (start in 0..h.size - v) {
                assertEquals("height=$height visible=$v start=$start", height.toLong(),
                    h.sliceArray(start until start + v).total())
            }
            assertTrue(h.all { it > 0 })
        }
    }
    @Test fun integerCountsDistributeRemaindersByAtMostOnePixel() {
        for (v in 3..9) for (height in 1..127) {
            val h = items(height, 30, v.toFloat())
            assertTrue(h.all { it == height / v || it == height / v + 1 })
            assertEquals(height, h.take(v).sum())
        }
    }
    @Test fun fractionalCountsExposeAnAccurateHalfRow() {
        for (v in counts.filter { it % 1f != 0f }) for (height in listOf(120, 401, 403, 407, 999)) {
            val n = v.toInt()
            val h = items(height, 40, v)
            for (start in 0..20) {
                val full = h.sliceArray(start until start + n).total()
                val half = height - full
                assertTrue("height=$height visible=$v start=$start", half > 0 && half < h[start + n])
                assertTrue(abs(half * 2 - h[start + n]) <= 1)
            }
        }
    }
    @Test fun fractionalPeriodsHaveExactDoubleViewportPixelTotals() {
        for (v in counts) for (height in listOf(1, 2, 3, 401, Int.MAX_VALUE)) {
            val period = (v * 2).toInt()
            assertEquals(height.toLong() * 2, items(height, period, v).total())
        }
    }
    @Test fun sparseListsUseFullListSizesAndLeaveTrailingSpace() {
        for (v in counts) for (n in 1 until v.toInt()) {
            val h = items(403, n, v)
            assertArrayEquals(items(403, 40, v).copyOf(n), h)
            assertTrue(h.total() < 403)
        }
    }
    @Test fun allOverflowItemsRetainTheirOriginalPositions() {
        val h = items(400, 103, 4f)
        assertEquals(103, h.size)
        assertArrayEquals(IntArray(103) { 100 }, h)
        assertTrue(h.total() > 400)
    }
    @Test fun tinyItemViewportsNeverInventExtraPixelsInOnePeriod() {
        for (height in 1..8) for (v in counts) {
            val p = (v * 2).toInt()
            val h = items(height, p * 3, v)
            assertTrue(h.all { it >= 0 })
            assertEquals(height * 2, h.take(p).sum())
        }
    }
    @Test fun maximumViewportHasNoNegativeOrOverflowedItemHeight() {
        for (v in counts) {
            val h = items(Int.MAX_VALUE, 100, v)
            assertTrue(h.all { it in 1..Int.MAX_VALUE })
            assertTrue(h.total() > Int.MAX_VALUE)
        }
    }
    @Test fun itemResizingIsStatelessAndReturnsIndependentArrays() {
        val expected = items(403, 30, 4.5f)
        items(0, 3); items(1, 40, 9f); items(800, 7, 3f)
        val actual = items(403, 30, 4.5f)
        assertNotSame(expected, actual)
        assertArrayEquals(expected, actual)
        actual[0] = -1
        assertTrue(items(403, 30, 4.5f)[0] > 0)
    }

    @Test fun emptyFunctionListAlwaysStaysEmpty() {
        for (h in listOf(Int.MIN_VALUE, -1, 0, 1, 400, Int.MAX_VALUE))
            assertArrayEquals(intArrayOf(), keys(h, emptyList()))
    }
    @Test fun nonPositiveAndOnePixelContainersKeepSameLengthZeroKeys() {
        for (h in listOf(Int.MIN_VALUE, -1, 0, 1)) for (n in listOf(1, 4, 9, 30))
            assertArrayEquals(IntArray(n), keys(h, List(n) { 100f }))
    }
    @Test fun singleDefaultFunctionKeyIsOneMainKeyboardRowNotHalfTheBar() {
        assertArrayEquals(intArrayOf(100), keys(400, listOf(null)))
        assertArrayEquals(intArrayOf(72), keys(400, listOf(null), last = 18f))
    }
    @Test fun everyFunctionKeyUsesItsOwnAbsolutePercent() {
        assertArrayEquals(intArrayOf(40, 80, 60), keys(400, listOf(10f, 20f, 15f)))
    }
    @Test fun nullsUseLastMainRowNotTheRemainingPercent() {
        assertArrayEquals(intArrayOf(40, 100), keys(400, listOf(10f, null)))
    }
    @Test fun explicitValidPercentWinsOverEveryInvalidLastRowPercent() {
        for (v in invalid.filterNotNull()) assertArrayEquals(intArrayOf(68), keys(400, listOf(17f), last = v))
    }
    @Test fun invalidKeyPercentsUseValidLastMainRow() {
        for (v in invalid) assertArrayEquals(intArrayOf(72), keys(400, listOf(v), last = 18f))
    }
    @Test fun invalidKeyAndLastRowPercentsUseKeyboardRowCount() {
        for (rows in listOf(3, 4, 6)) for (v in invalid) for (last in invalid.filterNotNull())
            assertArrayEquals(intArrayOf(600 / rows), keys(600, listOf(v), rows, last))
    }
    @Test fun invalidRowCountsAreCoercedBeforeDivision() {
        for (rows in listOf(Int.MIN_VALUE, -1, 0, 1))
            assertArrayEquals(intArrayOf(200), keys(400, listOf(null), rows, Float.NaN))
    }
    @Test fun validPercentEndpointsRemainInclusive() {
        assertArrayEquals(intArrayOf(10), keys(1000, listOf(1f)))
        assertArrayEquals(intArrayOf(500), keys(1000, listOf(100f)))
    }
    @Test fun overHalfTotalsCompressAllKeysProportionally() {
        assertArrayEquals(intArrayOf(20, 40, 60, 80), keys(400, listOf(10f, 20f, 30f, 40f)))
    }
    @Test fun manyDefaultsStayAllInTheBottomHolderWithoutFourPlusOne() {
        val h = keys(400, List(9) { null })
        assertEquals(9, h.size)
        assertEquals(200, h.sum())
        assertTrue(h.all { it in 22..23 })
    }
    @Test fun minimumOnePixelIsReservedForEveryKeyWhenCapacityAllows() {
        assertArrayEquals(intArrayOf(1, 1, 1, 1), keys(8, listOf(100f, 1f, 1f, 1f)))
        assertArrayEquals(intArrayOf(47, 1, 1, 1), keys(100, listOf(100f, 1f, 1f, 1f)))
        assertArrayEquals(intArrayOf(1, 1), keys(400, listOf(null, null), Int.MAX_VALUE, Float.NaN))
    }
    @Test fun tooManyKeysMayBeZeroButCannotExceedTheCap() {
        for (height in 2..15) {
            val h = keys(height, List(20) { 100f })
            assertEquals(20, h.size)
            assertEquals(height / 2, h.sum())
            assertTrue(h.all { it in 0..1 })
        }
    }
    @Test fun oddContainerHeightAlwaysLeavesMoreThanHalfForTheViewport() {
        assertArrayEquals(intArrayOf(67, 67, 66), keys(401, List(3) { 100f }))
        assertTrue(keys(403, List(9) { null }).sum() <= 201)
    }
    @Test fun tinyContainersRespectStrictHalfHeightAndListLength() {
        for (height in 2..9) for (n in 1..12) {
            val h = keys(height, List(n) { null })
            assertEquals(n, h.size)
            assertTrue(h.sum() <= height / 2)
            assertTrue(h.all { it >= 0 })
            if (n <= height / 2) assertTrue(h.all { it >= 1 })
        }
    }
    @Test fun totalUnderHalfIsNotExpandedToFillTheFunctionArea() {
        assertArrayEquals(intArrayOf(12, 18), keys(600, listOf(2f, 3f)))
        assertArrayEquals(intArrayOf(4), keys(400, listOf(1f)))
    }
    @Test fun largestRemaindersPreserveRoundedTotalWithoutFavoringTheLastKey() {
        assertArrayEquals(intArrayOf(26, 25, 25), keys(403, listOf(6.25f, 6.25f, 6.25f)))
        assertArrayEquals(intArrayOf(67, 67, 67), keys(403, List(3) { 100f }))
    }
    @Test fun inputPercentListIsNeverMutatedAndOutputIsNotShared() {
        val input = mutableListOf<Float?>(10f, null, Float.NaN, 90f)
        val snapshot = input.toList()
        val a = keys(400, input)
        val b = keys(400, input)
        assertEquals(snapshot, input)
        assertNotSame(a, b)
        assertArrayEquals(a, b)
        a.fill(-1)
        assertTrue(keys(400, input).all { it > 0 })
    }
    @Test fun maximumContainerAndExtremeRowCountsCannotOverflow() {
        for (rows in listOf(Int.MIN_VALUE, 0, 1, 4, Int.MAX_VALUE)) {
            val h = keys(Int.MAX_VALUE, List(80) { if (it % 2 == 0) 100f else null }, rows, Float.NaN)
            assertEquals(80, h.size)
            assertTrue(h.all { it > 0 })
            assertEquals((Int.MAX_VALUE / 2).toLong(), h.total())
        }
    }
    @Test fun functionResizingAndModeSwitchOrderCannotAffectResults() {
        val p = listOf(10f, null, 90f)
        val expected = keys(403, p)
        for (height in listOf(0, 1, -1, 800, 7, Int.MAX_VALUE)) keys(height, p)
        assertArrayEquals(expected, keys(403, p))
    }
    @Test fun exhaustiveSmallFunctionMatrixPreservesLengthCapAndMinimum() {
        for (height in 2..127) for (n in 1..14) {
            val h = keys(height, List(n) { if (it % 2 == 0) 1f else 100f })
            assertEquals(n, h.size)
            assertTrue(h.total() <= height / 2)
            assertTrue(h.all { it >= 0 })
            if (n <= height / 2) assertTrue(h.all { it > 0 })
        }
    }
    @Test fun deterministicFuzzCoversInvalidInputsRoundingAndExtremeDimensions() {
        val random = Random(5806_2026)
        val pool = invalid + listOf(1f, 7f, 18f, 33.333f, 50f, 80f, 100f)
        val dimensions = listOf(Int.MIN_VALUE, -1, 0, 1, 2, 3, 7, 127, 401, 403, Int.MAX_VALUE)
        val rows = listOf(Int.MIN_VALUE, -1, 0, 1, 3, 4, 6, Int.MAX_VALUE)
        repeat(5000) {
            val height = dimensions.random(random)
            val n = random.nextInt(31)
            val input = List(n) { pool.random(random) }
            val h = keys(height, input, rows.random(random), pool.random(random) ?: Float.NaN)
            assertEquals(n, h.size)
            assertTrue(h.all { it >= 0 })
            if (height <= 1) assertArrayEquals(IntArray(n), h) else {
                assertTrue(h.total() <= height / 2)
                if (n <= height / 2) assertTrue(h.all { it > 0 })
            }
            val v = counts.random(random)
            val a = items(height, n, v)
            assertEquals(n, a.size)
            assertTrue(a.all { it >= 0 })
            if (height <= 0) assertArrayEquals(IntArray(n), a)
        }
    }
}
