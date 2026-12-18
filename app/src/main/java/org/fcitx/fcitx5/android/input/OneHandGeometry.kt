/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

/** Docked widths are relative to the current IME container, including split-screen windows. */
internal object OneHandGeometry {
    fun width(container: Int, minimum: Int, ratio: Float, legacyPixels: Int = 0): Int {
        val available = container.coerceAtLeast(1)
        val desired = when {
            ratio.isFinite() && ratio > 0f -> (available * ratio.coerceAtMost(1f)).toInt()
            legacyPixels > 0 -> legacyPixels
            else -> (available * .8f).toInt()
        }
        return desired.coerceIn(minimum.coerceIn(1, available), available)
    }
}
