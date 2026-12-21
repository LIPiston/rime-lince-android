/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.core.KeySym
import org.fcitx.fcitx5.android.input.picker.PickerWindow

/** Explicit schema contracts, never infer a layout from an arbitrary schema name. */
internal object BuiltinCompactLayouts {
    private const val COMPACT_TEXT_SIZE = 20f
    private val fourteen = setOf("lince_14", "double_pinyin_14", "double_pinyin_flypy_14")
    fun supports(schema: String) = schema == "lince_9" || schema in fourteen

    private fun exact(character: Char) = KeyAction.SymAction(KeySym(character.code))

    private fun key(label: String, code: Char, width: Float, long: KeyAction? = null,
                    press: KeyAction = exact(code)): KeyDef = KeyDef(
        KeyDef.Appearance.Text(label, COMPACT_TEXT_SIZE, percentWidth = width),
        buildSet {
            add(KeyDef.Behavior.Press(press))
            long?.let { add(KeyDef.Behavior.LongPress(it)) }
        }
    )

    private fun letter(letters: String, width: Float, up: String, down: String): KeyDef = KeyDef(
        KeyDef.Appearance.AltText(
            displayText = letters,
            altText = up,
            altText1 = down,
            character = letters,
            textSize = COMPACT_TEXT_SIZE,
            percentWidth = width
        ).apply { directionalSwipeLabels = true },
        setOf(
            KeyDef.Behavior.Press(exact(if (letters.length == 2) letters[0].uppercaseChar() else letters[0])),
            KeyDef.Behavior.Swipe(
                upMacro = KeyAction.CommitAction(up),
                downMacro = KeyAction.CommitAction(down),
                overrideDefaults = true,
                leftAction = if (letters.length == 2) exact(letters[0]) else null,
                rightAction = if (letters.length == 2) exact(letters[1]) else null
            )
        )
    )

    fun layout(schema: String, showLanguage: Boolean): List<List<KeyDef>> {
        require(supports(schema))
        if (schema in fourteen) return listOf(
            listOf(
                letter("qw", 0.2f, "1", "+"), letter("er", 0.2f, "2", "@"),
                letter("ty", 0.2f, "3", "#"), letter("ui", 0.2f, "4", "/"), letter("op", 0.2f, "5", "%")
            ),
            // CyIME-style home row: half-letter inset; L extends to the right edge.
            listOf(
                PlaceholderKey(percentWidth = 0.05f),
                letter("as", 0.2f, "6", "-"), letter("df", 0.2f, "7", "_"),
                letter("gh", 0.2f, "8", "*"), letter("jk", 0.2f, "9", "("), letter("l", 0.15f, "0", ")")
            ),
            listOf(
                CapsKey(percentWidth = 0.15f),
                letter("zx", 0.2f, "、", "……"), letter("cv", 0.2f, "：", "～"),
                letter("bn", 0.2f, "！", "《"), letter("m", 0.1f, "？", "》"),
                BackspaceKey(percentWidth = 0.15f)
            ),
            listOf(
                LayoutSwitchKey("!@#", PickerWindow.Key.Symbol.name, percentWidth = 0.12f),
                LayoutSwitchKey("123", NumberKeyboard.Name, percentWidth = 0.12f),
                CommaKey(0.1f, KeyDef.Appearance.Variant.Alternative), SpaceKey(),
                SymbolKey(".", 0.1f, KeyDef.Appearance.Variant.Alternative),
                *if (showLanguage) arrayOf(LanguageKey()) else emptyArray(),
                ReturnKey(percentWidth = 0.17f)
            )
        )
        val groups = listOf("ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ")
        fun digit(n: Int, label: String = groups[n - 2], code: Char = '0' + n): KeyDef = KeyDef(
            KeyDef.Appearance.AltText(
                displayText = label, altText = n.toString(), character = label,
                textSize = COMPACT_TEXT_SIZE, percentWidth = 0.27f, keepDisplayTextCase = true
            ),
            setOf(
                KeyDef.Behavior.Press(exact(code)),
                KeyDef.Behavior.LongPress(KeyAction.CommitAction(n.toString()))
            )
        )
        return listOf(
            listOf(digit(1, "分词", '\''), digit(2), digit(3), BackspaceKey(percentWidth = 0.19f)),
            listOf(digit(4), digit(5), digit(6), KeyDef(
                KeyDef.Appearance.Text("重输", COMPACT_TEXT_SIZE, percentWidth = 0.19f,
                    variant = KeyDef.Appearance.Variant.Alternative),
                setOf(KeyDef.Behavior.Press(KeyAction.ClearCompositionAction))
            )),
            listOf(digit(7), digit(8), digit(9), key("0", '0', 0.19f, press = KeyAction.CommitAction("0"))),
            listOf(LanguageKey(percentWidth = 0.18f), SpaceKey(), LayoutSwitchKey("?123", "", percentWidth = 0.18f),
                ReturnKey(percentWidth = 0.19f))
        )
    }

    fun auxiliary(schema: String): AuxBarConfig? = if (schema == "lince_9") AuxBarConfig(
        AuxBarPosition.Left, 17f,
        tabVisibleCount = 4f,
        pinLastKey = true,
        t9 = AuxBarT9Config()
    ) else null
}
