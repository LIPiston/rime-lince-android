/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.utils

import android.content.Context
import android.graphics.Canvas
import androidx.recyclerview.widget.RecyclerView

/** Measures actual callback entry, not cached View.measure calls. No additional layout requests. */
open class P4TimingRecyclerView(context: Context, private val timingName: String) : RecyclerView(context) {
    private val measureName = "$timingName.on_measure"
    private val layoutName = "$timingName.on_layout"
    private val drawName = "$timingName.draw"

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        P4ViewTiming.span(measureName, timingName, P4ViewTiming.viewId(this)) { super.onMeasure(widthSpec, heightSpec) }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        P4ViewTiming.span(layoutName, timingName, P4ViewTiming.viewId(this)) { super.onLayout(changed, left, top, right, bottom) }
    }

    override fun draw(canvas: Canvas) {
        P4ViewTiming.span(drawName, timingName, P4ViewTiming.viewId(this)) { super.draw(canvas) }
    }
}
