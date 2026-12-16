/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import androidx.recyclerview.widget.RecyclerView

/** Keeps scrolling T9 children inside their shared key face, not its outer margins. */
internal class AuxBarRecyclerView(context: Context) : RecyclerView(context) {
    private val contentClip = Path()
    private val contentBounds = RectF()
    private var contentClipEnabled = false
    private var horizontalInset = 0
    private var verticalInset = 0
    private var contentRadius = 0f

    fun setT9ContentClip(hInset: Int, vInset: Int, radius: Float) {
        if (contentClipEnabled && horizontalInset == hInset && verticalInset == vInset &&
            contentRadius == radius) return
        horizontalInset = hInset
        verticalInset = vInset
        contentRadius = radius
        contentClipEnabled = true
        rebuildContentClip()
        invalidate()
    }

    fun clearT9ContentClip() {
        if (!contentClipEnabled) return
        contentClipEnabled = false
        contentClip.reset()
        contentBounds.setEmpty()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (contentClipEnabled) rebuildContentClip()
    }

    private fun rebuildContentClip() {
        val x = horizontalInset.coerceAtLeast(0).toFloat().coerceAtMost(width / 2f)
        val y = verticalInset.coerceAtLeast(0).toFloat().coerceAtMost(height / 2f)
        contentBounds.set(x, y, width - x, height - y)
        contentClip.reset()
        if (!contentBounds.isEmpty) {
            val radius = contentRadius.coerceAtLeast(0f)
            contentClip.addRoundRect(contentBounds, radius, radius, Path.Direction.CW)
        }
    }

    // Keep edge drags available to RecyclerView; only reject the child tap.
    internal fun containsContent(x: Float, y: Float): Boolean {
        if (!contentClipEnabled) return true
        if (!contentBounds.contains(x, y)) return false
        val radius = contentRadius.coerceAtLeast(0f)
            .coerceAtMost(minOf(contentBounds.width(), contentBounds.height()) / 2f)
        val dx = (radius - minOf(x - contentBounds.left, contentBounds.right - x)).coerceAtLeast(0f)
        val dy = (radius - minOf(y - contentBounds.top, contentBounds.bottom - y)).coerceAtLeast(0f)
        return dx * dx + dy * dy <= radius * radius
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!contentClipEnabled) {
            super.dispatchDraw(canvas)
            return
        }
        // Clip only children (including pressed feedback), not the surface/shadow or
        // onDrawOver edge scrollbar. A Canvas clip also works in software previews and
        // with transparent/nine-patch surfaces, unlike background-outline clipping.
        val save = canvas.save()
        try {
            canvas.clipPath(contentClip)
            super.dispatchDraw(canvas)
        } finally {
            canvas.restoreToCount(save)
        }
    }
}
