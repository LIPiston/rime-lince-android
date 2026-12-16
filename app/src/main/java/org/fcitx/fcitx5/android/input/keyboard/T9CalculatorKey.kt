/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

/** Normalize single T9 rows for Wanxiang's super_calculator.lua, never whole phrases.
 * % is modulo, ! is factorial, and comma separates function arguments.
 * Two '=' presses can form '=='; a single '=' is not a request to commit a result.
 */
internal fun t9CalculatorKey(symbol: String): Char? = when (val c = symbol.singleOrNull()) {
    '+', '-', '*', '/', '%', '^', '(', ')', '.', '!', ',', '=' -> c
    '＋' -> '+'
    '−', '－' -> '-'
    '×', '＊' -> '*'
    '÷', '／' -> '/'
    '％' -> '%'
    '＾' -> '^'
    '（' -> '('
    '）' -> ')'
    '．' -> '.'
    '！' -> '!'
    '，' -> ','
    '＝' -> '='
    else -> null
}
