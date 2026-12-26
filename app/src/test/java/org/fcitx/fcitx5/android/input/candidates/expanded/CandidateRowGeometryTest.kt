/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates.expanded

import org.junit.Assert.*
import org.junit.Test

/** Plain JVM tests: no Android, Robolectric, engine, fonts or network required. */
class CandidateRowGeometryTest {
    private fun split(width: Int, vararg words: Int, divider: Int = 0) =
        fitCandidatePrefix(words.size, width, dividerWidth = divider) { words[it] }

    @Test fun reservesButtonsPaddingAndEveryDecoratedItem() {
        val result = fitCandidatePrefix(8, 360, paddingStart = 8, paddingEnd = 8,
            reservedWidth = 48, dividerWidth = 1) { 73 }
        assertEquals(CandidateStripSplit(4, 296, 296), result)
    }

    @Test fun exactFitKeepsTheLastWholeWord() {
        assertEquals(2, split(122, 60, 60, 20, divider = 1).count)
        assertEquals(1, split(121, 60, 60, 20, divider = 1).count)
    }

    @Test fun oversizedFirstWordMovesTheEntireSequenceToThePanel() {
        assertEquals(0, split(100, 101, 10, 10).count)
    }

    @Test fun largeFontsMoveToThePanelWhenTheStripWouldClipTheirHeight() {
        assertEquals(0, fitCandidatePrefix(3, 300, availableHeight = 32, itemHeight = 48) {
            error("height already prevents a complete item")
        }.count)
        assertEquals(3, fitCandidatePrefix(3, 300, availableHeight = 48, itemHeight = 48) { 80 }.count)
    }

    @Test fun doesNotSkipAnOversizedMiddleWordToFillAGap() {
        assertEquals(1, split(100, 60, 80, 10).count)
    }

    @Test fun emptyOrUnmeasuredStripHasZeroCapacity() {
        assertEquals(CandidateStripSplit(0, 0, 100), split(100))
        assertEquals(0, split(0, 40).count)
        assertEquals(0, split(-20, 40).count)
        assertEquals(0, fitCandidatePrefix(3, 20, reservedWidth = 48) { error("no width budget") }.count)
    }

    @Test fun onlyMeasuresThroughTheFirstOverflowingWord() {
        val measured = mutableListOf<Int>()
        assertEquals(2, fitCandidatePrefix(1000, 100) { measured += it; 40 }.count)
        assertEquals(listOf(0, 1, 2), measured)
    }

    @Test fun widthAccumulationDoesNotOverflow() {
        assertEquals(0, split(Int.MAX_VALUE, Int.MAX_VALUE, divider = 1).count)
        assertEquals(1, split(Int.MAX_VALUE, Int.MAX_VALUE, 1).count)
    }

    @Test fun everyWidthProducesAnExactOrderedPartition() {
        // Stand-ins for absolute sequence positions, including repeated equal-width words.
        val candidates = (0 until 20).toList()
        for (available in 0..600) {
            val result = fitCandidatePrefix(candidates.size, available, dividerWidth = 1) { 39 + it % 3 }
            val top = candidates.take(result.count)
            val panel = candidates.drop(result.count)
            assertEquals(candidates, top + panel)
            assertTrue(top.toSet().intersect(panel.toSet()).isEmpty())
            assertEquals(result.count, panel.firstOrNull() ?: candidates.size)
            assertTrue(result.usedWidth <= result.availableWidth)
            if (result.count < candidates.size) {
                assertTrue(result.usedWidth + 40 + result.count % 3 > result.availableWidth)
            }
        }
    }

    @Test fun gridUsesRealPixelWidthIncludingDividerAndRounding() {
        assertEquals(1, candidateSpanSize(49, 300, 6, 1))
        assertEquals(2, candidateSpanSize(50, 300, 6, 1))
        assertEquals(2, candidateSpanSize(49, 299, 6, 1))
        assertEquals(6, candidateSpanSize(2000, 300, 6, 1))
        assertEquals(1, candidateSpanSize(0, 300, 6, 0))
        assertEquals(6, candidateSpanSize(Int.MAX_VALUE, 300, 6, 1))
    }

    private val rows = listOf(
        CandidateMotionRow(10f, 0f, 300f),
        CandidateMotionRow(30f, 40f, 200f),
        CandidateMotionRow(30f, 80f, 200f),
        CandidateMotionRow(30f, 120f, 200f),
        CandidateMotionRow(30f, 160f, 200f),
        CandidateMotionRow(30f, 200f, 200f),
    )
    private val items = listOf(
        CandidateMotionItem(10, 0, 10f, 50f),
        CandidateMotionItem(11, 1, 30f, 50f),
        CandidateMotionItem(12, 1, 90f, 50f),
        CandidateMotionItem(13, 2, 30f, 50f),
        CandidateMotionItem(14, 3, 30f, 50f),
        CandidateMotionItem(15, 4, 30f, 50f),
        CandidateMotionItem(16, 5, 30f, 50f),
    )

    @Test fun leadingItemsComeFromThePreviousRowsTrailingEdge() {
        assertEquals(listOf(
            CandidateRowMotion(11, 230f, -40f),
            CandidateRowMotion(12, -50f, 0f),
            CandidateRowMotion(13, 150f, -40f),
            CandidateRowMotion(14, 150f, -40f),
        ), candidateRowMotions(rows, items, 50f))
    }

