/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.config

import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.input.keyboard.MacroStep
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry
import org.junit.Assert.*
import org.junit.Test

class ButtonsLayoutConfigTest {
    @Test fun unresolvedFirstMemberKeepsTheStatusFolderAccessibleWithoutRedirectingATap() {
        val first = ConfigurableButton("custom_cleared", text = "清")
        val folder = ConfigurableButton("group", members = listOf(first, ConfigurableButton("undo")), tapFirst = true)
        val entry = StatusAreaEntry.Folder(folder, "Folder", null)
        assertNull(entry.tapTarget)
        assertEquals("清", entry.displayText)
        assertEquals("undo", entry.button.members.last().id)
    }

    @Test fun folderRetainsBindingAndNeverRedirectsAHiddenFirstAction() {
        val voice = ConfigurableButton("voice_input")
        val app = ConfigurableButton("clipboard", icon = "file:tool.png")
        val folder = ConfigurableButton("group_1", members = listOf(voice, app), tapFirst = true)
        val saved = ButtonsLayoutConfig(listOf(folder), emptyList(), kawaiiBarPosition = 27)
        val restored = Json.decodeFromString<ButtonsLayoutConfig>(Json.encodeToString(saved))
        assertEquals(saved, restored)
        assertEquals(listOf(folder), restored.displayedKawaiiBarButtons(showVoice = true))
        val visible = restored.displayedKawaiiBarButtons(showVoice = true, password = true).single()
        assertEquals(listOf(app), visible.members)
        assertFalse(visible.tapFirst)
        assertTrue(ButtonsLayoutConfig(emptyList(), listOf(folder)).displayedKawaiiBarButtons(showVoice = true).isEmpty())
    }

    @Test fun invalidMembersNeverExposeFixedControlsOrNestedFolders() {
        val button = ConfigurableButton("undo")
        val inner = ConfigurableButton("group_2", members = listOf(button))
        val folder = ConfigurableButton("group_1", members = listOf(inner, ConfigurableButton("hide_keyboard"),
            ConfigurableButton("toolbar_toggle"), ConfigurableButton("more"), button, button))
        assertEquals(listOf(button), listOf(folder).visibleButtons().single().members)
        assertTrue(listOf(folder.copy(members = listOf(inner))).visibleButtons().isEmpty())
    }

    @Test fun oldHideKeyboardButtonConfigIsIgnored() {
        val restored = UserJsonConfigStore.parser.decodeFromString<ButtonsLayoutConfig>("""
            {
              "kawaiiBarButtons": [{"id":"undo"}],
              "statusAreaButtons": [],
              "toolbarToggleButton": {"id":"toolbar_toggle"},
              "hideKeyboardButton": {"id":"hide_keyboard", "text":"旧"}
            }
        """.trimIndent())
        assertEquals(listOf("undo"), restored.kawaiiBarButtons.map { it.id })
        assertEquals(ConfigurableButton("toolbar_toggle"), restored.toolbarToggleButton)
    }

    @Test fun inputMethodOptionsIsHiddenByDefaultAndRetainsExplicitFolderBinding() {
        val defaults = ButtonsLayoutConfig.default()
        assertFalse((defaults.kawaiiBarButtons + defaults.statusAreaButtons).any { it.id == "input_method_options" })
        val options = ConfigurableButton("input_method_options", text = "设")
        val folder = ConfigurableButton("group_1", members = listOf(options, ConfigurableButton("undo")), tapFirst = true)
        val config = ButtonsLayoutConfig(listOf(folder), emptyList())
        val restored = Json.decodeFromString<ButtonsLayoutConfig>(Json.encodeToString(config))
        assertEquals(listOf(folder), restored.displayedKawaiiBarButtons())
        assertEquals(listOf(folder), restored.displayedKawaiiBarButtons(password = true))
        assertEquals(listOf(folder), restored.copy(kawaiiBarButtons = emptyList(), statusAreaButtons = listOf(folder))
            .statusAreaButtons.visibleButtons())
    }

    @Test fun removingTheDayNightControlSurvivesSavingAndReloading() {
        val config = ButtonsLayoutConfig.default().let { original ->
            original.copy(kawaiiBarButtons = original.kawaiiBarButtons.filterNot { it.id == "theme_toggle" })
        }
        val restored = Json.decodeFromString<ButtonsLayoutConfig>(Json.encodeToString(config))
        assertEquals(listOf("undo", "redo", "cursor_move", "clipboard"),
            restored.displayedKawaiiBarButtons().map { it.id })
    }

    @Test fun movingTheDayNightControlToStatusDoesNotCreateAnotherToolbarIcon() {
        val config = ButtonsLayoutConfig.default().let { original ->
            original.copy(kawaiiBarButtons = original.kawaiiBarButtons.filterNot { it.id == "theme_toggle" },
                statusAreaButtons = original.statusAreaButtons + ConfigurableButton("theme_toggle", text = "☀"))
        }
        val restored = Json.decodeFromString<ButtonsLayoutConfig>(Json.encodeToString(config))
        assertFalse(restored.displayedKawaiiBarButtons().any { it.id == "theme_toggle" })
        assertEquals(1, restored.statusAreaButtons.count { it.id == "theme_toggle" })
        assertEquals("☀", restored.statusAreaButtons.last().text)
    }

