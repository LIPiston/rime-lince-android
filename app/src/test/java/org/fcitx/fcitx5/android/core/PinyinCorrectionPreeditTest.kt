/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.junit.Assert.*
import org.junit.Test

class PinyinCorrectionPreeditTest {
    private fun marked(value: FormattedText): List<Int> = buildList {
        var offset = 0
        value.strings.forEachIndexed { i, part ->
            if (value.flags[i].hasFlag(TextFormatFlag.Italic)) addAll(offset until offset + part.length)
            offset += part.length
        }
    }

    @Test fun substitutionsAcrossTheWholeSentenceOnlyMarkTheMistypedLetters() {
        val raw = "wojjujinrianguoqu"
        val text = "wo jju jin rian guo qu"
        val value = correctionPreedit(text, text.length, raw, "wojiujintianguoqu")
        assertEquals(text, value.toString())
        assertEquals(text.length, value.cursor)
        assertEquals(listOf(4, 11), marked(value))
    }

    @Test fun extraAndTransposedLettersAreMarkedWithoutChangingTheCursor() {
        val extra = correctionPreedit("me ki you", 3, "mekiyou", "meiyou")
        assertEquals(listOf(3), marked(extra))
        assertEquals(3, extra.cursor)
        assertEquals(listOf(3, 4), marked(correctionPreedit("nihoa", 5, "nihoa", "nihao")))
    }

    @Test fun missingLettersMarkAnAdjacentTypedLetterIncludingAtTheStart() {
        assertEquals(listOf(2), marked(correctionPreedit("niho", 4, "niho", "nihao")))
        assertEquals(listOf(0), marked(correctionPreedit("ihao", 4, "ihao", "nihao")))
    }

    @Test fun separatorsAreNeverItalicizedAndExplicitBoundariesStillMap() {
        val text = "nu men hao"
        assertEquals(listOf(1), marked(correctionPreedit(text, 4, "nu'men'hao", "ni'men'hao")))
        assertEquals(listOf(1), marked(correctionPreedit("nu'men'hao", 4, "nu'men'hao", "ni'men'hao")))
    }

    @Test fun doublePinyinCanMarkASemicolonKey() {
        assertEquals(listOf(4), marked(correctionPreedit("ni h;", 5, "nih;", "nihc")))
    }

    @Test fun absentStaleMalformedAndTransformedSpellingsLeaveNoMarks() {
        for ((text, raw, target) in listOf(
            Triple("ni hao", null, "nihao"), Triple("ni hao", "nihao", null),
            Triple("ni hao", "nihao", "nihao"), Triple("nu hao", "nihao", "nihao"),
            Triple("你hao", "nihao", "nuhao"), Triple("𠀀hao", "nihao", "nuhao"),
            Triple("nǐ hǎo", "nihao", "nuhao"), Triple("nihao", "nihao", "你号"),
            Triple("", "nihao", "nuhao"), Triple("a".repeat(26), "a".repeat(26), "aa"),
        )) {
            val value = correctionPreedit(text, 0, raw, target)
            assertEquals(text, value.toString())
            assertTrue("$text / $raw / $target", marked(value).isEmpty())
        }
    }
}
