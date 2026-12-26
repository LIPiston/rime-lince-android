/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates.expanded

internal data class CandidatePageKeys(val previous: Int?, val next: Int?)

internal fun candidatePageKeys(offset: Int, start: Int, pageSize: Int, returned: Int, total: Int): CandidatePageKeys {
    val previous = if (start > offset) maxOf(offset, start - pageSize) else null
    val end = start.toLong() + returned
    val hasNext = returned > 0 && if (total >= 0) end < total else returned >= pageSize
    return CandidatePageKeys(previous, if (hasNext && end <= Int.MAX_VALUE) end.toInt() else null)
}
