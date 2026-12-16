/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior.utils

import kotlinx.serialization.json.*
import org.fcitx.fcitx5.android.input.keyboard.*
import org.junit.Assert.*
import org.junit.Test

class AuxBarT9JsonTest {
    private fun aux(text: String) = Json.parseToJsonElement(text) as JsonObject
    private val rows = mapOf("rime" to listOf(listOf(mapOf<String, Any?>("type" to "AlphabetKey", "main" to "Q"))))
    private fun save(config: AuxBarConfig, old: List<Map<String, Any?>> = emptyList()): JsonObject {
        val root = LayoutJsonUtils.convertToSaveJson(rows, layoutAuxBarConfigs = mapOf("rime" to config),
            layoutAuxBarKeys = mapOf("rime" to old))
        return ((root["rime"] as JsonObject)["__meta__"] as JsonObject)["aux_bar"] as JsonObject
    }

    @Test fun legacyExportDoesNotAcquireT9FieldsOrMigrateItsKeys() {
        val old = listOf(mapOf<String, Any?>("type" to "SymbolKey", "label" to "legacy"))
        val saved = save(AuxBarConfig(AuxBarPosition.Left, 15f), old)
        assertEquals(setOf("position", "size_percent", "keys"), saved.keys)
        assertNull(LayoutJsonUtils.readAuxBarT9Config(saved))
        assertEquals("legacy", ((saved["keys"] as JsonArray).single() as JsonObject)["label"]!!.jsonPrimitive.content)
    }

    @Test fun disabledT9RoundTripsExplicitEmptyListsAndTransparentZero() {
        val config = AuxBarConfig(AuxBarPosition.Left, 15f,
            t9 = AuxBarT9Config(emptyList(), 0, emptyList()))
        val saved = save(config)
        assertFalse(saved.containsKey("pin_last_key"))
        val t9 = saved["t9"] as JsonObject
        assertEquals(JsonArray(emptyList()), t9["symbols"])
        assertEquals(JsonArray(emptyList()), t9["keys"])
        assertEquals(JsonPrimitive(0), t9["background_color"])
        assertEquals(config.t9, LayoutJsonUtils.readAuxBarT9Config(saved))
    }

    @Test fun themeBackgroundMultiCharacterSymbolsAndNestedActionsRoundTrip() {
        val content = AuxBarT9Config(listOf("……", "ab", "……"), keys = listOf(mapOf(
            "type" to "MacroKey", "label" to "paste", "tap" to mapOf("macro" to listOf(mapOf("type" to "text", "text" to "full text")))
        )))
        val old = listOf(mapOf<String, Any?>("label" to "old"))
        val saved = save(AuxBarConfig(AuxBarPosition.Right, 15f, pinLastKey = true, t9 = content), old)
        assertEquals(JsonNull, (saved["t9"] as JsonObject)["background_color"])
        assertEquals(content, LayoutJsonUtils.readAuxBarT9Config(saved))
        assertEquals("old", ((saved["keys"] as JsonArray).single() as JsonObject)["label"]!!.jsonPrimitive.content)
    }

    @Test fun oldT9BackgroundWithoutReferenceKeepsItsJsonShape() {
        for (color in listOf(null, 0, 0xff123456.toInt())) {
            val oldT9 = JsonObject(linkedMapOf(
                "symbols" to JsonArray(listOf(JsonPrimitive("……"))),
                "background_color" to (color?.let(::JsonPrimitive) ?: JsonNull),
                "keys" to JsonArray(emptyList())
            ))
            val loaded = LayoutJsonUtils.readAuxBarT9Config(JsonObject(mapOf("t9" to oldT9)))!!
            assertEquals(AuxBarT9Config(listOf("……"), color, emptyList()), loaded)
            assertNull(loaded.backgroundColorRef)
            assertEquals(oldT9, LayoutJsonUtils.auxBarT9ConfigToJson(loaded))
        }
    }

