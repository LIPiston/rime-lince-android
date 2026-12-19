/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.utils

import org.fcitx.fcitx5.android.BuildConfig

object Const {
    const val versionName = "${BuildConfig.VERSION_NAME}-${BuildConfig.BUILD_TYPE}"
    // Fixed resource source. Android release discovery stays disabled until its own
    // repository is configured; never query the resource repo for Android releases.
    const val githubRepo = "https://github.com/LIPiston/rime-lince"
    const val appUpdatesEnabled = false
    const val upstreamRepo = "https://github.com/SandyYuR/Zhongzhou-Goose"
    const val licenseSpdxId = "LGPL-2.1-or-later"
    const val licenseUrl = "https://www.gnu.org/licenses/old-licenses/lgpl-2.1"
    val sourceRevision = BuildConfig.BUILD_GIT_HASH.substringBefore('-')
    val sourceUrl = githubRepo // Android repository is local until the maintainer configures its origin.
    const val releasesUrl = "$githubRepo/releases"
    const val privacyPolicyUrl = githubRepo
}
