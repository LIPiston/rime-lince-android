/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior.dialog

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.SystemColorResourceId
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemeMonet
import org.fcitx.fcitx5.android.input.keyboard.LayoutKeyColorResolver
import org.fcitx.fcitx5.android.ui.main.settings.theme.SystemColorResourcePickerDialog
import org.fcitx.fcitx5.android.ui.main.settings.theme.ThemeColorEditorActivity
import org.fcitx.fcitx5.android.utils.settingsColor
import splitties.dimensions.dp

/** The existing key-color UI, shared with other layout color fields. Callers own their drafts. */
object KeyColorEditor {
    private const val THEME_COLOR_REF_PREFIX = "theme:"
    // Keep the original key editor's token order; resolve through the keyboard's shared resolver.
    private val themeColorTokens = listOf(
        "backgroundColor", "barColor", "keyboardColor", "keyBackgroundColor", "keyTextColor",
        "candidateTextColor", "candidateLabelColor", "candidateCommentColor",
        "altKeyBackgroundColor", "altKeyTextColor", "accentKeyBackgroundColor", "accentKeyTextColor",
        "keyPressHighlightColor", "keyShadowColor", "popupBackgroundColor", "popupTextColor",
        "spaceBarColor", "dividerColor", "clipboardEntryColor",
        "genericActiveBackgroundColor", "genericActiveForegroundColor"
    )

