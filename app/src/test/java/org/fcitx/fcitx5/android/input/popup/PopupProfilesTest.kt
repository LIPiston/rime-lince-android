/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.popup

import kotlinx.serialization.json.*
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.MacroAction
import org.fcitx.fcitx5.android.input.keyboard.MacroStep
import org.fcitx.fcitx5.android.ui.main.settings.behavior.utils.LayoutJsonUtils
import org.junit.Assert.*
import org.junit.Test

class PopupProfilesTest {
    private fun parse(source: String) = PopupProfiles.validate(Json.parseToJsonElement(source).jsonObject)
    private fun text(value: String) = JsonArray(listOf(JsonPrimitive(value)))

    @Test fun editingShiftKeepsLegacyUppercaseAndOtherMappings() {
        val flat = parse("""{"g":["g"],"G":["old"],"k":[" "]}""")
        assertEquals(text("old"), flat.resolve("g", "", true, "G"))
        assertEquals(text(" "), flat.resolve("k", "", true, "K"))
        assertEquals(flat.document, flat.replace("default", false, flat.entries("default", false)))
        val edited = PopupProfiles.validate(flat.replace("default", true, mapOf("g" to text("new"))))
        assertEquals(text("new"), edited.resolve("g", "", true, "G"))
        val cleared = PopupProfiles.validate(edited.replace("default", true, emptyMap()))
        assertEquals(text("old"), cleared.resolve("g", "", true, "G"))
        assertEquals(text("g"), cleared.resolve("g", "", false))
    }

    @Test fun schemaAndExplicitEmptyStatesSurviveCopyEditSwitchAndDelete() {
        val original = parse("""{"schemas":{
            "default":{"g":{"normal":["a"],"shifted":["b"]},"k":["k"]},
            "pinyin":{"g":{"normal":null,"shifted":[]}}}}""")
        val copy = PopupProfiles.validate(original.select("工作", original.active))
        assertEquals("工作", copy.selected)
        assertEquals(text("b"), copy.resolve("g", "unknown", true))
        assertEquals(text("k"), copy.resolve("k", "pinyin", true))
        assertTrue(copy.resolve("g", "pinyin", true)!!.isEmpty())
        assertTrue(copy.resolve("g", "pinyin", false)!!.isEmpty())
        assertEquals(copy.document, copy.replace("pinyin", false, copy.entries("pinyin", false)))
        val edited = PopupProfiles.validate(copy.replace("pinyin", true, mapOf("g" to text("work"))))
        assertEquals(text("work"), edited.resolve("g", "pinyin", true))
        assertTrue(edited.resolve("g", "pinyin", false)!!.isEmpty())
        assertEquals(original.active, PopupProfiles(edited.select("default")).active)
        assertEquals(original.active, PopupProfiles.validate(edited.removeSelected()).active)
    }

    @Test fun actionsAndPhrasesAreIndependentOfTheirLabels() {
        val profile = parse("""{"g":["G",{"type":"text","label":"词","text":"固定短语"},
            {"action":{"type":"app","command":"expand_toolbar"}},
            {"type":"app","command":"expand_toolbar","args":{"container":"common"}},
            {"actions":[{"type":"app","command":"select_all"},{"type":"app","command":"copy"}]},
            {"type":"app","id":"clipboard"}]}""")
        val items = profile.resolve("g", "", false)!!.map(profile::candidate)
        assertNull(items[0].action)
        assertEquals("词", items[1].label)
        assertEquals(KeyAction.CommitAction("固定短语"), items[1].action)
        fun steps(index: Int) = (items[index].action as MacroAction).steps
        assertEquals(listOf(MacroStep.AppAction("more")), steps(2))
        assertEquals(listOf(MacroStep.AppAction("toolbar_folder:common")), steps(3))
        assertEquals(listOf(MacroStep.Edit("selectAll"), MacroStep.Edit("copy")), steps(4))
        assertEquals(listOf(MacroStep.AppAction("clipboard")), steps(5))
    }

    @Test fun popupDefinitionsHaveTheirOwnScopeAndLocalActionsWin() {
        val profile = parse("""{"selected":"a","definitions":{"actions":{"editor":{"type":"app","command":"cut"}}},
            "profiles":{"a":{"actions":{"editor":{"type":"app","command":"copy"}},
            "keys":{"key":{"label":"复制","tap":{"action":"editor"}}},
            "macros":{"both":["editor",{"type":"app","command":"paste"}]},
            "schemas":{"default":{"x":[{"ref":"key"},{"macro":"both"}]}}}}}""")
        val items = profile.resolve("x", "default", false)!!.map(profile::candidate)
        assertEquals("复制", items.first().label)
        assertEquals(listOf(MacroStep.Edit("copy"), MacroStep.Edit("paste")), (items.last().action as MacroAction).steps)
    }

    @Test fun invalidStepsAndMissingDefinitionsRejectTheWholeImport() {
        for (bad in listOf("""{"type":"app","id":"js_app:js:calc/calc"}""", """{"type":"app","command":"js.calc"}""", """{"type":"app","id":"made_up"}""", """{"type":"edit"}""",
            """{"type":"app","command":"toggle_toolbar_container"}""", """{"ref":"missing"}""",
            """{"type":"app","id":"toolbar_folder:"}""", """{"type":"text","text":""}""")) {
            assertTrue(bad, runCatching { parse("""{"g":[{"macro":[{"type":"edit","action":"selectAll"},$bad]}]}""") }.isFailure)
        }
        assertTrue(runCatching { parse("""{"selected":"x","profiles":{"x":{"selected":"x","profiles":{"x":{}}}}}""") }.isFailure)
    }

    @Test fun hiddenKeyboardEditorsCannotBeRestoredThroughPopupActions() {
        for (id in listOf("edit_text_keyboard_layout", "text_keyboard_layout_file_select",
            "text_keyboard_layout_profiles", "web_editor_bridge")) {
            assertTrue(id, runCatching { parse("""{"g":[{"type":"app","id":"$id"}]}""") }.isFailure)
        }
    }

    @Test fun longPressReferenceRoundTripsThroughTheKeyboardDefinition() {
        val source = Json.parseToJsonElement("""{"type":"AlphabetKey","main":"g","alt":"=","longPress":{"popupKey":"tools"}}""").jsonObject
        val parsed = LayoutJsonUtils.parseKeyJson(source)!!
        assertNull(parsed.longPress)
        val def = LayoutJsonUtils.createKeyDef(parsed)!!
        assertEquals("tools", def.popupKey)
        assertEquals(mapOf("popupKey" to "tools"), LayoutJsonUtils.keyDefToJson(def)["longPress"])
    }
}
