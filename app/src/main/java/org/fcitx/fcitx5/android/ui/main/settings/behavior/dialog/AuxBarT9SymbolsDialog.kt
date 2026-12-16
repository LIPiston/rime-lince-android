/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior.dialog

import android.app.Dialog
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.keyboard.AuxBarConfig
import org.fcitx.fcitx5.android.input.keyboard.AuxBarT9Config
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorUi
import org.fcitx.fcitx5.android.ui.main.settings.theme.ThemeColorEditorActivity
import splitties.dimensions.dp

/** Private draft, including when the existing color editor Activity temporarily covers the dialog. */
internal class AuxBarT9SymbolsDialog : DialogFragment() {
    private var symbolsText = ""
    private data class ColorDraft(var color: Int? = null, var reference: String? = null)
    private enum class ColorField(
        val valueKey: String, val referenceKey: String, val editorField: String,
        val titleRes: Int, val buttonTag: String
    ) {
        TEXT(TEXT_COLOR, TEXT_REF, "aux_t9_text",
            R.string.text_keyboard_layout_key_text_color, TEXT_BUTTON_TAG),
        BACKGROUND(BACKGROUND_COLOR, BACKGROUND_REF, "aux_t9_background",
            R.string.text_keyboard_layout_key_background_color, BACKGROUND_BUTTON_TAG),
        SHADOW(SHADOW_COLOR, SHADOW_REF, "aux_t9_shadow",
            R.string.text_keyboard_layout_key_shadow_color, SHADOW_BUTTON_TAG)
    }
    private val colors = ColorField.entries.associateWith { ColorDraft() }
    private var symbolsInput: TextInputEditText? = null
    private var colorRows: LinearLayout? = null
    private val colorEditor = registerForActivityResult(ThemeColorEditorActivity.Contract()) { result ->
        val field = ColorField.entries.firstOrNull { it.editorField == result?.fieldName }
        if (result != null && field != null) {
            colors.getValue(field).apply {
                color = result.color
                reference = null
            }
            renderColorRows()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val draft = savedInstanceState ?: requireArguments()
        symbolsText = draft.getString(SYMBOLS_TEXT).orEmpty()
        ColorField.entries.forEach { field ->
            colors.getValue(field).apply {
                color = if (draft.containsKey(field.valueKey)) draft.getInt(field.valueKey) else null
                reference = draft.getString(field.referenceKey)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(SYMBOLS_TEXT, symbolsInput?.text?.toString() ?: symbolsText)
        writeColors(outState)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(16), context.dp(8), context.dp(16), context.dp(8))
        }
        content.addView(TextView(context).apply {
            setText(R.string.text_keyboard_layout_aux_bar_t9_symbols_hint)
        })
        val symbols = TextInputEditText(context).apply {
            tag = SYMBOLS_INPUT_TAG
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = Gravity.TOP or Gravity.START
            minLines = 5
            maxLines = 10
            setHorizontallyScrolling(false)
            setText(symbolsText)
            contentDescription = context.getString(R.string.text_keyboard_layout_aux_bar_t9_symbols_title)
        }
        symbolsInput = symbols
        content.addView(TextInputLayout(context).apply {
            hint = context.getString(R.string.text_keyboard_layout_aux_bar_t9_symbols_title)
            addView(
                symbols,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        })
        val rows = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(12), context.dp(4), context.dp(12), context.dp(4))
        }
        colorRows = rows
        renderColorRows()
        content.addView(EditorUi.card(context, rows), LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = context.dp(12)
        })
        return MaterialAlertDialogBuilder(context)
            .setTitle(R.string.text_keyboard_layout_aux_bar_t9_symbols_title)
            .setView(ScrollView(context).apply { addView(content) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val result = Bundle(requireArguments()).apply {
                    putStringArrayList(SYMBOLS, ArrayList(AuxBarT9Config.parseSymbols(symbols.text?.toString().orEmpty())))
                    writeColors(this)
                }
                parentFragmentManager.setFragmentResult(RESULT_KEY, result)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
    }

    private fun writeColors(bundle: Bundle) {
        ColorField.entries.forEach { field ->
            val value = colors.getValue(field)
            bundle.remove(field.valueKey)
            value.color?.let { bundle.putInt(field.valueKey, it) }
            bundle.putString(field.referenceKey, value.reference)
        }
    }

    private fun renderColorRows() {
        val rows = colorRows ?: return
        val context = requireContext()
        val theme = ThemeManager.activeTheme
        rows.removeAllViews()
        ColorField.entries.forEach { field ->
            val value = colors.getValue(field)
            val fallback = when (field) {
                ColorField.TEXT -> theme.keyTextColor
                ColorField.BACKGROUND -> requireArguments().getInt(THEME_BACKGROUND)
                ColorField.SHADOW -> theme.keyShadowColor
            }
            rows.addView(KeyColorEditor.createRow(context,
                field.titleRes, value.color, value.reference, fallback,
                onClick = {
                    KeyColorEditor.showOptions(context,
                        field.titleRes, field.editorField, value.color, value.reference, fallback,
                        launchColor = { colorEditor.launch(it) },
                        onChange = { color, ref ->
                            value.color = color
                            value.reference = ref
                            renderColorRows()
                        })
                }).apply { tag = field.buttonTag }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    override fun onDestroyView() {
        symbolsText = symbolsInput?.text?.toString() ?: symbolsText
        symbolsInput = null
        colorRows = null
        super.onDestroyView()
    }

    companion object {
        const val SYMBOLS_INPUT_TAG = "aux_t9_symbols_input"
        const val TEXT_BUTTON_TAG = "aux_t9_text_button"
        const val BACKGROUND_BUTTON_TAG = "aux_t9_background_button"
        const val SHADOW_BUTTON_TAG = "aux_t9_shadow_button"
        const val RESULT_KEY = "aux_t9_symbols_result"
        const val ENTRY = "entry"
        const val PROFILE = "profile"
        const val SYMBOLS = "symbols"
        const val BACKGROUND_COLOR = "background_color"
        const val BACKGROUND_REF = "background_color_ref"
        const val TEXT_COLOR = "text_color"
        const val TEXT_REF = "text_color_ref"
        const val SHADOW_COLOR = "shadow_color"
        const val SHADOW_REF = "shadow_color_ref"
        const val BAR_DRAFT = "bar_draft"
        private const val TAG = "aux_t9_symbols_dialog"
        private const val SYMBOLS_TEXT = "symbols_text"
        private const val THEME_BACKGROUND = "theme_background"

        fun show(
            activity: FragmentActivity,
            config: AuxBarT9Config,
            themeBackground: Int,
            entry: String,
            profile: String,
            barConfig: AuxBarConfig? = null
        ): AlertDialog {
            val manager = activity.supportFragmentManager
            val existing = manager.findFragmentByTag(TAG) as? AuxBarT9SymbolsDialog
            if (existing != null) return existing.requireDialog() as AlertDialog
            val fragment = AuxBarT9SymbolsDialog().apply {
                arguments = Bundle().apply {
                    putString(ENTRY, entry)
                    putString(PROFILE, profile)
                    putString(SYMBOLS_TEXT, config.symbols.joinToString("\n"))
                    config.backgroundColor?.let { putInt(BACKGROUND_COLOR, it) }
                    putString(BACKGROUND_REF, config.backgroundColorRef)
                    config.textColor?.let { putInt(TEXT_COLOR, it) }
                    putString(TEXT_REF, config.textColorRef)
                    config.shadowColor?.let { putInt(SHADOW_COLOR, it) }
                    putString(SHADOW_REF, config.shadowColorRef)
                    putInt(THEME_BACKGROUND, themeBackground)
                    barConfig?.let { bar -> putBundle(BAR_DRAFT, Bundle().apply {
                        putString("position", bar.position.name)
                        putFloat("size", bar.sizePercent)
                        putFloat("count", bar.tabVisibleCount)
                        putBoolean("pin", bar.pinLastKey)
                        putString("filter", bar.filterMode.value)
                    }) }
                }
            }
            fragment.showNow(manager, TAG)
            return fragment.requireDialog() as AlertDialog
        }
    }
}
