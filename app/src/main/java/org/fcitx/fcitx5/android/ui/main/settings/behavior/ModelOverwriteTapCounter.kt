/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

/** Requires a short deliberate tap sequence before replacing a valid local model. */
internal class ModelOverwriteTapCounter(
    val requiredTaps: Int = 5,
    private val windowMs: Long = 2_500L
) {
    enum class TapResult { DIRECT_DOWNLOAD, COUNTING, FORCE_DOWNLOAD }

    private var taps = 0
    private var firstTapAtMs = 0L

    val remainingTaps: Int get() = (requiredTaps - taps).coerceAtLeast(0)

    init {
        require(requiredTaps > 0)
        require(windowMs > 0L)
    }

    fun tap(modelPresent: Boolean, nowMs: Long): TapResult {
        if (!modelPresent) {
            reset()
            return TapResult.DIRECT_DOWNLOAD
        }

        if (taps == 0 || nowMs - firstTapAtMs > windowMs || nowMs < firstTapAtMs) {
            taps = 1
            firstTapAtMs = nowMs
        } else {
            taps++
        }

        if (taps < requiredTaps) return TapResult.COUNTING
        reset()
        return TapResult.FORCE_DOWNLOAD
    }

    fun reset() {
        taps = 0
        firstTapAtMs = 0L
    }
}
