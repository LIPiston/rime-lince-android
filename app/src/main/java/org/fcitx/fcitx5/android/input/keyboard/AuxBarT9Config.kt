/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import java.util.Collections

/** Without a resolved reference or static color, follow the theme; 0 is explicit transparency. */
data class AuxBarT9Config(
    val symbols: List<String> = DEFAULT_SYMBOLS,
    val backgroundColor: Int? = null,
    val keys: List<Map<String, Any?>> = emptyList(),
    val backgroundColorRef: String? = null,
    val textColor: Int? = null,
    val textColorRef: String? = null,
    val shadowColor: Int? = null,
    val shadowColorRef: String? = null
) {
    companion object {
        val DEFAULT_SYMBOLS: List<String> = Collections.unmodifiableList(
            listOf("，", "。", "？", "！", "、", "；", "：", "……", "——", "“”", "（）")
        )

        /** One complete symbol per line, including multi-character symbols and duplicates. */
        fun parseSymbols(text: String): List<String> =
            text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
    }

    /** Freeze nested key/macro data before sharing a config with history, drafts or previews. */
    fun immutableCopy(): AuxBarT9Config = copy(
        symbols = Collections.unmodifiableList(symbols.toList()),
        keys = Collections.unmodifiableList(keys.map { key ->
            @Suppress("UNCHECKED_CAST")
            (immutableValue(key) as Map<String, Any?>)
        }),
        backgroundColorRef = backgroundColorRef?.takeIf { it.isNotBlank() },
        textColorRef = textColorRef?.takeIf { it.isNotBlank() },
        shadowColorRef = shadowColorRef?.takeIf { it.isNotBlank() }
    )
}

private fun immutableValue(value: Any?): Any? = when (value) {
    is Map<*, *> -> Collections.unmodifiableMap(value.entries.associate { (key, item) ->
        key to immutableValue(item)
    })
    is List<*> -> Collections.unmodifiableList(value.map(::immutableValue))
    else -> value
}
