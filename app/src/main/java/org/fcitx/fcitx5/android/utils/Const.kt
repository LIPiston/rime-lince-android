/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.utils

import org.fcitx.fcitx5.android.BuildConfig

object Const {
    const val versionName = "${BuildConfig.VERSION_NAME}-${BuildConfig.BUILD_TYPE}"
    // Android source and release repository. Automatic update discovery remains
    // disabled until a real signed release workflow is configured.
    const val githubRepo = "https://github.com/LIPiston/rime-lince-android"
    const val appUpdatesEnabled = false
    const val upstreamRepo = "https://github.com/SandyYuR/Zhongzhou-Goose"
    const val licenseSpdxId = "LGPL-2.1-or-later"
    const val licenseUrl = "https://www.gnu.org/licenses/old-licenses/lgpl-2.1"
    val sourceRevision = BuildConfig.BUILD_GIT_HASH.substringBefore('-')
    val sourceUrl = githubRepo
    const val releasesUrl = "$githubRepo/releases"
    const val privacyPolicyUrl = githubRepo
}
