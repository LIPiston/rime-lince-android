/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.app.Activity
import android.content.Intent
import android.widget.LinearLayout
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.serialization.json.*
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.action.ButtonAction
import org.fcitx.fcitx5.android.input.keyboard.MacroAction
import org.fcitx.fcitx5.android.input.keyboard.MacroStep
import org.fcitx.fcitx5.android.input.popup.*
import org.fcitx.fcitx5.android.ui.main.settings.behavior.dialog.MacroEditorDialogFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.utils.LayoutJsonUtils
import org.fcitx.fcitx5.android.utils.parcelable
import splitties.dimensions.dp

internal class PopupCandidatePicker(private val activity: PopupEditorActivity) {
    private var onMacro: ((JsonElement) -> Unit)? = null

    fun register() {
        activity.supportFragmentManager.setFragmentResultListener(
            MacroEditorDialogFragment.RESULT_REQUEST_KEY, activity
        ) { _, result ->
            val callback = onMacro
            onMacro = null
            if (result.getInt(MacroEditorDialogFragment.RESULT_CODE) != Activity.RESULT_OK) return@setFragmentResultListener
            val intent = result.parcelable<Intent>(MacroEditorDialogFragment.RESULT_DATA)
            val json = intent?.getStringExtra(MacroEditorDialogFragment.EXTRA_MACRO_RESULT_JSON) ?: return@setFragmentResultListener
            val steps = Json.decodeFromString<List<MacroStep>>(json)
            if (steps.isNotEmpty()) callback?.invoke(LayoutJsonUtils.macroActionToJson(MacroAction(steps)))
        }
    }

    fun choose(save: (JsonElement) -> Unit) {
        val choices = listOf(R.string.popup_text, R.string.popup_app, R.string.popup_plugin,
            R.string.popup_toolbar, R.string.popup_macro)
        MaterialAlertDialogBuilder(activity).setTitle(R.string.popup_editor_add_candidate)
            .setItems(choices.map { activity.getString(it) }.toTypedArray()) { _, index ->
                when (choices[index]) {
                    R.string.popup_text -> editText("", "", save)
                    R.string.popup_app -> {
                        val actions = ButtonAction.allActions.distinctBy { it.id }
                        val labels = actions.map { activity.getString(it.defaultLabelRes) }
                        MaterialAlertDialogBuilder(activity).setTitle(R.string.popup_app)
                            .setItems(labels.toTypedArray()) { _, which -> save(app(actions[which].id)) }.show()
                    }
                    R.string.popup_plugin -> activity.selectJsApp { save(app(it.id)) }
                    R.string.popup_toolbar -> chooseToolbar(save)
                    R.string.popup_macro -> editMacro(null, save)
                }
            }.show()
    }

    private fun app(id: String) = buildJsonObject { put("type", "app"); put("id", id) }

    private fun chooseToolbar(save: (JsonElement) -> Unit) {
        val folders = toolbarButtons().filter { it.isFolder }
        val labels = listOf(activity.getString(R.string.popup_open_toolbar)) + folders.map { folder ->
            val title = folder.label ?: folder.members.joinToString("、") { member ->
                member.label ?: ButtonAction.fromId(member.id)?.let { activity.getString(it.defaultLabelRes) } ?: member.id
            }
            activity.getString(R.string.popup_folder_label, title)
        }
        MaterialAlertDialogBuilder(activity).setTitle(R.string.popup_toolbar)
            .setItems(labels.toTypedArray()) { _, which ->
                save(buildJsonObject {
                    put("type", "app")
                    put("command", "expand_toolbar")
                    if (which > 0) put("container", folders[which - 1].id)
                })
            }.show()
    }

    fun edit(item: JsonElement, save: (JsonElement) -> Unit) {
        if (item is JsonPrimitive) return editText(item.content, "", save)
        val obj = item.jsonObject
        val label = obj.popupString("label").orEmpty()
        obj.popupString("text")?.let { return editText(it, label, save, obj) }
        val edit = TextInputEditText(activity).apply {
            hint = activity.getString(R.string.popup_label)
            setText(label)
        }
        val dialog = MaterialAlertDialogBuilder(activity).setTitle(R.string.edit).setView(edit)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val next = edit.text.toString().trim()
                save(JsonObject(if (next.isEmpty()) obj - "label" else obj + ("label" to JsonPrimitive(next))))
            }.setNegativeButton(android.R.string.cancel, null)
        val steps = (obj["macro"] ?: obj["actions"]) as? JsonArray
        if (steps != null && steps.all { it is JsonObject }) {
            dialog.setNeutralButton(R.string.popup_macro) { _, _ -> editMacro(obj, save) }
        } else dialog.setNeutralButton(R.string.popup_reselect) { _, _ -> choose(save) }
        dialog.show()
    }

    private fun editText(text: String, label: String, save: (JsonElement) -> Unit, original: JsonObject? = null) {
        val content = TextInputEditText(activity).apply {
            hint = activity.getString(R.string.popup_editor_candidate_input_hint)
            setText(text)
            setSelection(text.length)
        }
        val caption = TextInputEditText(activity).apply {
            hint = activity.getString(R.string.popup_label)
            setText(label)
        }
        val fields = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), 0, dp(20), 0)
            addView(content)
            addView(caption)
        }
        MaterialAlertDialogBuilder(activity).setTitle(R.string.popup_text).setView(fields)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val value = content.text.toString()
                val title = caption.text.toString().trim()
                if (value.isNotEmpty()) save(if (title.isEmpty() && original == null) JsonPrimitive(value) else buildJsonObject {
                    original?.forEach { (key, field) -> if (key != "label") put(key, field) }
                    put("type", "text")
                    put("text", value)
                    if (title.isNotEmpty()) put("label", title)
                })
            }.setNeutralButton(R.string.popup_reselect) { _, _ -> choose(save) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun editMacro(item: JsonObject?, save: (JsonElement) -> Unit) {
        val steps = item?.let { LayoutJsonUtils.parseMacroAction(it).steps }.orEmpty()
        onMacro = { macro ->
            val label = item?.popupString("label") ?: activity.getString(R.string.popup_macro_label)
            save(JsonObject(item.orEmpty() - "actions" + macro.jsonObject + ("label" to JsonPrimitive(label))))
        }
        val intent = Intent().apply {
            putExtra(MacroEditorDialogFragment.EXTRA_MACRO_STEPS_JSON, Json.encodeToString(steps))
            putExtra(MacroEditorDialogFragment.EXTRA_EVENT_TYPE, activity.getString(R.string.popup_macro))
        }
        MacroEditorDialogFragment.newInstance(intent).show(activity.supportFragmentManager, MacroEditorDialogFragment.TAG)
    }
}
