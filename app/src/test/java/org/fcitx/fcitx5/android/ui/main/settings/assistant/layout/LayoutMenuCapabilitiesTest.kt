/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant.layout

import kotlinx.serialization.json.*
import org.fcitx.fcitx5.android.input.config.ConfigurableButton
import org.fcitx.fcitx5.android.input.keyboard.MacroStep
import org.fcitx.fcitx5.android.input.popup.PopupProfiles
import org.junit.Assert.*
import org.junit.Test

class LayoutMenuCapabilitiesTest {
    private val profile = PopupProfiles.validate(Json.parseToJsonElement("""{
        "schemas":{"default":{"g":{"normal":["词"],"shifted":null},"x":["private phrase"]}},
        "actions":{"theme":{"type":"app","command":"theme"}}}""").jsonObject)
    private val folder = ConfigurableButton("tools", members = listOf(
        ConfigurableButton("custom", macroSteps = listOf(MacroStep.Text("private macro")))))
    private val catalog = LayoutMenuCapabilities(profile, listOf(folder))

    @Test fun listsExposeNamesAndDetailsAreScopedToTheRequestedEntry() {
        for (type in LayoutMenuCapabilities.types) {
            val list = catalog.read(type, null)
            assertEquals(setOf("names", "type"), list.keys)
            assertFalse(list.toString().contains("private"))
        }
        val result = catalog.read("popupKeys", "g").getValue("item").jsonObject
        assertEquals("词", result.getValue("normal").jsonArray.single().jsonPrimitive.content)
        assertEquals(JsonArray(emptyList()), result["shifted"])
        assertFalse(result.toString().contains("private"))
        assertEquals(profile.definitions["actions:theme"], catalog.read("popupDefinitions", "actions:theme")["item"])
        val tools = catalog.read("toolbarContainers", "tools").getValue("item").jsonObject
        assertEquals(JsonPrimitive("toolbar_folder:tools"), tools["actionId"])
        assertFalse(tools.toString().contains("private"))
    }

    @Test fun ambiguousOrUnknownFoldersAndUnlistedSettingsAreRejected() {
        val duplicate = LayoutMenuCapabilities(profile, listOf(folder, folder))
        assertTrue(duplicate.targets.folderIds.isEmpty())
        assertTrue(runCatching { duplicate.read("toolbarContainers", "tools") }.isFailure)
        assertTrue(runCatching { catalog.read("keyboardSettings", "secrets") }.isFailure)
        assertTrue(runCatching { catalog.read("keyboardSettings", "fonts") }.isFailure)
        assertFalse(catalog.read("keyboardSettings", null)["names"]!!.jsonArray.contains(JsonPrimitive("fonts")))
        assertTrue(runCatching { catalog.read("popupKeys", "unknown") }.isFailure)
    }
}
