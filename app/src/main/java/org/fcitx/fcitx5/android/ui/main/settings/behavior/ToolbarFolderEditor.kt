/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.bar.ui.idle.bindFolderMemberIcon
import org.fcitx.fcitx5.android.input.config.ConfigurableButton
import org.fcitx.fcitx5.android.utils.settingsColor
import splitties.dimensions.dp

/** Use the same keyboard colors and icon resolution as the long-press and folder popups. */
internal fun Context.toolbarIconPreview(sizeDp: Int): ToolButton {
    val keyboardTheme = ThemeManager.activeTheme
    return ToolButton(this, 0, keyboardTheme, barStyle = true).apply {
        isEnabled = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ColorUtils.setAlphaComponent(keyboardTheme.barColor, 255))
        }
        applyToolbarScale(1f, sizeDp)
        layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)).apply { marginEnd = dp(8) }
    }
}

internal fun Context.showToolbarFolderEditor(
    folder: ConfigurableButton,
    displayName: (ConfigurableButton) -> String,
    replace: (List<ConfigurableButton>) -> Unit
) {
    val members = folder.members.toMutableList()
    val extracted = mutableListOf<ConfigurableButton>()
    val name = TextInputEditText(this).apply {
        setHint(R.string.toolbar_folder_name)
        setText(folder.label)
        setSingleLine()
    }
    val tapFirst = CheckBox(this).apply {
        setText(R.string.toolbar_folder_first)
        isChecked = folder.tapFirst
        minHeight = dp(48)
    }
    val rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun render() {
        rows.removeAllViews()
        members.forEachIndexed { index, member ->
            val label = displayName(member)
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(toolbarIconPreview(40).apply { bindFolderMemberIcon(member) })
            row.addView(TextView(this).apply {
                text = label
                textSize = 14f
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            fun move(delta: Int, icon: Int, description: Int) {
                row.addView(ImageButton(this).apply {
                    setImageResource(icon)
                    setColorFilter(settingsColor(android.R.attr.textColorPrimary))
                    setBackgroundResource(android.R.color.transparent)
                    contentDescription = "${getString(description)} $label"
                    isEnabled = index + delta in members.indices
                    alpha = if (isEnabled) 1f else 0.25f
                    setOnClickListener {
                        members.add(index + delta, members.removeAt(index))
                        render()
                    }
                }, dp(48), dp(48))
            }
            move(-1, R.drawable.ic_baseline_arrow_upward_24, R.string.toolbar_button_previous)
            move(1, R.drawable.ic_baseline_arrow_downward_24, R.string.toolbar_button_next)
            row.addView(MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                setText(R.string.toolbar_folder_extract)
                minWidth = dp(56)
                minimumWidth = minWidth
                setPadding(dp(4), 0, dp(4), 0)
                isEnabled = members.size > 1
                setOnClickListener {
                    extracted.add(members.removeAt(index))
                    render()
                }
            })
            rows.addView(row)
        }
        tapFirst.isEnabled = members.size > 1
        name.isEnabled = members.size > 1
    }
    render()
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), 0)
        addView(name)
        addView(tapFirst)
        addView(rows)
    }
    MaterialAlertDialogBuilder(this)
        .setTitle(R.string.toolbar_folder_edit)
        .setView(ScrollView(this).apply { addView(content) })
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.ok) { _, _ ->
            val result = if (members.size == 1) members.single() else folder.copy(
                label = name.text.toString().trim().ifEmpty { getString(R.string.toolbar_folder) },
                members = members.toList(), tapFirst = tapFirst.isChecked)
            replace(listOf(result) + extracted)
        }
        .show()
}
