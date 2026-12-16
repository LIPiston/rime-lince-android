/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.utils

import androidx.navigation.NavController

fun <T : Any> NavController.navigateWithAnim(route: T) {
    // Each destination owns the motion for its entire page, including the header.
    navigate(route)
}