    @Test fun rowsAreLimitedToTwoThroughFourAndStripItemsStayStill() {
        assertEquals(listOf(11, 12, 13), candidateRowMotions(rows, items, 50f, panelRows = 1).map { it.index })
        assertEquals(listOf(11, 12, 13, 14), candidateRowMotions(rows, items, 50f).map { it.index })
        assertEquals(listOf(11, 12, 13, 14, 15), candidateRowMotions(rows, items, 50f, panelRows = 99).map { it.index })
    }

    @Test fun rtlMirrorsHorizontalMotionAndKeepsVerticalMotion() {
        val mirroredRows = rows.map { it.copy(left = 360 - it.left - it.width) }
        val mirroredItems = items.map { it.copy(left = 360 - it.left - it.width) }
        val ltr = candidateRowMotions(rows, items, 50f)
        val rtl = candidateRowMotions(mirroredRows, mirroredItems, 50f, rtl = true)
        assertEquals(ltr.map { it.copy(dx = -it.dx) }, rtl)
    }

    @Test fun displacementCanCrossMoreThanOneUnequalRow() {
        val motion = candidateRowMotions(rows, listOf(items[3]), 250f).single()
        assertEquals(CandidateRowMotion(13, 230f, -80f), motion)
    }

    @Test fun noMotionForEmptyOrInvalidGeometry() {
        assertTrue(candidateRowMotions(emptyList(), emptyList(), 50f).isEmpty())
        assertTrue(candidateRowMotions(rows, items, 0f).isEmpty())
        assertTrue(candidateRowMotions(rows, items, Float.NaN).isEmpty())
        assertTrue(candidateRowMotions(listOf(CandidateMotionRow(0f, 0f, 0f)), items, 50f).isEmpty())
    }

    @Test fun shortPanelDoesNotInventRowsOrMoveOutOfRangeItems() {
        assertEquals(listOf(CandidateRowMotion(11, 230f, -40f), CandidateRowMotion(12, -50f, 0f)),
            candidateRowMotions(rows.take(2), items, 50f))
    }

    @Test fun seamPlanKeepsEachCopyHorizontalAtAdjacentRowEdges() {
        assertEquals(CandidateRowMotionPlan(11, listOf(
            CandidateMotionSlice(0, 310f, 0f, -50f),
            CandidateMotionSlice(1, 30f, 40f, -50f),
        )), candidateRowMotionPlans(rows, listOf(items[1]), 50f).single())
    }

    @Test fun wordThatStaysInItsRowNeedsOnlyOneCopy() {
        assertEquals(CandidateRowMotionPlan(12, listOf(CandidateMotionSlice(1, 90f, 40f, -50f))),
            candidateRowMotionPlans(rows, listOf(items[2]), 50f).single())
    }

    @Test fun clippedSeamPortionsAccountForTheWholeWordAtEveryFrame() {
        val item = items[1]
        val plan = candidateRowMotionPlans(rows, listOf(item), 50f).single()
        for (frame in 0..10) {
            val fraction = frame / 10f
            val visibleWidth = plan.slices.sumOf { slice ->
                val row = rows[slice.row]
                val left = slice.left + slice.dx * fraction
                maxOf(0f, minOf(left + item.width, row.left + row.width) - maxOf(left, row.left)).toDouble()
            }
            assertEquals(item.width.toDouble(), visibleWidth, 0.001)
        }
    }

    @Test fun seamPlanMirrorsInRtlAndLimitsWorkToTheSelectedRows() {
        val ltr = candidateRowMotionPlans(rows, items, 50f, panelRows = 2)
        val rtl = candidateRowMotionPlans(rows.map { it.copy(left = 360 - it.left - it.width) },
            items.map { it.copy(left = 360 - it.left - it.width) }, 50f, panelRows = 2, rtl = true)
        assertEquals(listOf(11, 12, 13), ltr.map { it.index })
        assertEquals(ltr.map { plan -> plan.copy(slices = plan.slices.map {
            it.copy(left = 360 - it.left - 50, dx = -it.dx)
        }) }, rtl)
    }

    @Test fun finalSingleCandidateIsNotDroppedByPagination() {
        assertEquals(CandidatePageKeys(null, 51), candidatePageKeys(3, 3, 48, 48, 52))
        assertEquals(CandidatePageKeys(3, null), candidatePageKeys(3, 51, 48, 1, 52))
    }

    @Test fun previousPageNeverCrossesTheStripSplitEvenForLargeOffsets() {
        assertNull(candidatePageKeys(60, 60, 48, 48, -1).previous)
        assertEquals(60, candidatePageKeys(60, 108, 48, 48, -1).previous)
        assertEquals(60, candidatePageKeys(60, 80, 48, 20, -1).previous)
    }

    @Test fun unknownTotalsAndEmptyPagesTerminateCorrectly() {
        assertEquals(51, candidatePageKeys(3, 3, 48, 48, -1).next)
        assertNull(candidatePageKeys(3, 51, 48, 12, -1).next)
        assertNull(candidatePageKeys(3, 51, 48, 0, 100).next)
        assertNull(candidatePageKeys(0, 0, 48, 0, 0).next)
    }
}