    @Test fun defaultsMatchProductToolbarAndLegacyMoreDoesNotReplaceSavedButtons() {
        assertEquals(listOf("undo", "redo", "cursor_move", "clipboard"),
            ButtonsLayoutConfig.default().displayedKawaiiBarButtons().map { it.id })
        assertEquals(listOf("undo", "redo", "cursor_move", "clipboard"),
            ButtonsLayoutConfig.default().displayedKawaiiBarButtons(showVoice = true).map { it.id })
        assertEquals(listOf("voice_input", "theme", "floating_toggle", "adjust_size", "one_handed_keyboard", "reload_config", "split_keyboard"),
            ButtonsLayoutConfig.default().statusAreaButtons.map { it.id })
        assertNull(ButtonsLayoutConfig.default().kawaiiBarPosition)
        val configured = listOf(ConfigurableButton("clipboard", text = "剪"), ConfigurableButton("theme_toggle", text = "☀"))
        val config = ButtonsLayoutConfig(configured + ConfigurableButton("more"), emptyList())
        assertEquals(configured, config.displayedKawaiiBarButtons())
        assertTrue(config.copy(kawaiiBarButtons = emptyList()).displayedKawaiiBarButtons().isEmpty())
    }

    @Test fun legacyButtonsLayoutAddsAdjustSizeToTheEndOfTheStatusMenu() {
        val legacy = UserJsonConfigStore.parser.decodeFromString<ButtonsLayoutConfig>("""
            {
              "kawaiiBarButtons": [{"id":"undo"}, {"id":"custom_top", "text":"顶"}],
              "statusAreaButtons": [
                {"id":"theme", "text":"主题"},
                {"id":"custom_menu", "text":"自定义"},
                {"id":"one_handed_keyboard"}
              ]
            }
        """.trimIndent())

        val restored = ToolbarLayout.decode(ToolbarLayout.encode(legacy), legacy)

        assertFalse(legacy.statusAreaButtons.any { it.id == "adjust_size" })
        assertEquals(legacy.kawaiiBarButtons, restored.kawaiiBarButtons)
        assertEquals(legacy.statusAreaButtons + ConfigurableButton("adjust_size"), restored.statusAreaButtons)
    }

    @Test fun explicitAdjustSizePlacementIsRetainedDuringToolbarNormalization() {
        val config = ButtonsLayoutConfig(
            kawaiiBarButtons = listOf(ConfigurableButton("adjust_size"), ConfigurableButton("undo")),
            statusAreaButtons = listOf(ConfigurableButton("custom_menu"))
        )

        val restored = ToolbarLayout.decode(ToolbarLayout.encode(config), config)

        assertEquals(config.kawaiiBarButtons, restored.kawaiiBarButtons)
        assertEquals(config.statusAreaButtons, restored.statusAreaButtons)
    }

    @Test fun toolbarLayoutMovesButtonsBetweenSectionsAndExchangesWhenFull() {
        val defaults = ButtonsLayoutConfig.default()
        val movedToMenu = ToolbarLayout.move(defaults, "clipboard", false, 0)
        assertEquals("cursor_move", movedToMenu.kawaiiBarButtons.last().id)
        assertEquals("clipboard", movedToMenu.statusAreaButtons.first().id)

        val full = defaults.copy(
            kawaiiBarButtons = defaults.kawaiiBarButtons + ConfigurableButton("voice_input"),
            statusAreaButtons = defaults.statusAreaButtons.filterNot { it.id == "voice_input" }
        )
        val exchanged = ToolbarLayout.move(full, "theme", true, 1)
        assertEquals("theme", exchanged.kawaiiBarButtons[1].id)
        assertEquals("redo", exchanged.statusAreaButtons.first().id)
    }

    @Test fun toolbarLayoutReordersWithinEachSection() {
        val defaults = ButtonsLayoutConfig.default()
        val moved = ToolbarLayout.move(defaults, "clipboard", true, 0)
        assertEquals(listOf("clipboard", "undo", "redo", "cursor_move"),
            moved.kawaiiBarButtons.map { it.id })
        val menu = ToolbarLayout.move(defaults, "reload_config", false, 0)
        assertEquals("reload_config", menu.statusAreaButtons.first().id)
    }

