/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.core

data class CandidateWord @JvmOverloads constructor(
    val label: String,
    val text: String,
    val comment: String,
    val spaceBetweenComment: Boolean = true,
    val isCorrectionLoading: Boolean = false,
) {
    // Set once by the producer before publication. Presentation equality deliberately
    // excludes this metadata so a new candidate version need not re-layout identical text.
    internal var selectionTarget: CandidateSelectionTarget? = null

    val isCorrection: Boolean get() = comment.startsWith("纠错 · ")
    val displayComment: String get() = if (isCorrection) "" else comment

    fun textWithComment(): String {
        return buildString {
            append(text)
            if (isCorrection) append('*')
            if (displayComment.isNotBlank()) {
                if (spaceBetweenComment) {
                    append(" ")
                }
                append(displayComment)
            }
        }
    }

    companion object {
        val Empty = CandidateWord("", "", "", false)
    }
}

internal fun Array<out CandidateWord>.sameSelectionTargets(other: Array<out CandidateWord>): Boolean {
    if (size != other.size) return false
    for (i in indices) if (this[i].selectionTarget != other[i].selectionTarget) return false
    return true
}
