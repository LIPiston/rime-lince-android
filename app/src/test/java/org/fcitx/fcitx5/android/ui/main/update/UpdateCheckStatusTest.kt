/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckStatusTest {
    @Test
    fun overlappingChecksStayActiveUntilTheLastOneFinishes() {
        val status = UpdateCheckStatus()

        assertFalse(status.isChecking.value)
        status.begin()
        assertTrue(status.isChecking.value)
        status.begin()
        status.finish()
        assertTrue(status.isChecking.value)
        status.finish()
        assertFalse(status.isChecking.value)
    }
}
