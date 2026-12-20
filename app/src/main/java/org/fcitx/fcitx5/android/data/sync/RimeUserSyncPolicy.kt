/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.sync

internal object RimeUserSyncPolicy {
    const val DEFAULT_HOURS = 6
    const val SCREEN_OFF_DELAY_MS = 5 * 60_000L
    fun intervalMillis(hours: Int) = hours.coerceIn(1, 168) * 3_600_000L

    /** Both conditions must hold. Elapsed time prevents a clock change shortening screen idle. */
    fun delayMillis(now: Long, lastSuccess: Long, hours: Int, elapsed: Long, screenOffAt: Long?): Long? {
        if (screenOffAt == null || elapsed < screenOffAt) return null
        val intervalLeft = intervalMillis(hours) - (now - lastSuccess).coerceAtLeast(0)
        val idleLeft = SCREEN_OFF_DELAY_MS - (elapsed - screenOffAt)
        return maxOf(0, intervalLeft, idleLeft)
    }
}
