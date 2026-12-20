/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2024 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.floating

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.style.AbsoluteSizeSpan
import android.widget.TextView
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.text.inSpans
import org.fcitx.fcitx5.android.input.candidates.candidateSurface
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.candidates.candidateCommentSizePx
import org.fcitx.fcitx5.android.input.candidates.appendCandidateText
import org.fcitx.fcitx5.android.input.candidates.CorrectionLoadingView
import splitties.views.dsl.core.Ui

class LabeledCandidateItemUi(
    override val ctx: Context,
    val theme: Theme,
    private val setupTextView: TextView.() -> Unit,
    private val highlightRadius: Float
) : Ui {

    private val loadingRoot = CorrectionLoadingView(ctx).apply {
        setupTextView(this)
        setDotColor(theme.candidateCommentColor)
    }

    override val root: TextView = loadingRoot

    private val surface = theme.candidateSurface(
        highlightRadius, (theme as? Theme.Custom)?.floatingCandidatesUseNinePatch != false
    )

    private val highlightDrawable = GradientDrawable().apply {
        setColor(theme.genericActiveBackgroundColor)
        cornerRadius = highlightRadius
    }

    fun update(candidate: CandidateWord, active: Boolean) {
        val labelFg = if (active) theme.genericActiveForegroundColor else theme.candidateLabelColor
        val fg = if (active) theme.genericActiveForegroundColor else theme.candidateTextColor
        val altFg = if (active) theme.genericActiveForegroundColor else theme.candidateCommentColor
        val commentSizePx = candidateCommentSizePx(root.context)
        root.text = buildSpannedString {
            color(labelFg) {
                append(candidate.label)
            }
            color(fg) {
                appendCandidateText(candidate)
            }
            if (candidate.displayComment.isNotBlank()) {
                if (candidate.spaceBetweenComment) {
                    append(" ")
                }
                inSpans(AbsoluteSizeSpan(commentSizePx, false)) {
                    color(altFg) {
                        append(candidate.displayComment)
                    }
                }
            }
        }
        loadingRoot.setLoading(candidate.isCorrectionLoading)
        root.background = surface ?: if (active) highlightDrawable else null
        if (surface != null) root.isSelected = active
    }
}
