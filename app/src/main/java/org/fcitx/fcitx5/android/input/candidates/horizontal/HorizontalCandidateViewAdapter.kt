/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2024 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.horizontal

import android.view.ViewGroup
import androidx.annotation.CallSuper
import androidx.recyclerview.widget.RecyclerView
import androidx.tracing.trace
import com.google.android.flexbox.FlexboxLayoutManager
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.input.candidates.CandidateIndexBadgeContent
import org.fcitx.fcitx5.android.input.candidates.CandidateIndexBadgePosition
import org.fcitx.fcitx5.android.input.candidates.CandidateItemUi
import org.fcitx.fcitx5.android.input.candidates.CandidateViewHolder
import splitties.dimensions.dp
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent

open class HorizontalCandidateViewAdapter(
    val theme: Theme,
    initialHorizontalOverflowEnabled: Boolean = true,
    initialCandidateIndexBadgeEnabled: Boolean = false,
    initialCandidateIndexBadgePosition: CandidateIndexBadgePosition = CandidateIndexBadgePosition.TopLeft,
    initialCandidateIndexBadgeContent: CandidateIndexBadgeContent = CandidateIndexBadgeContent.EngineLabel,
) : RecyclerView.Adapter<CandidateViewHolder>() {

    private object BadgePositionChanged
    private object HighlightChanged

    private var horizontalOverflowEnabled = initialHorizontalOverflowEnabled
    private var candidateIndexBadgeEnabled = initialCandidateIndexBadgeEnabled
    private var candidateIndexBadgePosition = initialCandidateIndexBadgePosition
    private var candidateIndexBadgeContent = initialCandidateIndexBadgeContent
    private var expandedWidths: IntArray? = null

    internal fun setExpandedWidths(widths: IntArray?) {
        if (expandedWidths.contentEquals(widths)) return
        expandedWidths = widths
        notifyDataSetChanged()
    }

    fun setHorizontalOverflowEnabled(enabled: Boolean) {
        if (horizontalOverflowEnabled == enabled) return
        horizontalOverflowEnabled = enabled
        notifyDataSetChanged()
    }

    fun setCandidateIndexBadgeEnabled(enabled: Boolean) {
        if (candidateIndexBadgeEnabled == enabled) return
        candidateIndexBadgeEnabled = enabled
        notifyDataSetChanged()
    }

    fun setCandidateIndexBadgePosition(position: CandidateIndexBadgePosition) {
        if (candidateIndexBadgePosition == position) return
        candidateIndexBadgePosition = position
        notifyDataSetChanged()
    }

    fun setCandidateIndexBadgeContent(content: CandidateIndexBadgeContent) {
        if (candidateIndexBadgeContent == content) return
        candidateIndexBadgeContent = content
        notifyDataSetChanged()
    }


    var candidates: Array<CandidateWord> = arrayOf()
        private set

    var total = -1
        private set

    var activeIndex = -1
        private set

    var indexOffset = 0
        private set

    fun updateCandidates(
        data: Array<CandidateWord>,
        total: Int,
        activeIndex: Int = this.activeIndex,
        indexOffset: Int = this.indexOffset,
    ) {
        val old = candidates
        // Keep fresh selection metadata even when all visible text is unchanged.
        this.candidates = data
        if (
            this.total == total &&
            this.indexOffset == indexOffset &&
            old.contentEquals(data)
        ) {
            if (this.activeIndex != activeIndex) {
                updateActiveIndex(activeIndex)
            }
            return
        }
        val oldActive = this.activeIndex
        this.total = total
        this.activeIndex = activeIndex
        this.indexOffset = indexOffset
        // "content is identical; only metadata (total/indexOffset) changed"
        // keeps its notifyDataSetChanged: a structural plan would emit no ops at
        // all, and RecyclerView would keep stale ViewHolder styling.
        if (old.contentEquals(data)) {
            trace("notifyDataSetChanged") { notifyDataSetChanged() }
            return
        }
        // Structural diff on the common prefix/suffix: unchanged candidates keep
        // their ViewHolders, only the differing middle range is (re)bound. The
        // highlight rebind positions are resolved by [CandidateUpdatePlan] with
        // the insert/remove shift applied.
        val plan = CandidateUpdatePlan.compute(old, data, oldActive, activeIndex)
        if (plan.changedCount > 0) {
            trace("notifyItemRangeChanged") {
                notifyItemRangeChanged(plan.changedStart, plan.changedCount)
            }
        }
        if (plan.insertCount > 0) {
            notifyItemRangeInserted(plan.insertPosition, plan.insertCount)
        } else if (plan.removeCount > 0) {
            notifyItemRangeRemoved(plan.removePosition, plan.removeCount)
        }
        // RecyclerView moves retained suffix holders without rebinding them. Only
        // the badge/index depends on their new position; keep candidate text/layout intact.
        if (candidateIndexBadgeEnabled && plan.shiftedSuffixCount > 0) {
            notifyItemRangeChanged(plan.shiftedSuffixStart, plan.shiftedSuffixCount, BadgePositionChanged)
        }
        // Re-bind the highlight outside the structurally changed range. Positions
        // are resolved by [CandidateUpdatePlan] AFTER the insert/remove shift; a
        // naive notifyItemChanged(oldActive) targets the wrong item once items
        // before it were inserted/removed (double-highlight repro, 2026-09-14).
        if (plan.unhighlightPosition != CandidateUpdatePlan.NONE) {
            notifyItemChanged(plan.unhighlightPosition, HighlightChanged)
        }
        if (plan.highlightPosition != CandidateUpdatePlan.NONE) {
            notifyItemChanged(plan.highlightPosition, HighlightChanged)
        }
    }


    fun updateActiveIndex(index: Int) {
        if (index == activeIndex) return
        val previous = activeIndex
        activeIndex = index
        if (previous in candidates.indices) {
            notifyItemChanged(previous, HighlightChanged)
        }
        if (activeIndex in candidates.indices) {
            notifyItemChanged(activeIndex, HighlightChanged)
        }
    }

    override fun getItemCount() = candidates.size

    /** Refresh the existing window's targets without notifying or re-laying out its text. */
    internal fun updateSelectionTargets(fullCandidates: Array<CandidateWord>): Boolean {
        if (indexOffset < 0 || indexOffset > fullCandidates.size - candidates.size) return false
        val currentWindow = if (indexOffset == 0 && candidates.size == fullCandidates.size) fullCandidates
            else fullCandidates.copyOfRange(indexOffset, indexOffset + candidates.size)
        if (!candidates.contentEquals(currentWindow)) return false
        candidates = currentWindow
        return true
    }

    /**
     * 按当前的 [candidateIndexBadgeContent] 算出该位置候选的角标文本（引擎标签为空时
     * 或候选下标越界时返回 null 表示隐藏）。
     *
     * - 引擎标签取 `CandidateWord.label`（适配层已按 `select_labels → select_keys →
     *   (i+1)%10` 算好并带了尾空格，这里只做 trim）。
     * - 栏内序号用的是**栏内位置**（`position`，不是全局 `position + indexOffset`）：
     *   与 `635d3aa2` 引入时一致，角标永远描述当前这一栏里第几个。它不承诺指向
     *   全局候选下标——翻页/窗口平移后角标按新栏重算。
     */
    private fun resolveCandidateIndexBadgeText(position: Int, candidate: CandidateWord): String? {
        if (position !in candidates.indices) return null
        return when (candidateIndexBadgeContent) {
            CandidateIndexBadgeContent.SequenceOneBased -> (position + 1).toString()
            CandidateIndexBadgeContent.SequenceZeroBased -> position.toString()
            CandidateIndexBadgeContent.EngineLabel -> candidate.label.trim().ifEmpty {
                (position + 1).toString()
            }
        }
    }

    @CallSuper
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CandidateViewHolder {
        val ui = CandidateItemUi(parent.context, theme, barStyle = true)
        ui.setHorizontalOverflowEnabled(horizontalOverflowEnabled)
        ui.root.apply {
            minimumWidth = dp(HorizontalCandidateComponent.itemMinWidthDp())
            layoutParams = RecyclerView.LayoutParams(wrapContent, matchParent)
        }
        // 高亮外间距/内间距与 HorizontalCandidateComponent.predictRowOverflow 同口径：
        // 外间距 4dp（格子边缘 ↔ 高亮，上下左右都一样），内间距 = 「候选栏高亮边距」设置项
        // （高亮边框 ↔ 文字，左右）。前者让高亮不再上下贴边，后者保证文字与高亮边框的间距
        // 与候选长短无关。
        ui.configureHighlightSpacing(
            outerPadding = parent.context.dp(HorizontalCandidateComponent.itemHorizontalPaddingDp()),
            highlightPadding = parent.context.dp(
                HorizontalCandidateComponent.candidateHighlightPaddingDp()
            ),
        )
        return CandidateViewHolder(ui)
    }

    @CallSuper
    override fun onBindViewHolder(holder: CandidateViewHolder, position: Int) {
        holder.itemView.layoutParams.width = expandedWidths?.getOrNull(position) ?: ViewGroup.LayoutParams.WRAP_CONTENT
        holder.ui.setHorizontalOverflowEnabled(expandedWidths != null || horizontalOverflowEnabled)
        holder.ui.setActive(position == activeIndex)
        val candidate = candidates[position]
        holder.ui.setIndexBadge(
            if (candidateIndexBadgeEnabled) {
                resolveCandidateIndexBadgeText(position, candidate)
            } else {
                null
            },
            candidateIndexBadgePosition,
        )
        holder.update(position + indexOffset, candidate)
    }

    override fun onBindViewHolder(holder: CandidateViewHolder, position: Int, payloads: MutableList<Any>) =
        org.fcitx.fcitx5.android.utils.P4ViewTiming.spanLazy("candidate.bind_payload", { "horizontal" }, { org.fcitx.fcitx5.android.utils.P4ViewTiming.viewId(holder.itemView) }) {
        if (payloads.isNotEmpty() && payloads.all { it === BadgePositionChanged || it === HighlightChanged }) {
            if (payloads.any { it === BadgePositionChanged }) {
                holder.ui.setIndexBadge(
                    if (candidateIndexBadgeEnabled) resolveCandidateIndexBadgeText(position, candidates[position]) else null,
                    candidateIndexBadgePosition,
                )
                holder.updateIndex(position + indexOffset)
            }
            holder.ui.setActive(position == activeIndex)
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    @CallSuper
    override fun onViewRecycled(holder: CandidateViewHolder) {
        holder.clear()
    }

}
