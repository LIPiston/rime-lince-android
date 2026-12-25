/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

/** Version gate for the one-time keyboard dismissal hint. */
internal object FirstKeyboardGuide {
    fun shouldShow(lastShownVersion: Int, currentVersion: Int): Boolean =
        currentVersion > 0 && lastShownVersion < currentVersion
}
