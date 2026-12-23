/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.config

import org.fcitx.fcitx5.android.data.prefs.AppPrefs

/** Only the two ordered ID lists are user editable. Keep legacy JSON intact for old macros. */
internal object ToolbarLayout {
    const val LIMIT = 5
    private val defaults = ButtonsLayoutConfig.default()
    private val tools = (defaults.kawaiiBarButtons + defaults.statusAreaButtons).associateBy { it.id }

    fun load(): ButtonsLayoutConfig {
        val saved = AppPrefs.getInstance().internal.toolbarOrder.getValue()
        if ('|' in saved) return decode(saved)
        val legacy = ConfigProviders.readButtonsLayoutConfig<ButtonsLayoutConfig>()?.value ?: return defaults
        val top = legacy.kawaiiBarButtons.map { it.id }.toMutableList()
        if (top.size < LIMIT && "voice_input" !in top) top += "voice_input"
        return normalize(top, legacy.statusAreaButtons.map { it.id })
    }

    fun encode(layout: ButtonsLayoutConfig) = layout.kawaiiBarButtons.joinToString(",") { it.id } +
        "|" + layout.statusAreaButtons.joinToString(",") { it.id }

    fun decode(value: String) = normalize(value.substringBefore('|').split(','), value.substringAfter('|').split(','))

    fun button(id: String) = tools[id]
    fun from(top: List<String>, menu: List<String>) = normalize(top, menu)

    private fun normalize(top: List<String>, menu: List<String>): ButtonsLayoutConfig {
        val bar = top.distinct().mapNotNull(tools::get).take(LIMIT)
        val remaining = (menu + tools.keys).distinct().mapNotNull(tools::get).filterNot { it in bar }
        return ButtonsLayoutConfig(bar, remaining, toolbarToggleButton = ConfigurableButton("toolbar_toggle"))
    }

    fun move(layout: ButtonsLayoutConfig, id: String, toBar: Boolean, index: Int): ButtonsLayoutConfig {
        val bar = layout.kawaiiBarButtons.toMutableList()
        val menu = layout.statusAreaButtons.toMutableList()
        val item = tools[id] ?: return layout
        val sourceBar = bar.indexOfFirst { it.id == id }
        val sourceMenu = menu.indexOfFirst { it.id == id }
        if (sourceBar < 0 && sourceMenu < 0) return layout

        if (toBar && sourceMenu >= 0 && bar.size >= LIMIT) {
            // The toolbar has a fixed capacity. Dropping a menu item onto it exchanges
            // the item at the drop position, so one gesture can move either way.
            val targetIndex = index.coerceIn(0, bar.lastIndex)
            val displaced = bar[targetIndex]
            bar[targetIndex] = item
            menu.removeAt(sourceMenu)
            menu.add(sourceMenu.coerceIn(0, menu.size), displaced)
            return ButtonsLayoutConfig(bar, menu)
        }

        if (sourceBar >= 0) bar.removeAt(sourceBar) else menu.removeAt(sourceMenu)
        val target = if (toBar) bar else menu
        val sourceIndex = if (toBar) sourceBar else sourceMenu
        val insertionIndex = if (sourceIndex >= 0 && sourceIndex < index) index - 1 else index
        target.add(insertionIndex.coerceIn(0, target.size), item)
        return ButtonsLayoutConfig(bar, menu)
    }
}
