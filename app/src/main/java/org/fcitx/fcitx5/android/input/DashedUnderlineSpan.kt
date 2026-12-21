/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import android.graphics.Canvas
import android.graphics.Paint
import android.text.style.ReplacementSpan
import kotlin.math.ceil

/** Drawn by TextView's layout and explicitly by AutoScaleTextView's text runs. */
internal class DashedUnderlineSpan : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) paint.getFontMetricsInt(fm)
        return ceil(paint.measureText(text, start, end)).toInt()
    }

    override fun draw(
        canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float,
        top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        canvas.drawText(text, start, end, x, y.toFloat(), paint)
        drawUnderline(canvas, x, x + paint.measureText(text, start, end), y.toFloat(), paint)
    }

    fun drawUnderline(canvas: Canvas, left: Float, right: Float, baseline: Float, paint: Paint) {
        val thickness = maxOf(1f, paint.textSize * 0.045f)
        val dash = maxOf(2f, paint.textSize * 0.14f)
        val gap = maxOf(1f, paint.textSize * 0.10f)
        val top = baseline + paint.descent() * 0.5f
        val previousStyle = paint.style
        paint.style = Paint.Style.FILL
        // Explicit segments also work on hardware canvases without changing text's path effect.
        var x = left
        while (x < right) {
            canvas.drawRect(x, top, minOf(x + dash, right), top + thickness, paint)
            x += dash + gap
        }
        paint.style = previousStyle
    }
}
