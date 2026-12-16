/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.*
import org.junit.Test

class AuxBarT9ConfigTest {
    @Test fun defaultsAreIndependentAndThemeColored() {
        assertEquals(listOf("，", "。", "？", "！", "、", "；", "：", "……", "——", "“”", "（）"),
            AuxBarT9Config.DEFAULT_SYMBOLS)
        assertEquals(AuxBarT9Config.DEFAULT_SYMBOLS, AuxBarT9Config().symbols)
        assertNull(AuxBarT9Config().backgroundColor)
        assertNull(AuxBarT9Config().backgroundColorRef)
        assertNull(AuxBarT9Config().textColor)
        assertNull(AuxBarT9Config().textColorRef)
        assertNull(AuxBarT9Config().shadowColor)
        assertNull(AuxBarT9Config().shadowColorRef)
        assertEquals(AuxBarT9Config(), AuxBarT9Config().immutableCopy())
        assertTrue(AuxBarT9Config().keys.isEmpty())
        assertNull(AuxBarConfig(AuxBarPosition.Left, 15f).t9)
    }

    @Test fun symbolLinesKeepWholeStringsOrderAndDuplicates() {
        assertEquals(listOf("……", "ab cd", "……", "（）"),
            AuxBarT9Config.parseSymbols("  ……  \r\n\n ab cd \r……\n （） \n \t"))
        assertTrue(AuxBarT9Config.parseSymbols(" \n\t\r\n").isEmpty())
    }

    @Test fun explicitEmptyListsAndTransparentColorAreNotDefaults() {
        val config = AuxBarT9Config(emptyList(), 0, emptyList())
        assertTrue(config.symbols.isEmpty())
        assertEquals(0, config.backgroundColor)
        assertNull(config.backgroundColorRef)
        assertTrue(config.keys.isEmpty())
        assertEquals(config, config.immutableCopy())
    }

    @Test fun legacyFourthPositionalArgumentIsStillTheBackgroundReference() {
        val keys = listOf(mapOf<String, Any?>("label" to "legacy"))
        val config = AuxBarT9Config(listOf("old"), 7, keys, "theme:keyBackgroundColor")
        assertEquals(listOf("old"), config.symbols)
        assertEquals(7, config.backgroundColor)
        assertEquals(keys, config.keys)
        assertEquals("theme:keyBackgroundColor", config.backgroundColorRef)
        assertNull(config.textColor)
        assertNull(config.textColorRef)
        assertNull(config.shadowColor)
        assertNull(config.shadowColorRef)
        assertEquals(config, config.immutableCopy())
    }

    @Test fun appendedPositionalArgumentsKeepTheirExactOrder() {
        val config = AuxBarT9Config(listOf("new"), 1, emptyList(), "theme:keyBackgroundColor",
            0xff123456.toInt(), "theme:keyTextColor", 0, "theme:keyShadowColor")
        assertEquals(1, config.backgroundColor)
        assertEquals("theme:keyBackgroundColor", config.backgroundColorRef)
        assertEquals(0xff123456.toInt(), config.textColor)
        assertEquals("theme:keyTextColor", config.textColorRef)
        assertEquals(0, config.shadowColor)
        assertEquals("theme:keyShadowColor", config.shadowColorRef)
        assertEquals(config, config.immutableCopy())
    }

    @Test fun explicitTransparentColorsSurviveSnapshotsIndependently() {
        val config = AuxBarT9Config(backgroundColor = 0, textColor = 0, shadowColor = 0)
        val snapshot = config.immutableCopy()
        assertEquals(0, snapshot.backgroundColor)
        assertEquals(0, snapshot.textColor)
        assertEquals(0, snapshot.shadowColor)
        assertNull(snapshot.backgroundColorRef)
        assertNull(snapshot.textColorRef)
        assertNull(snapshot.shadowColorRef)
        assertEquals(config, snapshot)
    }

    @Test fun immutableCopyNormalizesBlankReferencesAndKeepsNonBlankReferences() {
        for (ref in listOf(null, "", " \t\r\n")) {
            val snapshot = AuxBarT9Config(backgroundColor = 0, backgroundColorRef = ref,
                textColor = 0, textColorRef = ref, shadowColor = 0, shadowColorRef = ref).immutableCopy()
            assertNull(snapshot.backgroundColorRef)
            assertNull(snapshot.textColorRef)
            assertNull(snapshot.shadowColorRef)
            assertEquals(0, snapshot.backgroundColor)
            assertEquals(0, snapshot.textColor)
            assertEquals(0, snapshot.shadowColor)
        }
        for (ref in listOf("theme:keyBackgroundColor", "system_accent1_500", "theme:missing", " theme:keyTextColor ")) {
            val snapshot = AuxBarT9Config(backgroundColor = 7, backgroundColorRef = ref,
                textColor = 8, textColorRef = ref, shadowColor = 9, shadowColorRef = ref).immutableCopy()
            assertEquals(ref, snapshot.backgroundColorRef)
            assertEquals(ref, snapshot.textColorRef)
            assertEquals(ref, snapshot.shadowColorRef)
            assertEquals(7, snapshot.backgroundColor)
            assertEquals(8, snapshot.textColor)
            assertEquals(9, snapshot.shadowColor)
        }
    }

    @Test fun immutableCopyDetachesAndFreezesNestedMacroData() {
        val step = mutableMapOf<String, Any?>("type" to "text", "text" to "original")
        val steps = mutableListOf(step)
        val key = mutableMapOf<String, Any?>("label" to "copy", "tap" to mutableMapOf("macro" to steps))
        val symbols = mutableListOf("……")
        val source = AuxBarT9Config(symbols, 0, mutableListOf(key), "theme:accentKeyBackgroundColor",
            0, "theme:keyTextColor", 0xff123456.toInt(), "theme:keyShadowColor")
        val snapshot = source.immutableCopy()
        symbols.clear()
        step["text"] = "changed"
        key.clear()
        assertEquals(listOf("……"), snapshot.symbols)
        assertEquals(0, snapshot.backgroundColor)
        assertEquals("theme:accentKeyBackgroundColor", snapshot.backgroundColorRef)
        assertEquals(0, snapshot.textColor)
        assertEquals("theme:keyTextColor", snapshot.textColorRef)
        assertEquals(0xff123456.toInt(), snapshot.shadowColor)
        assertEquals("theme:keyShadowColor", snapshot.shadowColorRef)
        assertEquals(snapshot, snapshot.immutableCopy())
        assertEquals("copy", snapshot.keys.single()["label"])
        val savedStep = ((snapshot.keys.single()["tap"] as Map<*, *>)["macro"] as List<*>).single() as Map<*, *>
        assertEquals("original", savedStep["text"])
        assertThrows(UnsupportedOperationException::class.java) {
            (savedStep as MutableMap<*, *>).clear()
        }
    }
}
