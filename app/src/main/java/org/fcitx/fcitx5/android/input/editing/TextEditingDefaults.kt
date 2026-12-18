/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.editing

/** Editable copy of the complete panel; the legacy text_editor bottom bar is independent. */
internal object TextEditingDefaults {
    const val NAME = "editor"

    fun editorTarget(entries: Collection<String>, preference: String): String {
        val selected = preference.trim()
        if (selected != TextEditingLayoutResolver.BUILTIN) {
            if (selected in entries) return selected
            TextEditingLayoutResolver.autoDetect(entries, listOf("rime", "default"))?.let { return it }
        }
        // Editing the built-in panel creates a draft, never overwrites an existing layout.
        return sequenceOf(NAME, "文本编辑", "编辑布局")
            .plus(generateSequence(1) { it + 1 }.map { "editor_$it" })
            .first { it !in entries }
    }

    fun rows(): List<List<Map<String, Any?>>> {
        fun key(type: String, label: String, column: Int, span: Int = 1,
                height: Int = 1, extra: Map<String, Any?> = emptyMap()) = mapOf(
            "type" to type, "label" to label, "column" to column,
            "columnSpan" to span, "rowSpan" to height,
            "weight" to span / 5f
        ) + extra
        fun nav(label: String, sym: String, col: Int, height: Int = 1) =
            key("NumPadKey", label, col, height = height, extra = mapOf("sym" to sym))
        fun edit(label: String, action: String, col: Int) = key("MacroKey", label, col,
            extra = mapOf("tap" to mapOf("macro" to listOf(mapOf("type" to "edit", "action" to action)))))
        return listOf(
            listOf(nav("左", "Left", 0, 3), nav("上", "Up", 1), nav("右", "Right", 2, 3),
                edit("全选", "selectAll", 3), edit("剪切", "cut", 4)),
            listOf(edit("选择", "toggleSelection", 1), edit("复制", "copy", 3), edit("粘贴", "paste", 4)),
            listOf(nav("下", "Down", 1), nav("行首", "Home", 3), nav("行尾", "End", 4)),
            listOf(key("LayoutSwitchKey", "ABC", 0, extra = mapOf("subLabel" to "Text")),
                key("MiniSpaceKey", "空格", 1, 2), key("BackspaceKey", "", 3), key("ReturnKey", "", 4))
        )
    }
}
