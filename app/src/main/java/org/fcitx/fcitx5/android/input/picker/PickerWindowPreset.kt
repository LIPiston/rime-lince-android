/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.picker

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.keyboard.ImageLayoutSwitchKey
import org.fcitx.fcitx5.android.input.keyboard.NumberKeyboard
import org.fcitx.fcitx5.android.input.keyboard.LayoutSwitchKey

fun symbolPicker(): PickerWindow = PickerWindow(
    key = PickerWindow.Key.Symbol,
    data = { pickerData(SymbolCatalogType.Symbols, PickerData.Symbol) },
    density = PickerPageUi.Density.High,
    switchKey = ImageLayoutSwitchKey(R.drawable.ic_number_pad, NumberKeyboard.Name, iconSlot = "keys.numpad")
)

fun emojiPicker(): PickerWindow = PickerWindow(
    key = PickerWindow.Key.Emoji,
    data = { pickerData(SymbolCatalogType.Emoji, PickerData.Emoji) },
    density = PickerPageUi.Density.Medium,
    switchKey = LayoutSwitchKey(":-)", PickerWindow.Key.Kaomoji.name),
    popupPreview = false,
    followKeyBorder = false,
    policy = EmojiPickerPolicy()
)

fun kaomojiPicker(): PickerWindow = PickerWindow(
    key = PickerWindow.Key.Kaomoji,
    data = { pickerData(SymbolCatalogType.Kaomoji, PickerData.Kaomoji) },
    density = PickerPageUi.Density.Low,
    switchKey = ImageLayoutSwitchKey(R.drawable.ic_baseline_tag_faces_24, PickerWindow.Key.Emoji.name, iconSlot = "keys.emoji"),
    popupPreview = false,
    followKeyBorder = false
)

private fun pickerData(type: SymbolCatalogType, builtin: List<Pair<PickerData.Category, Array<String>>>) =
    if (SymbolCatalogs.selectedName(type) == org.fcitx.fcitx5.android.input.config.UserConfigFiles.SYMBOL_CATALOG_BUILTIN) builtin
    else SymbolCatalogs.get(type).groups.filter { it.symbols.isNotEmpty() }.map {
        PickerData.Category(label = it.name) to it.symbols.toTypedArray()
    }.ifEmpty { builtin }
