/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

/** Style the typed letters implicated by one spelling, without changing input or cursor offsets. */
internal fun correctionPreedit(
    text: String,
    cursor: Int,
    raw: String?,
    corrected: String?,
): FormattedText {
    fun plain() = if (text.isEmpty()) FormattedText.Empty else
        FormattedText(arrayOf(text), intArrayOf(0), cursor)
    fun spelling(value: String) = value.all { it in 'a'..'z' || it == '\'' || it == ';' }
    if (raw == null || corrected == null || raw.length !in 2..24 || corrected.length !in 2..25 ||
        !spelling(raw) || !spelling(corrected) || raw == corrected) return plain()

    // Only accept exact spelling plus Rime's spaces/apostrophes. Transformed or partially
    // confirmed preedit (including Chinese/Unicode) must never get guessed letter offsets.
    val display = IntArray(raw.length)
    var position = 0
    for (i in raw.indices) {
        while (position < text.length && text[position] == ' ' && raw[i] != '\'') position++
        if (position >= text.length || (text[position] != raw[i] &&
                !(raw[i] == '\'' && text[position] == ' '))) return plain()
        display[i] = position++
    }
    if (text.substring(position).any { it != ' ' }) return plain()

    // Bounded optimal string alignment; adjacent transpositions mark both typed letters.
    val distance = Array(raw.length + 1) { IntArray(corrected.length + 1) }
    for (i in 0..raw.length) distance[i][0] = i
    for (j in 0..corrected.length) distance[0][j] = j
    for (i in 1..raw.length) for (j in 1..corrected.length) {
        distance[i][j] = minOf(distance[i - 1][j] + 1, distance[i][j - 1] + 1,
            distance[i - 1][j - 1] + if (raw[i - 1] == corrected[j - 1]) 0 else 1)
        if (i > 1 && j > 1 && raw[i - 1] == corrected[j - 2] && raw[i - 2] == corrected[j - 1])
            distance[i][j] = minOf(distance[i][j], distance[i - 2][j - 2] + 1)
    }
    val marked = BooleanArray(text.length)
    fun mark(index: Int) {
        // A missing letter has no typed glyph. Mark the nearest letter to its left,
        // or the first letter at the start; never italicize a syllable separator.
        val letter = (index downTo 0).firstOrNull { raw[it] != '\'' }
            ?: raw.indices.firstOrNull { raw[it] != '\'' } ?: return
        marked[display[letter]] = true
    }
    var i = raw.length
    var j = corrected.length
    while (i > 0 || j > 0) {
        val cost = distance[i][j]
        when {
            i > 0 && j > 0 && raw[i - 1] == corrected[j - 1] && cost == distance[i - 1][j - 1] -> {
                i--; j--
            }
            i > 1 && j > 1 && raw[i - 1] == corrected[j - 2] && raw[i - 2] == corrected[j - 1] &&
                cost == distance[i - 2][j - 2] + 1 -> {
                mark(i - 1); mark(i - 2); i -= 2; j -= 2
            }
            i > 0 && j > 0 && cost == distance[i - 1][j - 1] + 1 -> {
                mark(i - 1); i--; j--
            }
            i > 0 && cost == distance[i - 1][j] + 1 -> { mark(i - 1); i-- }
            else -> { mark((i - 1).coerceAtLeast(0)); j-- }
        }
    }
    val strings = mutableListOf<String>()
    val flags = mutableListOf<Int>()
    var start = 0
    for (end in 1..text.length) {
        if (end < text.length && marked[start] == marked[end]) continue
        strings += text.substring(start, end)
        flags += if (marked[start]) TextFormatFlag.Italic.flag else 0
        start = end
    }
    return FormattedText(strings.toTypedArray(), flags.toIntArray(), cursor)
}
