/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates

import android.content.Context
import android.graphics.Typeface
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.util.TypedValue
import androidx.core.text.buildSpannedString
import androidx.core.text.inSpans
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import kotlin.math.ceil

/** Uses the same text runs, font and sizes as CandidateItemUi, without parsing graphemes. */
internal class CandidateTextMeasurement(private val context: Context) {
    private val paint = TextPaint()
    private val widths = HashMap<CandidateWord, Int>()
    private var font: Typeface? = null
    private var bodySize = -1f
    private var commentSize = -1
    private var lastDensity = -1f
    private var lastScaledDensity = -1f
    private var lastFontScale = -1f
    private var revision = 0L

    val version: Long get() {
        updateMetrics()
        return revision
    }

    @Suppress("DEPRECATION")
    private fun updateMetrics() {
        val dm = context.resources.displayMetrics
        val fontScale = context.resources.configuration.fontScale
        if (lastDensity == dm.density && lastScaledDensity == dm.scaledDensity &&
            lastFontScale == fontScale && font === Typeface.DEFAULT && bodySize > 0f
        ) {
            return
        }
        lastDensity = dm.density
        lastScaledDensity = dm.scaledDensity
        lastFontScale = fontScale
        val nextFont = Typeface.DEFAULT
        val nextSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, DEFAULT_CANDIDATE_TEXT_SIZE_SP, dm,
        )
        val nextCommentSize = candidateCommentSizePx(context)
        if (font !== nextFont || bodySize != nextSize || commentSize != nextCommentSize) {
            revision++
            widths.clear()
            font = nextFont
            bodySize = nextSize
            commentSize = nextCommentSize
            paint.typeface = nextFont
            paint.textSize = nextSize
        }
    }

    fun width(candidate: CandidateWord): Int {
        updateMetrics()
        if (widths.size > 512) widths.clear()
        return widths.getOrPut(candidate) {
            val text = buildSpannedString {
                appendCandidateText(candidate)
                if (candidate.displayComment.isNotBlank()) {
                    if (candidate.spaceBetweenComment) append(' ')
                    inSpans(AbsoluteSizeSpan(commentSize, false)) { append(candidate.displayComment) }
                }
            }
            AutoScaleTextView.measureTextWidth(text, paint)
        }
    }

    fun height(): Int {
        updateMetrics()
        return ceil(paint.fontMetrics.run { bottom - top }).toInt()
    }
}
