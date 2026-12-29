/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPermissionCardStateTest {
    @Test fun hidesBeforeAndroid13() {
        assertFalse(NotificationPermissionCardState.shouldShow(32, false, false))
    }

    @Test fun hidesWhenPermissionIsGranted() {
        assertFalse(NotificationPermissionCardState.shouldShow(33, true, false))
    }

    @Test fun showsWhenPermissionIsMissingAndUserHasNotDismissed() {
        assertTrue(NotificationPermissionCardState.shouldShow(33, false, false))
    }

    @Test fun hidesAfterUserDismissesTheCard() {
        assertFalse(NotificationPermissionCardState.shouldShow(35, false, true))
    }

    @Test fun hidesWhileSearching() {
        assertFalse(NotificationPermissionCardState.shouldShow(35, false, false, hasQuery = true))
    }
}
