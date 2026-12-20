/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates

import android.content.Context
import kotlin.math.roundToInt

internal const val DEFAULT_CANDIDATE_TEXT_SIZE_SP = 20f
internal const val DEFAULT_COMMENT_TEXT_SIZE_SP = 14f

internal fun candidateCommentSizePx(context: Context): Int =
    (DEFAULT_COMMENT_TEXT_SIZE_SP * context.resources.displayMetrics.scaledDensity).roundToInt()