    @Test fun referencesAndStaticFallbackRoundTripWithoutChangingLegacyKeys() {
        val old = listOf(mapOf<String, Any?>("type" to "SymbolKey", "label" to "legacy"))
        for (ref in listOf("theme:keyBackgroundColor", "system_accent1_500", "theme:missing", "missing_android_color")) {
            for (color in listOf(null, 0, 0xff123456.toInt())) {
                val content = AuxBarT9Config(listOf("……"), color, emptyList(), ref)
                val saved = save(AuxBarConfig(AuxBarPosition.Right, 15f, t9 = content), old)
                val t9 = saved["t9"] as JsonObject
                assertEquals(JsonPrimitive(ref), t9["background_color_ref"])
                assertEquals(color?.let(::JsonPrimitive) ?: JsonNull, t9["background_color"])
                assertEquals(content, LayoutJsonUtils.readAuxBarT9Config(saved))
                assertEquals("legacy", ((saved["keys"] as JsonArray).single() as JsonObject)["label"]!!.jsonPrimitive.content)
            }
        }
    }

    @Test fun missingBlankAndMalformedReferencesNormalizeToNullAndAreOmitted() {
        for (element in listOf(JsonNull, JsonPrimitive(""), JsonPrimitive(" \t\r\n"),
            JsonPrimitive(123), JsonPrimitive(true), JsonArray(emptyList()), JsonObject(emptyMap()))) {
            val t9 = JsonObject(mapOf("background_color" to JsonPrimitive(0), "background_color_ref" to element))
            val loaded = LayoutJsonUtils.readAuxBarT9Config(JsonObject(mapOf("t9" to t9)))!!
            assertNull(loaded.backgroundColorRef)
            assertEquals(0, loaded.backgroundColor)
            assertFalse(LayoutJsonUtils.auxBarT9ConfigToJson(loaded).containsKey("background_color_ref"))
        }
        assertNull(LayoutJsonUtils.readAuxBarT9Config(aux("{\"t9\":{}}"))!!.backgroundColorRef)
        for (ref in listOf(null, "", " \t\r\n")) {
            val saved = LayoutJsonUtils.auxBarT9ConfigToJson(AuxBarT9Config(backgroundColorRef = ref))
            assertFalse(saved.containsKey("background_color_ref"))
        }
    }

    @Test fun allThreeStaticColorsAndReferencesRoundTripTogether() {
        val references = listOf("theme:keyTextColor", "system_accent1_500", "theme:missing", "missing_android_color")
        val colors = listOf(null, 0, 0xff123456.toInt())
        for (ref in references) {
            for (background in colors) for (text in colors) for (shadow in colors) {
                val content = AuxBarT9Config(listOf("……", "ab", "……"), background, emptyList(),
                    "theme:keyBackgroundColor", text, ref, shadow, "theme:keyShadowColor")
                val saved = save(AuxBarConfig(AuxBarPosition.Right, 15f, t9 = content))
                val t9 = saved["t9"] as JsonObject
                assertEquals(background?.let(::JsonPrimitive) ?: JsonNull, t9["background_color"])
                assertEquals(text?.let(::JsonPrimitive), t9["text_color"])
                assertEquals(shadow?.let(::JsonPrimitive), t9["shadow_color"])
                assertEquals(JsonPrimitive("theme:keyBackgroundColor"), t9["background_color_ref"])
                assertEquals(JsonPrimitive(ref), t9["text_color_ref"])
                assertEquals(JsonPrimitive("theme:keyShadowColor"), t9["shadow_color_ref"])
                assertEquals(content, LayoutJsonUtils.readAuxBarT9Config(saved))
            }
        }
    }

    @Test fun eachStaticColorCanRoundTripAloneIncludingTransparentZero() {
        for (color in listOf(0, 0xff123456.toInt(), Int.MIN_VALUE, Int.MAX_VALUE)) {
            for (content in listOf(AuxBarT9Config(backgroundColor = color),
                AuxBarT9Config(textColor = color), AuxBarT9Config(shadowColor = color))) {
                val t9 = LayoutJsonUtils.auxBarT9ConfigToJson(content)
                assertEquals(content, LayoutJsonUtils.readAuxBarT9Config(JsonObject(mapOf("t9" to t9))))
                assertEquals(content.textColor != null, t9.containsKey("text_color"))
                assertEquals(content.shadowColor != null, t9.containsKey("shadow_color"))
                assertFalse(t9.containsKey("text_color_ref"))
                assertFalse(t9.containsKey("shadow_color_ref"))
            }
        }
        val transparent = AuxBarT9Config(backgroundColor = 0, textColor = 0, shadowColor = 0)
        val t9 = LayoutJsonUtils.auxBarT9ConfigToJson(transparent)
        for (field in listOf("background_color", "text_color", "shadow_color")) {
            assertEquals(JsonPrimitive(0), t9[field])
        }
        assertEquals(transparent, LayoutJsonUtils.readAuxBarT9Config(JsonObject(mapOf("t9" to t9))))
    }

