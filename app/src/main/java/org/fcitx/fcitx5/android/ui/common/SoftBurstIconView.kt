/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.common

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import androidx.appcompat.content.res.AppCompatResources
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/** The approved twelve-lobed Soft Burst, using the actual build variant's icon artwork. */
class SoftBurstIconView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor(if (BuildConfig.DEBUG) "#E89D71" else "#76B897")
    }
    private val burst = Path().apply {
        repeat(180) { step ->
            val angle = step / 180.0 * 2 * PI - PI / 2
            val radius = 46 + 10 * ((cos(12 * angle) + 1) / 2).pow(0.72)
            val x = (60 + radius * cos(angle)).toFloat()
            val y = (60 + radius * sin(angle)).toFloat()
            if (step == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
    private val artwork = AppCompatResources.getDrawable(context,
        if (BuildConfig.DEBUG) R.drawable.ic_launcher_foreground_debug else R.drawable.ic_launcher_foreground)

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = minOf(width - paddingLeft - paddingRight, height - paddingTop - paddingBottom).toFloat()
        if (size <= 0) return
        val checkpoint = canvas.save()
        canvas.translate(paddingLeft + (width - paddingLeft - paddingRight - size) / 2,
            paddingTop + (height - paddingTop - paddingBottom - size) / 2)
        canvas.scale(size / 120f, size / 120f)
        canvas.drawPath(burst, paint)
        // Launcher foreground assets include their adaptive-icon safe-zone padding.
        artwork?.setBounds(0, 0, 120, 120)
        artwork?.draw(canvas)
        canvas.restoreToCount(checkpoint)
    }
}
