/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.expanded

import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.candidates.CandidateViewHolder
import org.fcitx.fcitx5.android.input.candidates.CandidateTextMeasurement
import splitties.dimensions.dp
import splitties.views.dsl.core.matchParent

abstract class GridPagingCandidateViewAdapter(theme: Theme) : PagingCandidateViewAdapter(theme) {

    private var measurement: CandidateTextMeasurement? = null
    private var horizontalPadding = 0
    internal val measurementVersion: Long get() = measurement?.version ?: 0L

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        measurement = CandidateTextMeasurement(recyclerView.context)
        horizontalPadding = recyclerView.dp(8)
    }

    fun measureWidth(position: Int): Int {
        val candidate = getItem(position) ?: return 0
        return (measurement?.width(candidate) ?: 0) + 2 * horizontalPadding
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CandidateViewHolder {
        return super.onCreateViewHolder(parent, viewType).apply {
            ui.setHorizontalOverflowEnabled(true)
            itemView.apply {
                setPadding(dp(8), 0, dp(8), 0)
                layoutParams = GridLayoutManager.LayoutParams(
                    matchParent, maxOf(dp(40), measurement?.height() ?: 0),
                )
            }
        }
    }

    override fun onBindViewHolder(holder: CandidateViewHolder, position: Int) {
        super.onBindViewHolder(holder, position)
        holder.itemView.layoutParams.height = maxOf(holder.itemView.dp(40), measurement?.height() ?: 0)
    }
}
