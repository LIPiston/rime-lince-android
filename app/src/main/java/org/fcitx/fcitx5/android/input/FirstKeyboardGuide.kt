/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

/** Tracks explicit close and the one-time migration from the old version-based acknowledgement. */
internal object FirstKeyboardGuide {
    fun isDismissed(userDismissed: Boolean, legacyAcknowledgedVersion: Int): Boolean =
        userDismissed || legacyAcknowledgedVersion > 0

    fun shouldShow(
        userDismissed: Boolean,
        legacyAcknowledgedVersion: Int,
        currentVersion: Int,
        toolbarEnabled: Boolean
    ): Boolean = currentVersion > 0 && toolbarEnabled &&
        !isDismissed(userDismissed, legacyAcknowledgedVersion)

    fun shouldRearm(previousEnabled: Boolean, newEnabled: Boolean): Boolean =
        !previousEnabled && newEnabled
}