    fun createRow(
        context: Context,
        labelRes: Int,
        customColor: Int?,
        colorRef: String?,
        themeColor: Int,
        enabled: Boolean = true,
        onClick: () -> Unit
    ): View {
        val modeText = when {
            colorRef != null -> formatColorReferenceName(context, colorRef)
            customColor != null -> formatAndroidColorCode(customColor)
            else -> context.getString(R.string.text_keyboard_layout_key_color_mode_theme)
        }
        val resolvedColor = LayoutKeyColorResolver.resolve(context, ThemeManager.activeTheme, customColor, colorRef)
            ?: themeColor
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(8), 0, context.dp(8))
            minimumHeight = context.dp(56)
            val rippleShape = ShapeAppearanceModel.builder().setAllCornerSizes(context.dp(12).toFloat()).build()
            background = RippleDrawable(
                ColorStateList.valueOf(context.settingsColor(androidx.appcompat.R.attr.colorControlHighlight)),
                null, MaterialShapeDrawable(rippleShape).apply { fillColor = ColorStateList.valueOf(Color.WHITE) }
            )
            if (enabled) {
                setOnClickListener { onClick() }
                isClickable = true
                isFocusable = true
            } else {
                isClickable = false
                isFocusable = false
                alpha = 0.55f
            }
            addView(TextView(context).apply {
                setText(labelRes)
                textSize = 13f
                setTextColor(context.settingsColor(android.R.attr.textColorSecondary))
            }, LinearLayout.LayoutParams(context.dp(96), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = context.dp(8)
            })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    text = modeText
                    contentDescription = modeText
                    textSize = 13f
                    setSingleLine(true)
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.END
                    setTextColor(context.settingsColor(android.R.attr.textColorPrimary))
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = context.dp(8)
                })
                addView(View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = context.dp(8).toFloat()
                        setColor(resolvedColor)
                    }
                }, LinearLayout.LayoutParams(context.dp(28), context.dp(28)))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /** beforeChange snapshots pending text edits immediately before a mutation or custom-editor launch. */
    fun showOptions(
        context: Context,
        titleRes: Int,
        fieldName: String,
        customColor: Int?,
        colorRef: String?,
        fallbackColor: Int,
        launchColor: (ThemeColorEditorActivity.EditorInput) -> Unit,
        onChange: (Int?, String?) -> Unit,
        beforeChange: () -> Unit = {}
    ): AlertDialog {
        val options = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()
        options += context.getString(R.string.text_keyboard_layout_key_color_mode_theme)
        actions += {
            beforeChange()
            onChange(null, null)
        }
        options += context.getString(R.string.text_keyboard_layout_key_color_mode_custom)
        actions += {
            beforeChange()
            // Match the original launch precedence, including explicit transparent static colors.
            val current = customColor ?: resolveColorReference(context, colorRef) ?: fallbackColor
            launchColor(ThemeColorEditorActivity.EditorInput(fieldName, titleRes, current))
        }
        options += context.getString(R.string.text_keyboard_layout_key_color_mode_theme_key_pick)
        actions += { showThemeColorTokenPicker(context, colorRef, onChange, beforeChange) }
        if (ThemeMonet.supportsCustomMappingEditor(context)) {
            options += context.getString(R.string.text_keyboard_layout_key_color_mode_monet_pick)
            actions += { showMonetColorPicker(context, colorRef, onChange, beforeChange) }
        }
        return MaterialAlertDialogBuilder(context)
            .setTitle(titleRes)
            .setItems(options.toTypedArray()) { _, which -> actions.getOrNull(which)?.invoke() }
            .show()
    }

    fun resolveColorReference(context: Context, ref: String?): Int? =
        LayoutKeyColorResolver.resolve(context, ThemeManager.activeTheme, null, ref)

    fun formatColorReferenceName(context: Context, ref: String): String =
        if (ref.startsWith(THEME_COLOR_REF_PREFIX)) {
            context.getString(R.string.text_keyboard_layout_key_color_mode_theme_ref,
                formatThemeColorTokenName(ref.removePrefix(THEME_COLOR_REF_PREFIX)))
        } else {
            ref.removePrefix("system_").replace("_", " ")
        }

    fun formatAndroidColorCode(color: Int): String = String.format("#%08X", color)

    private fun formatThemeColorTokenName(token: String): String =
        token.replace(Regex("([a-z])([A-Z])"), "$1 $2")

    private fun showThemeColorTokenPicker(
        context: Context, colorRef: String?, onChange: (Int?, String?) -> Unit, beforeChange: () -> Unit
    ) {
        val currentToken = colorRef?.takeIf { it.startsWith(THEME_COLOR_REF_PREFIX) }
            ?.removePrefix(THEME_COLOR_REF_PREFIX)
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.text_keyboard_layout_key_color_mode_theme_key_pick)
            .setSingleChoiceItems(
                ThemeColorTokenPreviewAdapter(context, ThemeManager.activeTheme),
                themeColorTokens.indexOf(currentToken)
            ) { dialog, which ->
                val token = themeColorTokens.getOrNull(which) ?: return@setSingleChoiceItems
                beforeChange()
                onChange(null, "$THEME_COLOR_REF_PREFIX$token")
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showMonetColorPicker(
        context: Context, colorRef: String?, onChange: (Int?, String?) -> Unit, beforeChange: () -> Unit
    ) {
        if (!ThemeMonet.supportsCustomMappingEditor(context)) {
            Toast.makeText(context, R.string.text_keyboard_layout_key_color_monet_unavailable, Toast.LENGTH_SHORT).show()
            return
        }
        val available = SystemColorResourceId.getAvailableForSdk(Build.VERSION.SDK_INT)
        val current = colorRef?.takeUnless { it.startsWith(THEME_COLOR_REF_PREFIX) }
            ?.let(SystemColorResourceId::fromResourceName) ?: available.firstOrNull() ?: return
        SystemColorResourcePickerDialog.show(context, current,
            listener = object : SystemColorResourcePickerDialog.OnColorResourceSelectedListener {
                override fun onColorResourceSelected(resourceId: SystemColorResourceId?) {
                    resourceId ?: return
                    beforeChange()
                    onChange(null, resourceId.resourceId)
                }
            })
    }

    private class ThemeColorTokenPreviewAdapter(
        private val context: Context,
        private val theme: Theme
    ) : BaseAdapter() {
        override fun getCount(): Int = themeColorTokens.size
        override fun getItem(position: Int): Any = themeColorTokens[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
                val preview = View(context)
                val name = TextView(context).apply {
                    setTextColor(context.settingsColor(android.R.attr.textColorPrimary))
                    textSize = 14f
                }
                addView(preview, LinearLayout.LayoutParams(context.dp(20), context.dp(20)))
                addView(name, LinearLayout.LayoutParams(-2, -2).apply { marginStart = context.dp(12) })
                tag = ThemeColorTokenRowHolder(preview, name)
            }
            val holder = row.tag as ThemeColorTokenRowHolder
            val token = themeColorTokens[position]
            holder.colorPreview.background = GradientDrawable().apply {
                cornerRadius = context.dp(4).toFloat()
                setColor(LayoutKeyColorResolver.resolveThemeTokenColor(theme, token) ?: Color.TRANSPARENT)
            }
            holder.nameText.text = formatThemeColorTokenName(token)
            return row
        }
    }

    private data class ThemeColorTokenRowHolder(val colorPreview: View, val nameText: TextView)
}
