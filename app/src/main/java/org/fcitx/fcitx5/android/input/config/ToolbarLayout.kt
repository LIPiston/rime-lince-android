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
        val source = if (bar.remove(item)) bar else if (menu.remove(item)) menu else return layout
        val target = if (toBar) bar else menu
        // A full toolbar has no free drop slot. The editor keeps the item in the menu until
        // the user first moves a toolbar item out.
        if (toBar && target.size >= LIMIT) return normalize(layout.kawaiiBarButtons.map { it.id }, layout.statusAreaButtons.map { it.id })
        target.add(index.coerceIn(0, target.size), item)
        return ButtonsLayoutConfig(bar, menu)
    }
}