    @Test fun toolbarLayoutTreatsDropIndexAsAnInsertionGapInBothDirections() {
        val defaults = ButtonsLayoutConfig.default()
        val movedBack = ToolbarLayout.move(defaults, "redo", true, 0)
        assertEquals(listOf("redo", "undo", "cursor_move", "clipboard"),
            movedBack.kawaiiBarButtons.map { it.id })

        val movedToEnd = ToolbarLayout.move(defaults, "undo", true, defaults.kawaiiBarButtons.size)
        assertEquals(listOf("redo", "cursor_move", "clipboard", "undo"),
            movedToEnd.kawaiiBarButtons.map { it.id })

        val menuToEnd = ToolbarLayout.move(defaults, "theme", false, defaults.statusAreaButtons.size)
        assertEquals("theme", menuToEnd.statusAreaButtons.last().id)
    }

    @Test fun toolbarLayoutMapsVisibleDropGapsAcrossHiddenButtonsById() {
        val config = ButtonsLayoutConfig.default()
        val visibleToolbarIds = config.kawaiiBarButtons.map { it.id }
        assertEquals(0, ToolbarLayout.insertionIndex(config.kawaiiBarButtons, visibleToolbarIds, 0))
        assertEquals(4, ToolbarLayout.insertionIndex(config.kawaiiBarButtons, visibleToolbarIds, visibleToolbarIds.size))

        val visibleMenuIds = listOf("theme", "adjust_size", "split_keyboard")
        assertEquals(3, ToolbarLayout.insertionIndex(config.statusAreaButtons, visibleMenuIds, 1))
        assertEquals(7, ToolbarLayout.insertionIndex(config.statusAreaButtons, visibleMenuIds, visibleMenuIds.size))
    }

    @Test fun toolbarLayoutKeepsConfiguredFoldersMacrosAndFixedControls() {
        val folderMember = ConfigurableButton("clipboard", icon = "file:folder.png")
        val folder = ConfigurableButton(
            "custom_folder",
            label = "常用",
            members = listOf(folderMember),
            tapFirst = true
        )
        val macro = ConfigurableButton(
            "custom_macro",
            text = "宏",
            macroSteps = listOf(MacroStep.Text("自定义"))
        )
        val toolbarToggle = ConfigurableButton("toolbar_toggle", icon = "file:menu.png")
        val config = ButtonsLayoutConfig(
            kawaiiBarButtons = listOf(folder),
            statusAreaButtons = listOf(macro, ConfigurableButton("undo")),
            toolbarToggleButton = toolbarToggle
        )

        val reordered = ToolbarLayout.reorder(
            config,
            top = listOf("custom_macro", "custom_folder"),
            menu = listOf("undo")
        )
        assertEquals(listOf("custom_macro", "custom_folder"), reordered.kawaiiBarButtons.map { it.id })
        assertEquals(macro, reordered.kawaiiBarButtons.first())
        assertEquals(folder, reordered.kawaiiBarButtons.last())
        assertEquals(toolbarToggle, reordered.toolbarToggleButton)

        val restored = ToolbarLayout.decode(ToolbarLayout.encode(reordered), config)
        assertEquals(reordered, restored)
        val movedConfig = ToolbarLayout.decode("custom_folder|custom_macro,undo", config)
        assertEquals(folder, movedConfig.kawaiiBarButtons.single())
        assertEquals(macro, movedConfig.statusAreaButtons.first())

        val moved = ToolbarLayout.move(config, "custom_macro", toBar = true, index = 0)
        assertEquals(macro, moved.kawaiiBarButtons.first())
        assertEquals("自定义", (moved.kawaiiBarButtons.first().macroSteps!!.single() as MacroStep.Text).text)
    }

    @Test fun movingFromToolbarToMenuUsesTheMenuDropIndex() {
        val moved = ToolbarLayout.move(ButtonsLayoutConfig.default(), "undo", toBar = false, index = 2)
        assertEquals(listOf("voice_input", "theme", "undo"),
            moved.statusAreaButtons.take(3).map { it.id })
    }

    @Test fun retiredButtonsDisappearWithoutRedirectingFolderTapOrRewritingSavedData() {
        val old = ConfigurableButton("random_theme")
        val native = ConfigurableButton("clipboard")
        val folder = ConfigurableButton("group_1", members = listOf(old, native), tapFirst = true)
        val saved = ButtonsLayoutConfig(listOf(folder), emptyList())
        val visible = saved.displayedKawaiiBarButtons().single()
        assertEquals(listOf(native), visible.members)
        assertFalse(visible.tapFirst)
        assertEquals(listOf(old, native), saved.kawaiiBarButtons.single().members)
    }

    @Test fun retiredFontEditorDoesNotChangeOrRedirectSavedFolders() {
        val old = ConfigurableButton("edit_fontset")
        val native = ConfigurableButton("clipboard")
        val folder = ConfigurableButton("group_1", members = listOf(old, native), tapFirst = true)
        val saved = ButtonsLayoutConfig(listOf(old, folder), emptyList())
        val visible = saved.displayedKawaiiBarButtons().single()
        assertEquals(listOf(native), visible.members)
        assertFalse(visible.tapFirst)
        assertEquals(listOf(old, folder), saved.kawaiiBarButtons)
    }

}
