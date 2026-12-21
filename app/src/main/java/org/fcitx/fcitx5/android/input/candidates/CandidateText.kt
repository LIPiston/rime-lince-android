/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates

import android.text.SpannableStringBuilder
import androidx.core.text.inSpans
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.input.DashedUnderlineSpan

/** Presentation only: candidate text and its engine selection target remain unchanged. */
internal fun SpannableStringBuilder.appendCandidateText(candidate: CandidateWord) {
    if (candidate.isCorrection) {
        inSpans(DashedUnderlineSpan()) { append(candidate.text) }
    } else append(candidate.text)
}
