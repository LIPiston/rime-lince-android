/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

/** Version gate for the keyboard dismissal hint, acknowledged only by explicit close. */
internal object FirstKeyboardGuide {
    fun shouldShow(lastAcknowledgedVersion: Int, currentVersion: Int): Boolean =
        currentVersion > 0 && lastAcknowledgedVersion < currentVersion
}
