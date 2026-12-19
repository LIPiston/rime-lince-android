/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates

import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.UpdateAppearance
import androidx.core.text.inSpans
import kotlin.math.roundToInt
import org.fcitx.fcitx5.android.core.CandidateWord

internal class CorrectionMarkerSpan : CharacterStyle(), UpdateAppearance {
    override fun updateDrawState(paint: TextPaint) {
        val size = paint.textSize
        paint.textSize = size * 0.6f
        paint.baselineShift -= (size * 0.35f).roundToInt()
    }
}

/** Presentation only: candidate text and its engine selection target remain unchanged. */
internal fun SpannableStringBuilder.appendCandidateText(candidate: CandidateWord) {
    append(candidate.text)
    if (candidate.isCorrection) {
        inSpans(CorrectionMarkerSpan()) { append('*') }
    }
}
