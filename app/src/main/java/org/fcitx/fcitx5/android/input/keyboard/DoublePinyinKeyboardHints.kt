/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

/** Compact visual forms of Rime's bundled double-pinyin schemes; only the layouts use the merged pairs. */
internal object DoublePinyinKeyboardHints {
    private val initials = mapOf(
        "i" to "ch", "u" to "sh", "v" to "zh"
    )
    private val shoudaoInitials = mapOf(
        "e" to "sh", "i" to "ch", "v" to "zh"
    )
    private val natural = mapOf(
        "a" to "a", "b" to "ou", "c" to "iao", "d" to "uang", "e" to "e", "f" to "en",
        "g" to "eng", "h" to "ang", "i" to "ch", "j" to "an", "k" to "ao", "l" to "ai",
        "m" to "ian", "n" to "in", "o" to "uo", "p" to "un", "q" to "iu", "r" to "uan",
        "s" to "ong", "t" to "ve", "u" to "sh", "v" to "zh", "w" to "ia", "x" to "ie",
        "y" to "ing", "z" to "ei"
    )
    private val flypy = mapOf(
        "a" to "a", "b" to "in", "c" to "ao", "d" to "ai", "e" to "e", "f" to "en",
        "g" to "eng", "h" to "ang", "i" to "ch", "j" to "an", "k" to "ing", "l" to "iang",
        "m" to "ian", "n" to "iao", "o" to "uo", "p" to "ie", "q" to "iu", "r" to "uan",
        "s" to "iong", "t" to "ue", "u" to "sh", "v" to "zh", "w" to "ei", "x" to "ua",
        "y" to "un", "z" to "ou"
    )
    private val shoudao = mapOf(
        "a" to "a", "b" to "ve", "c" to "in", "d" to "ao", "e" to "e", "f" to "eng",
        "g" to "ing", "h" to "ong", "i" to "i", "j" to "an", "k" to "en", "l" to "ai",
        "m" to "ei", "n" to "ian", "o" to "uo", "p" to "iao", "q" to "iu", "r" to "ie",
        "s" to "ou", "t" to "uan", "u" to "u", "v" to "ui", "w" to "ua", "x" to "iang",
        "y" to "ang", "z" to "un"
    )

    fun label(schema: String, key: String): String? {
        val isShoudao = schema.startsWith("double_pinyin_shoudao")
        val table = when {
            schema.startsWith("double_pinyin_flypy") -> flypy
            isShoudao -> shoudao
            else -> natural
        }
        val initialMap = if (isShoudao) shoudaoInitials else initials
        val first = key.firstOrNull()?.lowercaseChar()?.toString() ?: return null
        val initial = initialMap[first] ?: first.takeIf { it in "bpmfdtnljqxgkhrzcs" }.orEmpty()
        val second = key.getOrNull(1)?.lowercaseChar()?.toString() ?: first
        val final = table[second] ?: return null
        return if (initial.isEmpty()) final else "$initial/$final"
    }
}
