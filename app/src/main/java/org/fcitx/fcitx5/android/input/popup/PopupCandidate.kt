/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.popup

import android.content.Context
import kotlinx.serialization.json.*
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.action.ButtonAction
import org.fcitx.fcitx5.android.input.config.ButtonsLayoutConfig
import org.fcitx.fcitx5.android.input.config.ConfigProviders
import org.fcitx.fcitx5.android.input.config.ConfigurableButton
import org.fcitx.fcitx5.android.input.config.includingMembers
import org.fcitx.fcitx5.android.input.config.visibleButtons
import org.fcitx.fcitx5.android.input.keyboard.KeyAction
import org.fcitx.fcitx5.android.input.keyboard.MacroAction
import org.fcitx.fcitx5.android.input.keyboard.MacroStep
import org.fcitx.fcitx5.android.input.voice.js.JsAppButtonBinding
import org.fcitx.fcitx5.android.input.voice.js.JsAppCommand
import org.fcitx.fcitx5.android.input.voice.js.JsAppSelection
import org.fcitx.fcitx5.android.ui.main.settings.behavior.utils.LayoutJsonUtils

internal const val FOLDER_PREFIX = "toolbar_folder:"

internal fun toolbarButtons(password: Boolean = false): List<ConfigurableButton> {
    val config = ConfigProviders.readButtonsLayoutConfig<ButtonsLayoutConfig>()?.value ?: ButtonsLayoutConfig.default()
    return config.kawaiiBarButtons.visibleButtons(password) + config.statusAreaButtons.visibleButtons(password)
}

/** One lookup per open menu or editor, and none for character-only presets. */
internal class PopupButtonCatalog {
    private val buttons by lazy { toolbarButtons() }
    private val members by lazy { buttons.includingMembers().associateBy { it.id } }
    private val apps by lazy { JsAppSelection.available().map { (spec, app) -> spec.id to app } }

    fun lookup(id: String): ConfigurableButton? {
        if (id.startsWith(FOLDER_PREFIX)) {
            return buttons.singleOrNull { it.isFolder && it.id == id.removePrefix(FOLDER_PREFIX) }
        }
        val resolved = if (id.startsWith(JsAppCommand.PREFIX)) {
            val target = JsAppCommand.resolve(id, apps) ?: return null
            JsAppButtonBinding.encode(target.pluginId, target.appId) ?: return null
        } else id
        val member = members[resolved] ?: ConfigurableButton(resolved)
        if (!member.label.isNullOrBlank()) return member
        val target = JsAppButtonBinding.decode(resolved) ?: return member
        val app = apps.firstOrNull { (plugin, app) -> plugin == target.pluginId && app.id == target.appId }
        return member.copy(label = app?.second?.label ?: target.appId)
    }
}

internal data class PopupCandidate(
    val label: String?,
    val action: KeyAction? = null,
    val icon: String? = null
) {
    private val step get() = (action as? MacroAction)?.steps?.singleOrNull()

    fun caption(context: Context, catalog: PopupButtonCatalog): String {
        label?.let { return it }
        return when (val single = step) {
            is MacroStep.AppAction -> {
                val id = single.id
                catalog.lookup(id)?.label ?: ButtonAction.fromId(id)?.let { context.getString(it.defaultLabelRes) }
                    ?: id.substringAfter(':')
            }
            is MacroStep.Text -> single.text
            is MacroStep.Edit -> context.getString(editLabels.getValue(single.action))
            else -> context.getString(R.string.popup_macro_label)
        }
    }

    fun button(catalog: PopupButtonCatalog): ConfigurableButton? {
        if (label != null && icon == null) return null
        val config = (step as? MacroStep.AppAction)?.let { catalog.lookup(it.id)?.cover }
            ?: return icon?.let { ConfigurableButton("", icon = it) }
        return if (icon == null) config else config.copy(icon = icon, text = null)
    }
}

private val editLabels = mapOf(
    "copy" to R.string.macro_editor_action_copy, "cut" to R.string.macro_editor_action_cut,
    "paste" to R.string.macro_editor_action_paste, "selectAll" to R.string.macro_editor_action_select_all,
    "undo" to R.string.macro_editor_action_undo, "redo" to R.string.macro_editor_action_redo
)

internal fun PopupProfiles.candidate(value: JsonElement): PopupCandidate {
    if (value is JsonPrimitive) {
        require(value.isString && value.content.isNotEmpty())
        return PopupCandidate(value.content)
    }
    val entry = value.jsonObject
    val reference = entry.popupString("ref")
    val item = if (reference == null) entry else {
        val key = definitions.getValue("keys:$reference").jsonObject
        val tap = key["tap"] ?: key
        val expression = if (tap is JsonObject) tap else JsonObject(mapOf("action" to tap))
        JsonObject(key.filterKeys { it == "icon" || it == "label" } + expression + (entry - "ref"))
    }
    val label = item.popupString("label")?.takeIf { it.isNotBlank() }
    val icon = item.popupString("icon")?.let { name ->
        val resource = (definitions["icons:$name"] as? JsonPrimitive)?.content ?: name
        require(resource.matches(Regex("[a-zA-Z0-9_.-]+|file:button_icons/[a-zA-Z0-9_-]+\\.[a-zA-Z0-9]+")))
        resource
    }
    if (item.popupString("type") == "text" || ("text" in item && "type" !in item)) {
        val text = requireNotNull(item.popupString("text")?.takeIf { it.isNotEmpty() })
        return PopupCandidate(label ?: text, KeyAction.CommitAction(text), icon)
    }
    val macro = item["macro"]
    val steps = when {
        macro is JsonPrimitive -> definitions.getValue("macros:${macro.content}").jsonArray
        macro != null -> macro.jsonArray
        "actions" in item -> item.getValue("actions").jsonArray
        "action" in item && item.popupString("type") != "edit" -> listOf(item.getValue("action"))
        else -> listOf(item)
    }
    require(steps.isNotEmpty())
    // Do not run a prefix of an invalid chain, in particular a select-all before a missing tool.
    return PopupCandidate(label, MacroAction(steps.map(::popupStep)), icon)
}

private fun PopupProfiles.popupStep(step: JsonElement): MacroStep {
    // Action references resolve exactly once. Only the candidate itself can name a macro.
    val obj = if (step is JsonPrimitive) definitions.getValue("actions:${step.content}").jsonObject else step.jsonObject
    val parsed = LayoutJsonUtils.parseMacroStep(obj)
    when (parsed) {
        is MacroStep.AppAction -> require(ButtonAction.fromId(parsed.id) != null ||
            JsAppCommand.parse(parsed.id) != null || parsed.id in setOf("addon_list", "edit_buttons", "split_keyboard_calibration", "web_editor_bridge") ||
            (parsed.id.startsWith(FOLDER_PREFIX) && parsed.id.removePrefix(FOLDER_PREFIX).isNotBlank()))
        is MacroStep.Edit -> require(parsed.action in editLabels && ("action" in obj || "command" in obj))
        is MacroStep.Text -> require(!obj.popupString("text").isNullOrEmpty())
        is MacroStep.Tap -> require(parsed.keys.isNotEmpty())
        is MacroStep.Down -> require(parsed.keys.isNotEmpty())
        is MacroStep.Up -> require(parsed.keys.isNotEmpty())
        is MacroStep.Shortcut -> require(parsed.modifiers.isNotEmpty())
        is MacroStep.LayerSwitch -> require(obj.popupString("mode")?.lowercase() in setOf("to", "back", "osl") &&
            (parsed.mode == KeyAction.LayerSwitchMode.BACK || obj.popupString("target") != null))
    }
    return parsed
}
