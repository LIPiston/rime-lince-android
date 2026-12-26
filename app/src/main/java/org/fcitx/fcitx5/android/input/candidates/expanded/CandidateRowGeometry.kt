/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates.expanded

/** A continuous prefix only: an oversized word and everything after it belong to the panel. */
internal data class CandidateStripSplit(val count: Int, val usedWidth: Int, val availableWidth: Int)

internal fun fitCandidatePrefix(
    candidateCount: Int,
    containerWidth: Int,
    paddingStart: Int = 0,
    paddingEnd: Int = 0,
    reservedWidth: Int = 0,
    dividerWidth: Int = 0,
    availableHeight: Int = Int.MAX_VALUE,
    itemHeight: Int = 0,
    widthAt: (Int) -> Int,
): CandidateStripSplit {
    val available = (containerWidth.toLong() - paddingStart.coerceAtLeast(0) -
        paddingEnd.coerceAtLeast(0) - reservedWidth.coerceAtLeast(0)).coerceIn(0, Int.MAX_VALUE.toLong())
    var used = 0L
    var count = 0
    if (itemHeight > availableHeight.coerceAtLeast(0)) return CandidateStripSplit(0, 0, available.toInt())
    while (count < candidateCount && available > 0) {
        val width = widthAt(count).coerceAtLeast(0).toLong() + dividerWidth.coerceAtLeast(0)
        if (used + width > available) break
        used += width
        count++
    }
    return CandidateStripSplit(count, used.toInt(), available.toInt())
}

internal data class CandidateMotionRow(val left: Float, val top: Float, val width: Float)
internal data class CandidateMotionItem(val index: Int, val row: Int, val left: Float, val width: Float)
internal data class CandidateRowMotion(val index: Int, val dx: Float, val dy: Float)
internal data class CandidateMotionSlice(val row: Int, val left: Float, val top: Float, val dx: Float)
internal data class CandidateRowMotionPlan(val index: Int, val slices: List<CandidateMotionSlice>)

/** Budget using the narrowest grid cell, including its divider, rather than character counts. */
internal fun candidateSpanSize(textWidth: Int, viewportWidth: Int, spanCount: Int, dividerWidth: Int): Int {
    val spans = spanCount.coerceAtLeast(1)
    val cellWidth = (viewportWidth / spans).coerceAtLeast(1)
    val required = textWidth.coerceAtLeast(0).toLong() + dividerWidth.coerceAtLeast(0)
    return ((required + cellWidth - 1) / cellWidth).coerceIn(1, spans.toLong()).toInt()
}

/**
 * Row 0 is the strip. Unroll each row's logical end into the next row's logical start,
 * shift by [distance], then fold back to physical coordinates. Only 2–4 panel rows move.
 * No candidate identities or engine indexes are manufactured by this geometry.
 */
internal fun candidateRowMotions(
    rows: List<CandidateMotionRow>,
    items: List<CandidateMotionItem>,
    distance: Float,
    panelRows: Int = 3,
    rtl: Boolean = false,
): List<CandidateRowMotion> {
    if (distance <= 0f || !distance.isFinite() || rows.any { it.width <= 0f }) return emptyList()
    val limit = panelRows.coerceIn(2, 4)
    return items.filter { it.row in 1..limit && it.row < rows.size }.map { item ->
        val row = rows[item.row]
        var x = (if (rtl) row.left + row.width - item.left - item.width else item.left - row.left) - distance
        var sourceRow = item.row
        while (x < 0 && sourceRow > 0) {
            sourceRow--
            x += rows[sourceRow].width
        }
        x = x.coerceAtLeast(0f)
        val source = rows[sourceRow]
        val left = if (rtl) source.left + source.width - x - item.width else source.left + x
        CandidateRowMotion(item.index, left - item.left, source.top - row.top)
    }
}

/**
 * Precompute one clipped copy per crossed row. A word crossing a seam has its trailing
 * portion at the old row's end and its leading portion at the new row's start. Each copy
 * travels only horizontally; no diagonal sweep across unrelated words is necessary.
 */
internal fun candidateRowMotionPlans(
    rows: List<CandidateMotionRow>,
    items: List<CandidateMotionItem>,
    distance: Float,
    panelRows: Int = 3,
    rtl: Boolean = false,
): List<CandidateRowMotionPlan> {
    val eligible = candidateRowMotions(rows, items, distance, panelRows, rtl).associateBy { it.index }
    if (eligible.isEmpty()) return emptyList()
    val starts = FloatArray(rows.size + 1)
    rows.forEachIndexed { index, row -> starts[index + 1] = starts[index] + row.width }
    return items.filter { it.index in eligible }.map { item ->
        val row = rows[item.row]
        val local = if (rtl) row.left + row.width - item.left - item.width else item.left - row.left
        val end = starts[item.row] + local
        val travel = minOf(distance, end.coerceAtLeast(0f))
        val slices = (0..item.row).filter { index ->
            end - travel < starts[index + 1] && end + item.width > starts[index]
        }.map { index ->
            val destination = rows[index]
            val x = end - starts[index]
            val left = if (rtl) destination.left + destination.width - x - item.width else destination.left + x
            CandidateMotionSlice(index, left, destination.top, if (rtl) travel else -travel)
        }
        CandidateRowMotionPlan(item.index, slices)
    }
}
