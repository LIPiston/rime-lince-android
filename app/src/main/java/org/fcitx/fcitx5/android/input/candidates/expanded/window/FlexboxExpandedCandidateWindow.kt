/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.expanded.window

import android.util.DisplayMetrics
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearSmoothScroller
import androidx.recyclerview.widget.RecyclerView
import com.google.android.flexbox.AlignItems
import com.google.android.flexbox.FlexboxLayoutManager
import com.google.android.flexbox.JustifyContent
import org.fcitx.fcitx5.android.input.candidates.CandidateViewHolder
import org.fcitx.fcitx5.android.input.candidates.CandidateTextMeasurement
import org.fcitx.fcitx5.android.input.candidates.expanded.ExpandedCandidateLayout
import org.fcitx.fcitx5.android.input.candidates.expanded.PagingCandidateViewAdapter
import org.fcitx.fcitx5.android.input.candidates.expanded.decoration.FlexboxHorizontalDecoration
import splitties.dimensions.dp
import splitties.views.dsl.core.wrapContent
import splitties.views.setPaddingDp

class FlexboxExpandedCandidateWindow :
    BaseExpandedCandidateWindow<FlexboxExpandedCandidateWindow>(FlexboxExpandedCandidateWindow::class) {

    private val measurement by lazy { CandidateTextMeasurement(context) }
    private var candidateViewport: RecyclerView? = null

    override val adapter by lazy {
        object : PagingCandidateViewAdapter(theme) {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CandidateViewHolder {
                return super.onCreateViewHolder(parent, viewType).apply {
                    ui.setHorizontalOverflowEnabled(true)
                    itemView.apply {
                        minimumWidth = dp(40)
                        setPaddingDp(10, 0, 10, 0)
                        layoutParams = FlexboxLayoutManager.LayoutParams(wrapContent, maxOf(dp(40), measurement.height()))
                            .apply {
                                flexGrow = 1f
                                flexShrink = 0f
                                val available = maxOf(parent.width, parent.measuredWidth) - parent.paddingLeft - parent.paddingRight
                                if (available > 0) maxWidth = available
                            }
                    }
                }
            }

            override fun onBindViewHolder(holder: CandidateViewHolder, position: Int) {
                super.onBindViewHolder(holder, position)
                (holder.itemView.layoutParams as FlexboxLayoutManager.LayoutParams).apply {
                    height = maxOf(holder.itemView.dp(40), measurement.height())
                    candidateViewport?.let { viewport ->
                        val available = maxOf(viewport.width, viewport.measuredWidth) - viewport.paddingLeft - viewport.paddingRight
                        if (available > 0) maxWidth = available
                    }
                }
                bindCandidateUiViewHolder(holder)
            }

            override fun onViewRecycled(holder: CandidateViewHolder) {
                recycleCandidateViewHolder(holder)
                super.onViewRecycled(holder)
            }
        }
    }

    override val layoutManager by lazy {
        FlexboxLayoutManager(context).apply {
            justifyContent = JustifyContent.SPACE_AROUND
            alignItems = AlignItems.FLEX_START
        }
    }

    override fun onCreateCandidateLayout(): ExpandedCandidateLayout =
        ExpandedCandidateLayout(context, theme).apply {
            recyclerView.apply {
                candidateViewport = this
                adapter = this@FlexboxExpandedCandidateWindow.adapter
                layoutManager = this@FlexboxExpandedCandidateWindow.layoutManager
                addItemDecoration(FlexboxHorizontalDecoration(dividerDrawable))
                addOnLayoutChangeListener { _, l, _, r, _, oldL, _, oldR, _ ->
                    if (r - l != oldR - oldL) {
                        for (i in 0 until childCount) {
                            (getChildAt(i).layoutParams as FlexboxLayoutManager.LayoutParams).maxWidth =
                                (width - paddingLeft - paddingRight).coerceAtLeast(1)
                        }
                        requestLayout()
                    }
                }
                addOnScrollListener(object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                        this@FlexboxExpandedCandidateWindow.layoutManager.apply {
                            pageUpBtn?.isEnabled = findFirstCompletelyVisibleItemPosition() > 0
                            pageDnBtn?.isEnabled =
                                findLastCompletelyVisibleItemPosition() < itemCount - 1
                        }
                    }
                })
            }
        }

    override fun prevPage() {
        layoutManager.apply {
            val count = itemCount
            if (count <= 0) return
            val first = findFirstCompletelyVisibleItemPosition()
            if (first == RecyclerView.NO_POSITION) return
            val prev = (first - 1).coerceAtLeast(0)
            startSmoothScroll(object : LinearSmoothScroller(context) {
                override fun getVerticalSnapPreference() = SNAP_TO_END
                override fun calculateSpeedPerPixel(dm: DisplayMetrics?) =
                    if (disableAnimation) Float.MIN_VALUE else super.calculateSpeedPerPixel(dm)
            }.apply { targetPosition = prev })
        }
    }

    override fun nextPage() {
        layoutManager.apply {
            val count = itemCount
            if (count <= 0) return
            val last = findLastCompletelyVisibleItemPosition()
            if (last == RecyclerView.NO_POSITION) return
            val next = (last + 1).coerceAtMost(count - 1)
            startSmoothScroll(object : LinearSmoothScroller(context) {
                override fun getVerticalSnapPreference() = SNAP_TO_START
                override fun calculateSpeedPerPixel(dm: DisplayMetrics?) =
                    if (disableAnimation) Float.MIN_VALUE else super.calculateSpeedPerPixel(dm)
            }.apply { targetPosition = next })
        }
    }

}