    @Test fun absentNullOrBlankNewFieldsDoNotChangeTheOldJsonShape() {
        val oldT9 = aux("""{"symbols":["……"],"background_color":0,"background_color_ref":"theme:keyBackgroundColor","keys":[]}""")
        for (ref in listOf<JsonElement>(JsonNull, JsonPrimitive(""), JsonPrimitive(" \t\r\n"))) {
            val withNulls = JsonObject(oldT9 + mapOf("text_color" to JsonNull, "text_color_ref" to ref,
                "shadow_color" to JsonNull, "shadow_color_ref" to ref))
            val loaded = LayoutJsonUtils.readAuxBarT9Config(JsonObject(mapOf("t9" to withNulls)))!!
            assertNull(loaded.textColor)
            assertNull(loaded.textColorRef)
            assertNull(loaded.shadowColor)
            assertNull(loaded.shadowColorRef)
            assertEquals(oldT9, LayoutJsonUtils.auxBarT9ConfigToJson(loaded))
        }
        for (ref in listOf(null, "", " \t\r\n")) {
            val config = AuxBarT9Config(listOf("……"), 0, emptyList(), "theme:keyBackgroundColor",
                textColorRef = ref, shadowColorRef = ref)
            assertEquals(oldT9, LayoutJsonUtils.auxBarT9ConfigToJson(config))
        }
        val loaded = LayoutJsonUtils.readAuxBarT9Config(JsonObject(mapOf("t9" to oldT9)))!!
        assertEquals(oldT9, LayoutJsonUtils.auxBarT9ConfigToJson(loaded))
    }

    @Test fun newReferencesRequireStringsAndNeverConsumeStaticFallbacks() {
        for (element in listOf(JsonNull, JsonPrimitive(""), JsonPrimitive(" \t\r\n"),
            JsonPrimitive(0), JsonPrimitive(1.5), JsonPrimitive(false), JsonArray(emptyList()), JsonObject(emptyMap()))) {
            val t9 = aux("""{"background_color":7,"background_color_ref":"theme:keyBackgroundColor","text_color":0,"shadow_color":-1}""")
            val withReferences = JsonObject(t9 + mapOf("text_color_ref" to element, "shadow_color_ref" to element))
            val loaded = LayoutJsonUtils.readAuxBarT9Config(JsonObject(mapOf("t9" to withReferences)))!!
            assertEquals(7, loaded.backgroundColor)
            assertEquals("theme:keyBackgroundColor", loaded.backgroundColorRef)
            assertEquals(0, loaded.textColor)
            assertEquals(-1, loaded.shadowColor)
            assertNull(loaded.textColorRef)
            assertNull(loaded.shadowColorRef)
            val saved = LayoutJsonUtils.auxBarT9ConfigToJson(loaded)
            assertFalse(saved.containsKey("text_color_ref"))
            assertFalse(saved.containsKey("shadow_color_ref"))
        }
        for (ref in listOf("theme:keyTextColor", "system_accent1_500", "theme:missing", "missing_android_color", " theme:keyTextColor ")) {
            for (content in listOf(AuxBarT9Config(textColorRef = ref), AuxBarT9Config(shadowColorRef = ref))) {
                val saved = LayoutJsonUtils.auxBarT9ConfigToJson(content)
                assertFalse(saved.containsKey("text_color"))
                assertFalse(saved.containsKey("shadow_color"))
                assertEquals(content, LayoutJsonUtils.readAuxBarT9Config(JsonObject(mapOf("t9" to saved))))
            }
        }
    }

