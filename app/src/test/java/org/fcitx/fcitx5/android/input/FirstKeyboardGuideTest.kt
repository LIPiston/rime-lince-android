/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstKeyboardGuideTest {
    @Test fun showsForFirstUseAndOnceAfterEachVersionChange() {
        assertTrue(FirstKeyboardGuide.shouldShow(0, 241))
        assertFalse(FirstKeyboardGuide.shouldShow(241, 241))
        assertTrue(FirstKeyboardGuide.shouldShow(241, 242))
        assertFalse(FirstKeyboardGuide.shouldShow(242, 241))
    }
}
