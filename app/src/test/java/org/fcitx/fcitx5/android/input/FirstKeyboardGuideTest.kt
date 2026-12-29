/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirstKeyboardGuideTest {
    @Test fun showsForFirstUseWhenToolbarGestureIsEnabled() {
        assertTrue(FirstKeyboardGuide.shouldShow(false, 0, 241, toolbarEnabled = true))
    }

    @Test fun closingTheHintHidesItAcrossAllLaterVersions() {
        assertFalse(FirstKeyboardGuide.shouldShow(true, 241, 241, toolbarEnabled = true))
        assertFalse(FirstKeyboardGuide.shouldShow(true, 241, 900, toolbarEnabled = true))
    }

    @Test fun legacyAcknowledgementMigratesToDismissedState() {
        assertTrue(FirstKeyboardGuide.isDismissed(false, 241))
        assertFalse(FirstKeyboardGuide.shouldShow(false, 241, 900, toolbarEnabled = true))
    }

    @Test fun disabledToolbarGestureNeverShowsTheHint() {
        assertFalse(FirstKeyboardGuide.shouldShow(false, 0, 241, toolbarEnabled = false))
        assertFalse(FirstKeyboardGuide.shouldRearm(true, false))
    }

    @Test fun enablingToolbarGestureAgainRearmsOneDisplayUntilItIsClosed() {
        var dismissed = true
        var acknowledgedVersion = 241
        assertTrue(FirstKeyboardGuide.shouldRearm(false, true))
        dismissed = false
        acknowledgedVersion = 0
        assertTrue(FirstKeyboardGuide.shouldShow(dismissed, acknowledgedVersion, 242, toolbarEnabled = true))

        dismissed = true
        acknowledgedVersion = 242
        assertFalse(FirstKeyboardGuide.shouldShow(dismissed, acknowledgedVersion, 900, toolbarEnabled = true))
    }

    @Test fun invalidBuildVersionDoesNotShowTheGuide() {
        assertFalse(FirstKeyboardGuide.shouldShow(false, 0, 0, toolbarEnabled = true))
        assertFalse(FirstKeyboardGuide.shouldShow(false, 0, -1, toolbarEnabled = true))
    }
}