    @Test fun colorValuesUseTheSameStrictIntegerTypesAsBackground() {
        val invalid = listOf(JsonNull, JsonPrimitive("0"), JsonPrimitive("#123456"), JsonPrimitive(true),
            JsonPrimitive(1.5), JsonPrimitive(2147483648L), JsonPrimitive(-2147483649L),
            JsonArray(emptyList()), JsonObject(emptyMap()))
        for (element in invalid) {
            val t9 = JsonObject(mapOf("background_color" to element, "text_color" to element,
                "shadow_color" to element, "text_color_ref" to JsonPrimitive("theme:keyTextColor"),
                "shadow_color_ref" to JsonPrimitive("theme:keyShadowColor")))
            val loaded = LayoutJsonUtils.readAuxBarT9Config(JsonObject(mapOf("t9" to t9)))!!
            assertNull(loaded.backgroundColor)
            assertNull(loaded.textColor)
            assertNull(loaded.shadowColor)
            assertEquals("theme:keyTextColor", loaded.textColorRef)
            assertEquals("theme:keyShadowColor", loaded.shadowColorRef)
            val saved = LayoutJsonUtils.auxBarT9ConfigToJson(loaded)
            assertEquals(JsonNull, saved["background_color"])
            assertFalse(saved.containsKey("text_color"))
            assertFalse(saved.containsKey("shadow_color"))
        }
    }

    @Test fun threeSymbolColorsDoNotRewriteLegacyOrT9IndependentKeys() {
        val legacyJson = aux("""{"type":"SymbolKey","label":"legacy","textColor":0,"shadowColor":-1,"textColorRef":"theme:keyTextColor","tap":{"macro":[{"type":"text","text":"legacy action"}]}}""")
        val t9KeyJson = aux("""{"type":"MacroKey","label":"t9 key","textColor":-2,"shadowColor":0,"backgroundColorRef":"theme:keyBackgroundColor","tap":{"macro":[{"type":"text","text":"t9 action"}]}}""")
        val legacy = LayoutJsonUtils.parseLayoutRows(JsonArray(listOf(JsonArray(listOf(legacyJson))))).single()
        val ownKeys = LayoutJsonUtils.parseLayoutRows(JsonArray(listOf(JsonArray(listOf(t9KeyJson))))).single()
        val content = AuxBarT9Config(listOf("……"), 0, ownKeys, "theme:keyBackgroundColor",
            0xff123456.toInt(), "theme:keyTextColor", 0, "theme:keyShadowColor")
        val saved = save(AuxBarConfig(AuxBarPosition.Right, 15f, t9 = content), legacy)
        assertEquals(JsonArray(listOf(legacyJson)), saved["keys"])
        assertEquals(JsonArray(listOf(t9KeyJson)), (saved["t9"] as JsonObject)["keys"])
        val loaded = LayoutJsonUtils.readAuxBarT9Config(saved)!!
        assertEquals(content, loaded)
        assertEquals(ownKeys, loaded.keys)
        val secondSave = save(AuxBarConfig(AuxBarPosition.Right, 15f, t9 = loaded), legacy)
        assertEquals(saved, secondSave)
        assertEquals(JsonArray(listOf(legacyJson)), save(AuxBarConfig(AuxBarPosition.Left, 15f), legacy)["keys"])
    }

    @Test fun missingMalformedAndMixedFieldsAreSafeAndExplicitEmptiesStayEmpty() {
        for (text in listOf("{}", "{\"t9\":null}", "{\"t9\":5}", "{\"t9\":[]}")) {
            assertNull(LayoutJsonUtils.readAuxBarT9Config(aux(text)))
        }
        assertEquals(AuxBarT9Config(), LayoutJsonUtils.readAuxBarT9Config(aux("""{"t9":{"symbols":{},"background_color":[],"keys":false,"unknown":true}}""")))
        val mixed = LayoutJsonUtils.readAuxBarT9Config(aux("""{"t9":{"symbols":["  ……  ",null,2,true," ","ab","……"],"background_color":"0","keys":[null,4,[],{"type":"ReturnKey"}]}}"""))!!
        assertEquals(listOf("……", "ab", "……"), mixed.symbols)
        assertNull(mixed.backgroundColor)
        assertEquals(listOf(mapOf("type" to "ReturnKey")), mixed.keys)
        assertTrue(LayoutJsonUtils.readAuxBarT9Config(aux("""{"t9":{"symbols":[],"keys":[]}}"""))!!.symbols.isEmpty())
    }
}
