/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.fcitx.fcitx5.android.input.EditorSessionTracker
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.font.FontProviders
import org.fcitx.fcitx5.android.data.theme.Theme
import java.util.WeakHashMap
import kotlin.math.abs

/** Text-only T9 entries. They never inherit a key's macro, swipe, repeat or popup. */
internal class AuxBarSymbolAdapter(
    private var theme: Theme,
    private val vMargin: Int,
    private val hMargin: Int,
    private val keyTextSize: Float,
    private val onHit: (View) -> Unit = {},
    private val editorSession: EditorSessionTracker? = null,
    private val onCommit: (String) -> Unit
) : RecyclerView.Adapter<AuxBarSymbolAdapter.ViewHolder>() {
    private var symbols: List<String> = emptyList()
    private var heights = IntArray(0)
    private var textColorOverride: Int? = null
    private val boundHolders = WeakHashMap<ViewHolder, Unit>()

    fun updateT9TextColor(value: Int?) {
        if (textColorOverride == value) return
        textColorOverride = value
        boundHolders.keys.toList().forEach { it.label.setTextColor(value ?: theme.keyTextColor) }
    }

    fun updateSymbols(values: List<String>): Boolean {
        if (symbols == values) return false
        boundHolders.keys.toList().forEach { it.cancelTouch() }
        symbols = values.toList()
        notifyDataSetChanged()
        return true
    }

    fun setVerticalItemHeights(values: IntArray) {
        if (heights.contentEquals(values)) return
        heights = values.copyOf()
        notifyDataSetChanged()
    }

    fun updateTheme(value: Theme) {
        theme = value
        boundHolders.keys.toList().forEach { style(it) }
    }

    fun applyConfiguredFonts() {
        boundHolders.keys.toList().forEach { it.label.setFontTypeFace("key_main_font") }
    }

    private fun style(holder: ViewHolder) {
        holder.label.setTextColor(textColorOverride ?: theme.keyTextColor)
        holder.view.background = null
        holder.view.foreground = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), InsetDrawable(
                ColorDrawable(theme.keyPressHighlightColor), hMargin, vMargin, hMargin, vMargin))
        }
        holder.view.applyRipple(theme.keyPressHighlightColor, hMargin, vMargin)
        holder.label.setFontTypeFace("key_main_font")
    }

    override fun getItemCount(): Int = symbols.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = AuxBarItemView(parent.context, onHit).apply {
            setPadding(hMargin, vMargin, hMargin, vMargin)
            layoutParams = RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val label = AutoScaleTextView(parent.context).apply {
            scaleMode = AutoScaleTextView.Mode.Proportional
            setTextSize(TypedValue.COMPLEX_UNIT_SP, FontProviders.getFontSize("key_main_font", keyTextSize))
            typeface = Typeface.DEFAULT
            fontKey = "key_main_font"
            isSingleLine = true
            gravity = Gravity.CENTER
        }
        view.addView(label, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return ViewHolder(view, label).also(::style)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        boundHolders[holder] = Unit
        holder.bind(symbols[position])
        holder.view.layoutParams = (holder.view.layoutParams as? RecyclerView.LayoutParams
            ?: RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)).apply {
            width = ViewGroup.LayoutParams.MATCH_PARENT
            height = heights.getOrNull(position) ?: ViewGroup.LayoutParams.WRAP_CONTENT
        }
        style(holder)
    }

    override fun onViewDetachedFromWindow(holder: ViewHolder) {
        holder.cancelTouch()
        super.onViewDetachedFromWindow(holder)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.cancelTouch()
        holder.view.resetEffects()
        boundHolders.remove(holder)
        super.onViewRecycled(holder)
    }

    inner class ViewHolder(val view: AuxBarItemView, val label: AutoScaleTextView) :
        RecyclerView.ViewHolder(view) {
        private var value: String? = null
        private var pressedValue: String? = null
        private var pressedEditor: EditorSessionTracker.Token? = null
        private var tracking = false
        private var downX = 0f
        private var downY = 0f
        private val slop = ViewConfiguration.get(view.context).scaledTouchSlop

        init {
            view.onCancelGesturesListener = {
                tracking = false
                pressedEditor = null
                pressedValue = null
            }
            view.setOnClickListener {
                val selected = if (tracking) pressedValue?.takeIf { it == value } else value
                if (view.isEnabled && selected != null) {
                    view.confirmedTap()
                    onCommit(selected)
                }
            }
            view.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        cancelTouch()
                        if (!view.isEnabled || event.pointerCount != 1 || !inside(event)) return@setOnTouchListener true
                        // Bind the tap at DOWN, before the commit queue captures its own token.
                        if (editorSession != null) {
                            pressedEditor = editorSession.capture() ?: return@setOnTouchListener true
                        }
                        tracking = true
                        pressedValue = value
                        downX = event.x
                        downY = event.y
                        view.onTouchEvent(event)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (tracking && (event.pointerCount != 1 ||
                                abs(event.x - downX) >= slop || abs(event.y - downY) >= slop || !inside(event))) {
                            cancelTouch()
                        }
                        if (tracking) view.onTouchEvent(event)
                    }
                    MotionEvent.ACTION_UP -> {
                        if (tracking && pressedEditor?.isCurrent() != false &&
                            pressedValue == value && event.pointerCount == 1 && inside(event) &&
                            abs(event.x - downX) < slop && abs(event.y - downY) < slop &&
                            event.flags and MotionEvent.FLAG_CANCELED == 0) {
                            view.onTouchEvent(event)
                        }
                        cancelTouch()
                    }
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN,
                    MotionEvent.ACTION_POINTER_UP -> cancelTouch()
                }
                // Never disallow RecyclerView interception. Even at an edge or with too
                // few rows to scroll, a drag cancels the tap instead of becoming input.
                true
            }
        }

        private fun inside(event: MotionEvent): Boolean =
            event.x >= 0 && event.y >= 0 && event.x < view.width && event.y < view.height &&
                (view.parent as? AuxBarRecyclerView)?.containsContent(view.x + event.x, view.y + event.y) != false

        fun cancelTouch() {
            tracking = false
            pressedValue = null
            pressedEditor = null
            view.cancelGestures()
        }

        fun bind(text: String) {
            if (value != text) {
                cancelTouch()
                view.resetEffects()
            }
            value = text
            label.text = text
            view.contentDescription = text
        }
    }
}
