/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import kotlin.math.floor
import kotlin.math.roundToLong

/** Stateless pixel allocation shared by the T9 symbols and syllables viewport. */
internal object AuxBarT9Layout {
    /**
     * Keep every item, including off-screen entries. Sparse lists stay at the top
     * at the same row size as a full list; they never stretch to fill the viewport.
     * Rounded cumulative boundaries give integer counts an exact repeating pixel
     * period. At x.5, the first x rows plus half the next row exactly fill the
     * viewport whenever that half-row is representable by the available pixels.
     */
    fun itemHeights(viewportHeight: Int, itemCount: Int, visibleCount: Float): IntArray {
        if (itemCount <= 0) return IntArray(0)
        if (viewportHeight <= 0) return IntArray(itemCount)
        val visible = AuxBarConfig.normalizeTabVisibleCount(visibleCount).toDouble()
        val halfSlots = visible * 2
        if (halfSlots == floor(halfSlots)) {
            val period = halfSlots.toInt()
            val pixels = viewportHeight.toLong() * 2
            fun boundary(index: Int): Long = (index.toLong() * pixels + period / 2) / period
            return IntArray(itemCount) { index ->
                val slot = index % period
                (boundary(slot + 1) - boundary(slot)).toInt()
            }
        }
        // Old/custom JSON may contain a finite count between half steps. Do not
        // silently change the standard normalizer's value in that case.
        fun boundary(index: Long) = (index * viewportHeight.toDouble() / visible).roundToLong()
        return IntArray(itemCount) { index ->
            (boundary(index.toLong() + 1) - boundary(index.toLong())).toInt()
        }
    }

    /**
     * All function keys are independent bottom rows. An unset/invalid percentage
     * means one main-keyboard last row, not a share of the other function keys.
     * Oversized totals are apportioned proportionally into at most half the bar.
     * A one-pixel minimum is enforced only when every key can fit in that cap.
     */
    fun functionKeyHeights(
        containerHeight: Int,
        keyboardRowCount: Int,
        keyRowHeights: List<Float?>,
        lastKeyboardRowPercent: Float
    ): IntArray {
        val result = IntArray(keyRowHeights.size)
        if (containerHeight <= 1 || result.isEmpty()) return result
        val cap = containerHeight / 2
        val fallback = lastKeyboardRowPercent.validPercent()?.toDouble()
            ?: (100.0 / keyboardRowCount.coerceAtLeast(1))
        val weights = keyRowHeights.map { it.validPercent()?.toDouble() ?: fallback }
        val target = (containerHeight * weights.sum() / 100.0).roundToLong()
            .coerceIn(minOf(cap, result.size).toLong(), cap.toLong()).toInt()
        var remaining = target
        val active = weights.indices.toMutableList()
        if (cap >= result.size) {
            // Water-fill the minimum before largest-remainder apportionment, so
            // promoting tiny keys cannot make the total exceed the half-bar cap.
            while (active.isNotEmpty()) {
                val sum = active.sumOf { weights[it] }
                val tiny = active.filter { remaining * weights[it] / sum < 1.0 }
                if (tiny.isEmpty()) break
                tiny.forEach { result[it] = 1 }
                remaining -= tiny.size
                active.removeAll(tiny.toSet())
            }
        }
        if (active.isEmpty()) return result
        val sum = active.sumOf { weights[it] }
        val fractions = active.map { index ->
            val exact = remaining * weights[index] / sum
            result[index] = floor(exact).toInt()
            index to (exact - result[index])
        }
        val extra = target - result.sum()
        fractions.sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { it.first })
            .take(extra).forEach { (index, _) -> result[index]++ }
        return result
    }

    private fun Float?.validPercent(): Float? =
        this?.takeIf { it.isFinite() && it in 1f..100f }
}
