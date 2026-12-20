/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.sync

import org.junit.Assert.*
import org.junit.Test

class RimeUserSyncPolicyTest {
    @Test fun defaultIsSixHoursAndBothDeadlineAndFiveMinutesOfScreenOffAreRequired() {
        val interval = RimeUserSyncPolicy.intervalMillis(RimeUserSyncPolicy.DEFAULT_HOURS)
        assertEquals(6 * 3_600_000L, interval)
        assertNull(RimeUserSyncPolicy.delayMillis(interval, 0, 6, 300_000, null))
        assertEquals(300_000L, RimeUserSyncPolicy.delayMillis(interval, 0, 6, 1000, 1000))
        assertEquals(1L, RimeUserSyncPolicy.delayMillis(interval, 0, 6, 300_999, 1000))
        assertEquals(0L, RimeUserSyncPolicy.delayMillis(interval, 0, 6, 301_000, 1000))
        assertEquals(100L, RimeUserSyncPolicy.delayMillis(interval - 100, 0, 6, 301_000, 1000))
    }

    @Test fun successResetsTheIntervalAndClockRollbackCannotTriggerEarly() {
        val now = 25_000_000L
        assertEquals(21_600_000L, RimeUserSyncPolicy.delayMillis(now, now, 6, 400_000, 0))
        assertEquals(21_600_000L, RimeUserSyncPolicy.delayMillis(now - 1, now, 6, 400_000, 0))
        assertNull(RimeUserSyncPolicy.delayMillis(now, 0, 6, 1000, 2000))
        assertEquals(300_000L, RimeUserSyncPolicy.delayMillis(now, 0, 6, 400_000, 400_000))
    }
}
