/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.config

import org.fcitx.fcitx5.android.data.prefs.AppPrefs

/** Stores only the order in preferences; button definitions continue to come from ButtonsLayout.json. */
internal object ToolbarLayout {
    const val LIMIT = 5
    private val defaults = ButtonsLayoutConfig.default()
    private val defaultAdjustSizeButton = defaults.statusAreaButtons.first { it.id == "adjust_size" }

    private fun configured(): ButtonsLayoutConfig =
        ConfigProviders.readButtonsLayoutConfig<ButtonsLayoutConfig>()?.value ?: defaults

    fun load(): ButtonsLayoutConfig {
        val saved = AppPrefs.getInstance().internal.toolbarOrder.getValue()
        val config = configured()
        if ('|' in saved) return decode(saved, config)
        return normalize(config, config.kawaiiBarButtons.map { it.id }, config.statusAreaButtons.map { it.id })
    }

    fun encode(layout: ButtonsLayoutConfig) = layout.kawaiiBarButtons.joinToString(",") { it.id } +
        "|" + layout.statusAreaButtons.joinToString(",") { it.id }

    fun decode(value: String): ButtonsLayoutConfig = decode(value, configured())

    internal fun decode(value: String, config: ButtonsLayoutConfig): ButtonsLayoutConfig = normalize(
        config,
        value.substringBefore('|').split(','),
        value.substringAfter('|').split(',')
    )

    fun button(id: String) = load().let { layout ->
        (layout.kawaiiBarButtons + layout.statusAreaButtons).firstOrNull { it.id == id }
    }

    /** Reorders a complete configuration while retaining every button definition and fixed control. */
    internal fun reorder(config: ButtonsLayoutConfig, top: List<String>, menu: List<String>) =
        normalize(config, top, menu)

    /** Maps a gap among visible children to an insertion point in the complete configured order. */
    internal fun insertionIndex(
        order: List<ConfigurableButton>,
        visibleIds: List<String>,
        visibleGap: Int
    ): Int {
        val indexes = visibleIds.mapNotNull { id ->
            order.indexOfFirst { it.id == id }.takeIf { it >= 0 }
        }
        if (indexes.isEmpty()) return order.size
        return when {
            visibleGap <= 0 -> indexes.first()
            visibleGap < indexes.size -> indexes[visibleGap]
            else -> indexes.last() + 1
        }.coerceIn(0, order.size)
    }

    fun from(top: List<String>, menu: List<String>) = normalize(defaults, top, menu)

    private fun normalize(config: ButtonsLayoutConfig, top: List<String>, menu: List<String>): ButtonsLayoutConfig {
        // ButtonsLayout.json is user-owned and may predate a built-in button. Backfill only
        // this newly added action; keep all other deliberately removed built-ins untouched.
        val catalog = (config.kawaiiBarButtons + config.statusAreaButtons + defaultAdjustSizeButton)
            .distinctBy { it.id }
            .associateBy { it.id }
        fun resolve(ids: List<String>) = ids.mapNotNull(catalog::get).distinctBy { it.id }

        val bar = resolve(top).take(LIMIT)
        val barIds = bar.map { it.id }.toSet()
        val remaining = (resolve(menu) + resolve(catalog.keys.toList()))
            .distinctBy { it.id }
            .filterNot { it.id in barIds }
        return config.copy(kawaiiBarButtons = bar, statusAreaButtons = remaining)
    }

    fun move(layout: ButtonsLayoutConfig, id: String, toBar: Boolean, index: Int): ButtonsLayoutConfig {
        val bar = layout.kawaiiBarButtons.toMutableList()
        val menu = layout.statusAreaButtons.toMutableList()
        val sourceBar = bar.indexOfFirst { it.id == id }
        val sourceMenu = menu.indexOfFirst { it.id == id }
        if (sourceBar < 0 && sourceMenu < 0) return layout
        val item = if (sourceBar >= 0) bar[sourceBar] else menu[sourceMenu]

        if (toBar && sourceMenu >= 0 && bar.size >= LIMIT) {
            // The toolbar has a fixed capacity. Dropping a menu item onto it exchanges
            // the item at the drop position, so one gesture can move either way.
            val targetIndex = index.coerceIn(0, bar.lastIndex)
            val displaced = bar[targetIndex]
            bar[targetIndex] = item
            menu.removeAt(sourceMenu)
            menu.add(sourceMenu.coerceIn(0, menu.size), displaced)
            return layout.copy(kawaiiBarButtons = bar, statusAreaButtons = menu)
        }

        if (sourceBar >= 0) bar.removeAt(sourceBar) else menu.removeAt(sourceMenu)
        val target = if (toBar) bar else menu
        val sourceIndex = if (toBar) sourceBar else sourceMenu
        val sameSection = (toBar && sourceBar >= 0) || (!toBar && sourceMenu >= 0)
        val insertionIndex = if (sameSection && sourceIndex < index) index - 1 else index
        target.add(insertionIndex.coerceIn(0, target.size), item)
        return layout.copy(kawaiiBarButtons = bar, statusAreaButtons = menu)
    }
}
