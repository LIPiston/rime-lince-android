/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.font

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.widget.TextView

/** Applies system typefaces without changing the caller's text-size policy. */
object ShellFonts {
    @Suppress("UNUSED_PARAMETER")
    fun typeface(context: Context, style: Int = Typeface.NORMAL): Typeface =
        Typeface.create(Typeface.DEFAULT, style)

    fun apply(
        textView: TextView,
        baseSize: Float,
        unit: Int = TypedValue.COMPLEX_UNIT_SP,
        style: Int = Typeface.NORMAL,
    ) {
        applyStyle(textView, style)
        textView.setTextSize(unit, baseSize)
    }

    fun applyStyle(textView: TextView, style: Int) {
        textView.typeface = typeface(textView.context, style)
    }
}
