/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.popup

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.util.TypedValue
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import splitties.dimensions.dp
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.view
import splitties.views.gravityCenter

class PopupEntryUi(override val ctx: Context, theme: Theme, tipHeight: Int, radius: Float) : Ui {

    var lastShowTime = -1L

    private val textView = view(::AutoScaleTextView) {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 27f)
        scaleMode = AutoScaleTextView.Mode.Proportional
        gravity = gravityCenter
        setPadding(dp(4), 0, dp(4), 0)
        setTextColor(theme.popupTextColor)
    }

    override val root = frameLayout {
        background = PreviewBackground(theme.popupBackgroundColor, tipHeight, radius.coerceAtLeast(dp(8f)))
        elevation = dp(3f)
        add(textView, lParams(matchParent, matchParent) { bottomMargin = tipHeight })
    }

    fun setText(text: String) {
        textView.setTextInFixedBounds(text)
    }
}

private class PreviewBackground(
    color: Int,
    private val tipHeight: Int,
    private val radius: Float
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private val shape = Path()

    override fun onBoundsChange(bounds: Rect) {
        val bodyBottom = bounds.bottom.toFloat() - tipHeight
        val center = bounds.exactCenterX()
        val halfTipWidth = minOf(tipHeight.toFloat(), bounds.width() * .25f)
        shape.rewind()
        shape.addRoundRect(
            bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bodyBottom,
            radius, radius, Path.Direction.CW
        )
        val tip = Path().apply {
            moveTo(center - halfTipWidth, bodyBottom - 1f)
            lineTo(center + halfTipWidth, bodyBottom - 1f)
            lineTo(center, bounds.bottom.toFloat())
            close()
        }
        shape.op(tip, Path.Op.UNION)
    }

    override fun draw(canvas: Canvas) = canvas.drawPath(shape, paint)

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds.left, bounds.top, bounds.right, bounds.bottom - tipHeight, radius)
        outline.alpha = paint.alpha / 255f
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Drawable")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
