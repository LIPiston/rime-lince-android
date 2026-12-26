/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.input.candidates.horizontal

import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.view.MotionEvent
import android.view.View
import android.content.res.Configuration
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.RectShape
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.tracing.trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.CandidateActionContext
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.daemon.FcitxDisconnectedException
import org.fcitx.fcitx5.android.core.sameSelectionTargets
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.core.FcitxEvent.PagedCandidateEvent
import org.fcitx.fcitx5.android.input.bar.ExpandButtonStateMachine.BooleanKey.ExpandedCandidatesEmpty
import org.fcitx.fcitx5.android.input.bar.ExpandButtonStateMachine.TransitionEvent.ExpandedCandidatesUpdated
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.broadcast.PagedCandidateReceiver
import org.fcitx.fcitx5.android.input.candidates.CandidateIndexBadgeContent
import org.fcitx.fcitx5.android.input.candidates.CandidateIndexBadgePosition
import org.fcitx.fcitx5.android.input.candidates.CandidateItemUi
import org.fcitx.fcitx5.android.input.candidates.CandidateTextMeasurement
import org.fcitx.fcitx5.android.input.candidates.CandidateViewHolder
import org.fcitx.fcitx5.android.input.candidates.expanded.CandidateGenerationTracker
import org.fcitx.fcitx5.android.input.candidates.expanded.ExpandedCandidateRefreshRequest
import org.fcitx.fcitx5.android.input.candidates.expanded.CandidateRowAnimation
import org.fcitx.fcitx5.android.input.candidates.expanded.fitCandidatePrefix
import org.fcitx.fcitx5.android.input.candidates.expanded.matchesExpandedCandidateIdentity
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode.AlwaysFillWidth
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode.AutoFillWidth
import org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateMode.NeverFillWidth
import org.fcitx.fcitx5.android.input.dependency.UniqueViewComponent
import org.fcitx.fcitx5.android.input.dependency.context
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.inputView
import org.fcitx.fcitx5.android.input.dependency.theme
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import kotlin.math.max

class HorizontalCandidateComponent :
    UniqueViewComponent<HorizontalCandidateComponent, RecyclerView>(HorizontalCandidateComponent::class), PagedCandidateReceiver {

    private val context by manager.context()
    private val service by manager.inputMethodService()
    private val fcitx by manager.fcitx()
    private val theme by manager.theme()
    private val inputView by manager.inputView()
    private val bar: KawaiiBarComponent by manager.must()
    private var candidateTouchActive = false
    private var candidateTouchEpoch = 0L
    private var pendingTouchUpdate: (() -> Unit)? = null
    private var allCandidates: Array<CandidateWord> = emptyArray()
    private var allActiveIndex = -1
    private var expanded = false
    private var capacityUpdateScheduled = false
    private var rowAnimation: CandidateRowAnimation? = null

    val hasCandidates: Boolean get() = allCandidates.isNotEmpty()

    fun cancelCandidateAnimation() {
        rowAnimation?.cancel()
    }

    fun animateCandidateRows(panel: RecyclerView, expanding: Boolean) {
        val prefs = AppPrefs.getInstance()
        if (prefs.advanced.disableAnimation.getValue() || !prefs.keyboard.toolbarCandidateAnimation.getValue()) {
            cancelCandidateAnimation()
            return
        }
        val animation = rowAnimation ?: CandidateRowAnimation(view, inputView).also { rowAnimation = it }
        val request = lastExpandedRefreshRequest ?: return
        animation.start(panel, expanding) {
            isCurrentExpandedRequest(request) && !prefs.advanced.disableAnimation.getValue() &&
                prefs.keyboard.toolbarCandidateAnimation.getValue()
        }
    }

    fun setExpanded(value: Boolean) {
        if (expanded == value) return
        cancelCandidateAnimation()
        expanded = value
        view.stopScroll()
        layoutManager.scrollToPositionWithOffset(0, 0)
        renderCandidateWindow(adapter.total)
    }

    // CandidateUi constrains this viewport before the buttons, so their widths are
    // already excluded. Count the same fixed root widths that the adapter will use.
    private fun split() = fitCandidatePrefix(
        allCandidates.size, view.width, view.paddingLeft, view.paddingRight,
        dividerWidth = dividerDrawable.intrinsicWidth,
        availableHeight = view.height - view.paddingTop - view.paddingBottom - 2 * candidateItemHorizontalPadding(),
        itemHeight = candidateMeasurement.height(),
    ) { candidateItemWidth(allCandidates[it]) }

    private fun renderCandidateWindow(total: Int) {
        val count = if (expanded) split().count else allCandidates.size
        val candidates = if (count == allCandidates.size) allCandidates else allCandidates.copyOfRange(0, count)
        adapter.setExpandedWidths(if (expanded) IntArray(count) { candidateItemWidth(candidates[it]) } else null)
        adapter.updateCandidates(candidates, total, allActiveIndex, 0)
        if (expanded) refreshExpanded()
    }

    private fun scheduleCapacityUpdate() {
        cancelCandidateAnimation()
        if (capacityUpdateScheduled) return
        capacityUpdateScheduled = true
        view.post {
            capacityUpdateScheduled = false
            if (expanded) renderCandidateWindow(adapter.total) else refreshExpanded()
        }
    }

    private val fillStyle by AppPrefs.getInstance().keyboard.horizontalCandidateStyle
    private val highlightFirstCandidate by AppPrefs.getInstance().keyboard.highlightFirstCandidate
    private val horizontalCandidateOverflowScroll =
        AppPrefs.getInstance().keyboard.horizontalCandidateOverflowScroll
    private val candidateIndexBadgePref = AppPrefs.getInstance().keyboard.showCandidateIndexBadge
    private val candidateIndexBadgePositionPref =
        AppPrefs.getInstance().keyboard.candidateIndexBadgePosition
    private val candidateIndexBadgeContentPref =
        AppPrefs.getInstance().keyboard.candidateIndexBadgeContent
    private var horizontalOverflowEnabled = horizontalCandidateOverflowScroll.getValue()
    private var candidateIndexBadgeEnabled = candidateIndexBadgePref.getValue()
    private var candidateIndexBadgePosition = candidateIndexBadgePositionPref.getValue()
    private var candidateIndexBadgeContent = candidateIndexBadgeContentPref.getValue()
    private var adapterCreated = false
    private val maxSpanCountPref by lazy {
        AppPrefs.getInstance().keyboard.run {
            if (context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT)
                expandedCandidateGridSpanCount
            else
                expandedCandidateGridSpanCountLandscape
        }
    }

    /**
     * Cached [maxSpanCountPref] value.
     *
     * Read on every candidate update before, i.e. potentially several times per keystroke, and
     * ManagedPreference reads go through SharedPreferences (see E5). Invalidated by
     * [invalidateMaxSpanCount], which the view-size change hook calls — the same point at which
     * a span-count change can take visual effect anyway.
     */
    private var cachedMaxSpanCount = 0

    private fun maxSpanCount(): Int {
        if (cachedMaxSpanCount <= 0) {
            cachedMaxSpanCount = maxSpanCountPref.getValue().coerceAtLeast(1)
        }
        return cachedMaxSpanCount
    }

    private fun invalidateMaxSpanCount() {
        cachedMaxSpanCount = 0
    }

    private var layoutMinWidth = 0
    private var layoutFlexGrow = 0f

    private var horizontalPagedContext: CandidateActionContext? = null
    private var horizontalLoadedCandidates: Array<CandidateWord> = emptyArray()
    private var horizontalHasMore = false
    private var horizontalLoading = false
    private var horizontalLoadEpoch = 0L
    private var horizontalLoadJob: Job? = null

    /**
     * 候选项的尺寸常量。
     *
     * 这些数值同时被两处使用：真正的 item 测量（[HorizontalCandidateViewAdapter.onCreateViewHolder]）
     * 与 [predictRowOverflow] 的宽度预测。放在同一处是为了让两边**永远同一个口径**
     * ——一旦分叉，预测就会与真实布局不符，候选行会在两种排布之间抖动。
     *
     * **不跟随「工具栏大小」**：候选格子若跟着工具栏一起长大，可见候选个数会骤减
     * （候选条总宽是屏宽，不随百分比变化），而且与候选字号的观感会脱节。
     * 工具栏百分比只管工具栏自身。
     *
     * 结构上，一个候选项有三层（详见 [CandidateItemUi]）：
     * `root`(格子，四边各留 [ITEM_HORIZONTAL_PADDING_DP] 外间距)
     * → `content`(高亮层，左右再收 [candidateHighlightPaddingDp]) → `text`。
     * 所以格子的实际占用宽 = `文字宽 + 2 * (外间距 + 高亮边距)`。
     */
    private fun candidateItemMinWidth(): Int = context.dp(ITEM_MIN_WIDTH_DP)

    private fun candidateItemHorizontalPadding(): Int = context.dp(ITEM_HORIZONTAL_PADDING_DP)

    companion object {
        private const val ITEM_MIN_WIDTH_DP = 40

        /**
         * 格子边缘 ↔ 高亮之间的外间距（dp），**四边相同**：左右决定格子之间的留白，上下决定
         * 高亮距格子上下的距离（高亮不再上下贴边）。
         *
         * 取 4，与 boomker/fcitx5-android 的 `HORIZONTAL_CANDIDATE_OUTER_PADDING_DP` /
         * `HORIZONTAL_CANDIDATE_VERTICAL_PADDING_DP`（两者同值）一致。历史值是 10：那时高亮直接
         * 铺满整格，格子间距就是这 10dp；现在高亮改画在内层 content 上、格子留白由「外间距 +
         * 高亮边距」共同构成，若外间距仍留 10，则最小宽格子留给文字的可用宽只剩
         * `40 − 2*10 − 2*8 = 4dp`，短候选会被 AutoScaleTextView 压扁。
         */
        private const val ITEM_HORIZONTAL_PADDING_DP = 4
        private const val HORIZONTAL_PREFETCH_SIZE = 32
        private const val HORIZONTAL_PREFETCH_THRESHOLD = 16
        private const val MAX_FLING_VELOCITY_DP = 1820

        internal fun clampFlingVelocity(velocity: Int, maxAbs: Int): Int =
            velocity.coerceIn(-maxAbs, maxAbs)

        fun itemMinWidthDp(): Int = ITEM_MIN_WIDTH_DP

        fun itemHorizontalPaddingDp(): Int = ITEM_HORIZONTAL_PADDING_DP

        /**
         * 高亮边框 ↔ 文字之间的水平间距（dp），由主题配置项「候选栏高亮边距」控制。
         *
         * 适配器（真实测量）与 [predictRowOverflow]（宽度预测）都必须走这里取值，保证同口径。
         * 这里**现读**偏好而不是缓存成常量：候选项每次编码更新都会重建，改设置后下一次输入即
         * 生效，符合 `CandidateItemUi` 不注册偏好监听的设计（见 AGENTS.md 相关条目）。
         */
        fun candidateHighlightPaddingDp(): Int =
            ThemeManager.prefs.candidateBarHighlightInset.getValue()
    }

    /**
     * (for [HorizontalCandidateMode.AutoFillWidth] only)
     * Second layout pass is needed when:
     * [^1] total candidates count < maxSpanCount && [^2] RecyclerView cannot display all of them
     * In that case, displayed candidates should be stretched evenly (by setting flexGrow to 1.0f).
     */
    private var secondLayoutPassNeeded = false
    private var secondLayoutPassDone = false
    private var highlightMovedInCurrentComposition = false
    private var lastPagedCandidatesSnapshot: Array<CandidateWord> = emptyArray()
    private var lastPagedCursor = -1
    private var lastPagedHasPrev = false
    private var lastPagedData: PagedCandidateEvent.Data? = null
    private var lastRenderedCandidatesSnapshot: Array<CandidateWord> = emptyArray()
    private var lastRenderedActiveIndex = Int.MIN_VALUE

    private var pendingLegacyCandidateUpdate: Runnable? = null

    /**
     * 候选数据版本号，只在候选内容（或总数）真的变化时前进；
     * 展开面板的取数请求同时带上 offset 和它，见 [ExpandedCandidateRefreshRequest]。
     */
    private val candidateGeneration = CandidateGenerationTracker()

    /**
     * 最近一次真正下发过的展开面板取数请求。
     *
     * 布局每完成一次都会请求一次刷新，同一个 (offset, generation) 重复下发会让展开面板
     * 反复 `resetPosition()` + 重新分页（全部可见项 rebind）。
     * 新会话（[onStartInput]）会清空它，保证 Rime 重启 / 输入法切换后第一次请求一定通过。
     */
    private var lastExpandedRefreshRequest: ExpandedCandidateRefreshRequest? = null

    override fun onStartInput(info: EditorInfo, capFlags: CapabilityFlags, restarting: Boolean) {
        cancelCandidateAnimation()
        candidateTouchEpoch++
        candidateTouchActive = false
        pendingTouchUpdate = null
        resetHorizontalPaging()
        // New input session should not inherit paged-candidate flow state from previous one.
        lastPagedData = null
        // 新会话（含 Rime 重启、切换输入法）的 generation 必须前进：否则即使新会话的候选
        // 内容与旧会话完全一样，(offset, generation) 也会与上次相同而被去重吞掉，展开面板
        // 会继续显示旧会话分页到的那一段候选。
        candidateGeneration.onSessionStart()
        lastExpandedRefreshRequest = null
    }

    // Since expanded candidate window is created once the expand button was clicked,
    // we need to replay the last refresh request
    private val _expandedCandidateRefresh = MutableSharedFlow<ExpandedCandidateRefreshRequest>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    val expandedCandidateRefresh = _expandedCandidateRefresh.asSharedFlow()

    fun isCurrentExpandedRequest(request: ExpandedCandidateRefreshRequest): Boolean =
        request.generation == candidateGeneration.value && request == lastExpandedRefreshRequest

    fun matchesExpandedCandidate(request: ExpandedCandidateRefreshRequest, candidate: CandidateWord): Boolean {
        val expected = allCandidates.getOrNull(request.offset)
        return if (expected != null) {
            matchesExpandedCandidateIdentity(expected, candidate)
        } else {
            candidate.selectionTarget?.context == allCandidates.firstOrNull()?.selectionTarget?.context
        }
    }


    private fun refreshExpanded() {
        val expandedOffset = split().count
        val request = ExpandedCandidateRefreshRequest(
            expandedOffset, candidateGeneration.value,
        )
        // 一次按键可以触发多个布局 pass（双斜杠期间每个 pass 都会走到这里），
        // 取数起点或候选版本变化时才下发。
        // 另外注意：下发失败时不能记账，否则一次真正需要的刷新会被吞掉。
        if (
            ExpandedCandidateRefreshRequest.shouldEmit(lastExpandedRefreshRequest, request) &&
            _expandedCandidateRefresh.tryEmit(request)
        ) {
            lastExpandedRefreshRequest = request
        }
        bar.expandButtonStateMachine.push(
            ExpandedCandidatesUpdated,
            ExpandedCandidatesEmpty to (adapter.total >= 0 && adapter.total <= expandedOffset)
        )
    }

    private fun resetHorizontalPaging() {
        horizontalLoadEpoch++
        horizontalLoadJob?.cancel()
        horizontalLoadJob = null
        horizontalPagedContext = null
        horizontalLoadedCandidates = emptyArray()
        horizontalHasMore = false
        horizontalLoading = false
    }

    private fun maybeLoadMoreHorizontalCandidates() {
        if (!horizontalHasMore || horizontalLoading) return
        val expectedContext = horizontalPagedContext ?: return
        val offset = horizontalLoadedCandidates.size
        if (offset <= 0) return
        val epoch = horizontalLoadEpoch
        horizontalLoading = true
        horizontalLoadJob = service.lifecycleScope.launch {
            val batch = try {
                fcitx.runOnReady { getCandidates(offset, HORIZONTAL_PREFETCH_SIZE) }
            } catch (_: CancellationException) {
                return@launch
            } catch (_: FcitxDisconnectedException) {
                return@launch
            } finally {
                if (epoch == horizontalLoadEpoch) {
                    horizontalLoading = false
                }
            }
            if (epoch != horizontalLoadEpoch || horizontalPagedContext != expectedContext) return@launch
            if (batch.isEmpty() || batch.any { it.selectionTarget?.context != expectedContext }) {
                horizontalHasMore = false
                return@launch
            }
            val applyBatch = {
                if (epoch == horizontalLoadEpoch && horizontalPagedContext == expectedContext) {
                    val merged = horizontalLoadedCandidates + batch
                    horizontalLoadedCandidates = merged
                    horizontalHasMore = batch.size >= HORIZONTAL_PREFETCH_SIZE
                    // Same engine composition/context: appending horizontal tail items must not
                    // bump candidateGeneration and trigger an expanded-panel reload.
                    updateCandidates(merged, -1, lastRenderedActiveIndex, advanceGeneration = false)
                }
            }
            if (candidateTouchActive) {
                val previousPending = pendingTouchUpdate
                pendingTouchUpdate = {
                    previousPending?.invoke()
                    applyBatch()
                }
            } else {
                applyBatch()
            }
        }
    }

    private fun isCandidateFullyVisible(index: Int): Boolean {
        val child = layoutManager.findViewByPosition(index) ?: return false
        val leftBound = view.paddingLeft
        val rightBound = view.width - view.paddingRight
        return child.left >= leftBound && child.right <= rightBound
    }

    /**
     * Scroll the horizontal candidate strip so the highlighted candidate is visible without
     * discarding earlier candidates (users can freely swipe left/right to browse all loaded items).
     */
    private fun ensureActiveCandidateVisible(
        originalCandidates: Array<CandidateWord>,
        total: Int,
        activeIndex: Int,
    ) {
        if (expanded) return
        if (view.isComputingLayout) {
            // The posted drain can still lose a race with a newer layout pass;
            // never mutate scroll/layout from inside layout — re-queue and return.
            pendingEnsureVisible = Triple(originalCandidates, total, activeIndex)
            scheduleEnsureVisibleDrain()
            return
        }
        if (activeIndex !in adapter.candidates.indices) {
            return
        }
        if (isCandidateFullyVisible(activeIndex)) {
            return
        }
        layoutManager.scrollToPosition(activeIndex)
    }

    fun setHorizontalOverflowEnabled(enabled: Boolean) {
        if (horizontalOverflowEnabled == enabled) return
        horizontalOverflowEnabled = enabled
        if (adapterCreated) {
            adapter.setHorizontalOverflowEnabled(enabled)
        }
    }

    fun setCandidateIndexBadgeEnabled(enabled: Boolean) {
        if (candidateIndexBadgeEnabled == enabled) return
        candidateIndexBadgeEnabled = enabled
        if (adapterCreated) {
            adapter.setCandidateIndexBadgeEnabled(enabled)
            updateCandidates(allCandidates, adapter.total, allActiveIndex)
        }
    }

    fun setCandidateIndexBadgePosition(position: CandidateIndexBadgePosition) {
        if (candidateIndexBadgePosition == position) return
        candidateIndexBadgePosition = position
        if (adapterCreated) {
            adapter.setCandidateIndexBadgePosition(position)
        }
    }

    fun setCandidateIndexBadgeContent(content: CandidateIndexBadgeContent) {
        if (candidateIndexBadgeContent == content) return
        candidateIndexBadgeContent = content
        if (adapterCreated) {
            adapter.setCandidateIndexBadgeContent(content)
        }
    }

    val adapter: HorizontalCandidateViewAdapter by lazy {
        adapterCreated = true
        object : HorizontalCandidateViewAdapter(
            theme,
            horizontalOverflowEnabled,
            candidateIndexBadgeEnabled,
            candidateIndexBadgePosition,
            candidateIndexBadgeContent,
        ) {
            override fun onBindViewHolder(holder: CandidateViewHolder, position: Int) =
                org.fcitx.fcitx5.android.utils.P4ViewTiming.spanLazy("candidate.bind", { "horizontal" }, { org.fcitx.fcitx5.android.utils.P4ViewTiming.viewId(holder.itemView) }) {
                super.onBindViewHolder(holder, position)
                holder.itemView.setOnClickListener {
                    val target = holder.selectionFor(adapter.candidates.getOrNull(holder.bindingAdapterPosition))
                        ?: return@setOnClickListener
                    service.postCandidateSelection(target)
                }
                holder.itemView.setOnLongClickListener {
                    val target = holder.selectionFor(adapter.candidates.getOrNull(holder.bindingAdapterPosition))
                        ?: return@setOnLongClickListener true
                    inputView.showCandidateActionMenu(target.index, holder.candidate.text, holder.ui.root,
                        global = target.global, expectedContext = target.context)
                    true
                }
                inputView.bindCandidateGesture(
                    holder.ui.root,
                    holder.candidate.text
                ) { holder.currentIndex(adapter.indexOffset) }
            }

            override fun onViewRecycled(holder: CandidateViewHolder) {
                holder.itemView.setOnClickListener(null)
                holder.itemView.setOnLongClickListener(null)
                inputView.unbindCandidateGesture(holder.ui.root)
                super.onViewRecycled(holder)
            }
        }
    }

    val layoutManager: LinearLayoutManager by lazy {
        object : LinearLayoutManager(context, RecyclerView.HORIZONTAL, false) {
            override fun canScrollVertically() = false
            override fun canScrollHorizontally() = !expanded && super.canScrollHorizontally()
            override fun onLayoutCompleted(state: RecyclerView.State) {
                super.onLayoutCompleted(state)
                refreshExpanded()
                // Must not touch the adapter synchronously here: we are inside
                // dispatchLayout, and any notify* crashes with "Cannot call this
                // method while RecyclerView is computing a layout or scrolling"
                // (double-slash repro). Coalesce into one posted drain so a stale
                // first-slash follow-up can never clobber a newer second-slash list.
                if (pendingEnsureVisible != null) {
                    scheduleEnsureVisibleDrain()
                }
            }
        }.apply {
            isItemPrefetchEnabled = true
            initialPrefetchItemCount = 8
        }
    }

    private val verticalDividerDecoration by lazy {
        object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: Rect,
                view: View,
                parent: RecyclerView,
                state: RecyclerView.State
            ) {
                if (parent.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                    outRect.left = dividerDrawable.intrinsicWidth
                } else {
                    outRect.right = dividerDrawable.intrinsicWidth
                }
            }

            override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
                val vInset = parent.dp(8)
                val isRtl = parent.layoutDirection == View.LAYOUT_DIRECTION_RTL
                for (i in 0 until parent.childCount) {
                    val child = parent.getChildAt(i)
                    val lp = child.layoutParams as RecyclerView.LayoutParams
                    val left: Int
                    val right: Int
                    if (isRtl) {
                        right = child.left - lp.leftMargin
                        left = right - dividerDrawable.intrinsicWidth
                    } else {
                        left = child.right + lp.rightMargin
                        right = left + dividerDrawable.intrinsicWidth
                    }
                    val top = child.top - lp.topMargin
                    val bottom = child.bottom + lp.bottomMargin
                    dividerDrawable.setBounds(left, top + vInset, right, bottom - vInset)
                    dividerDrawable.draw(c)
                }
            }
        }
    }

    private val dividerDrawable by lazy {
        ShapeDrawable(RectShape()).apply {
            val intrinsicSize = max(1, context.dp(1))
            intrinsicWidth = intrinsicSize
            intrinsicHeight = intrinsicSize
            paint.color = theme.dividerColor
        }
    }

    private val candidateMeasurement by lazy { CandidateTextMeasurement(context) }

    private fun candidateItemWidth(candidate: CandidateWord): Int = max(
        candidateItemMinWidth(),
        candidateMeasurement.width(candidate) + 2 * (candidateItemHorizontalPadding() + context.dp(candidateHighlightPaddingDp())),
    )

    /**
     * Uses the same natural root width as the expanded prefix, plus one divider per
     * item. Neither attached child counts nor partially visible words imply capacity.
     */
    private fun predictRowOverflow(candidates: Array<CandidateWord>): Boolean {
        val available = view.width - view.paddingLeft - view.paddingRight
        if (available <= 0 || candidates.isEmpty()) {
            // Not laid out yet or nothing to display; fall back to discovery.
            return false
        }
        return fitCandidatePrefix(candidates.size, available, dividerWidth = dividerDrawable.intrinsicWidth) {
            candidateItemWidth(candidates[it])
        }.count < candidates.size
    }

    private var pendingEnsureVisible: Triple<Array<CandidateWord>, Int, Int>? = null
    private var ensureVisibleDrainScheduled = false

    /**
     * Drain [pendingEnsureVisible] outside the layout pass.
     *
     * Called only from a posted runnable, never synchronously from
     * `onLayoutCompleted`: adapter notify* calls (notably
     * notifyItemRangeRemoved) throw IllegalStateException while RecyclerView is
     * computing a layout or scrolling, which is exactly the context of
     * onLayoutCompleted (double-slash repro). Pending requests are coalesced:
     * only the newest candidate list is drained, and a newer [updateCandidates]
     * list that arrives while a drain is queued replaces the stale one.
     */
    private fun scheduleEnsureVisibleDrain() {
        if (ensureVisibleDrainScheduled) return
        ensureVisibleDrainScheduled = true
        view.post {
            ensureVisibleDrainScheduled = false
            val pending = pendingEnsureVisible ?: return@post
            pendingEnsureVisible = null
            ensureActiveCandidateVisible(pending.first, pending.second, pending.third)
        }
    }

    override val view by lazy {
        object : org.fcitx.fcitx5.android.utils.P4TimingRecyclerView(context, "view.candidate_strip") {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    candidateTouchEpoch++
                    candidateTouchActive = true
                }
                return try {
                    super.dispatchTouchEvent(event)
                } finally {
                    if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                        // Finish the click against the displayed holder before applying an idle
                        // correction that would move or rebind the item underneath the finger.
                        // View may post performClick during ACTION_UP. Enqueue after it,
                        // and read the latest pending event only when this runnable runs.
                        val epoch = candidateTouchEpoch
                        post {
                            if (candidateTouchEpoch == epoch) {
                                candidateTouchActive = false
                                val pending = pendingTouchUpdate
                                pendingTouchUpdate = null
                                pending?.invoke()
                            }
                        }
                    }
                }
            }

            override fun fling(velocityX: Int, velocityY: Int): Boolean {
                val maxAbs = context.dp(MAX_FLING_VELOCITY_DP)
                return super.fling(clampFlingVelocity(velocityX, maxAbs), velocityY)
            }

            override fun onDetachedFromWindow() {
                cancelCandidateAnimation()
                candidateTouchEpoch++
                candidateTouchActive = false
                pendingTouchUpdate = null
                resetHorizontalPaging()
                super.onDetachedFromWindow()
            }

            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                // A size change is also when a span-count preference change becomes visible, so
                // re-read it here instead of on every candidate update (see E5).
                invalidateMaxSpanCount()
                scheduleCapacityUpdate()
            }
        }.apply {
            id = R.id.candidate_view
            itemAnimator = null
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            setItemViewCacheSize(12)
            recycledViewPool.setMaxRecycledViews(0, 24)
            adapter = this@HorizontalCandidateComponent.adapter
            layoutManager = this@HorizontalCandidateComponent.layoutManager
            addItemDecoration(verticalDividerDecoration)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val forward = if (recyclerView.layoutDirection == View.LAYOUT_DIRECTION_RTL) dx < 0 else dx > 0
                    if (!forward || !horizontalHasMore || horizontalLoading) return
                    val lastVisible = this@HorizontalCandidateComponent.layoutManager.findLastVisibleItemPosition()
                    if (lastVisible != RecyclerView.NO_POSITION &&
                        lastVisible >= horizontalLoadedCandidates.size - HORIZONTAL_PREFETCH_THRESHOLD
                    ) {
                        maybeLoadMoreHorizontalCandidates()
                    }
                }
            })
        }
    }

    override fun onCandidateUpdate(data: FcitxEvent.CandidateListEvent.Data) {
        if (candidateTouchActive) {
            pendingTouchUpdate = { onCandidateUpdate(data) }
            return
        }
        pendingTouchUpdate = null
        // This is an actual list-mode snapshot, not a duplicate of a paged event.
        // Switching modes must take effect immediately, even within the same frame.
        resetHorizontalPaging()
        lastPagedData = null
        lastRenderedCandidatesSnapshot = emptyArray()
        lastRenderedActiveIndex = Int.MIN_VALUE
        val candidates = data.candidates
        val total = data.total
        pendingLegacyCandidateUpdate?.let(view::removeCallbacks)
        val update = Runnable {
            pendingLegacyCandidateUpdate = null
            // CandidateListEvent doesn't provide cursor info; the cursor is at 0 by default.
            updateCandidates(candidates, total, if (highlightFirstCandidate) 0 else -1)
            layoutManager.scrollToPosition(0)
        }
        pendingLegacyCandidateUpdate = update
        // Run synchronously when already on the main thread to avoid an extra frame delay;
        // fall back to posting for off-main-thread delivery.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            update.run()
        } else {
            view.post(update)
        }
    }

    override fun onPagedCandidateUpdate(data: PagedCandidateEvent.Data) {
        if (candidateTouchActive) {
            pendingTouchUpdate = { onPagedCandidateUpdate(data) }
            return
        }
        pendingTouchUpdate = null
        pendingLegacyCandidateUpdate?.let(view::removeCallbacks)
        pendingLegacyCandidateUpdate = null
        val candidates = data.candidates
        if (data == lastPagedData && candidates.sameSelectionTargets(lastPagedData?.candidates.orEmpty())) {
            return
        }
        lastPagedData = data
        val cursorIndex = data.cursorIndex
        val normalizedCursor = when {
            cursorIndex in candidates.indices -> cursorIndex
            // Some engines may expose a global cursor index in paged mode.
            cursorIndex >= 0 && candidates.isNotEmpty() -> cursorIndex % candidates.size
            else -> -1
        }

        val isNewFirstPageSnapshot =
            !data.hasPrev && !candidates.contentEquals(lastPagedCandidatesSnapshot)
        if (isNewFirstPageSnapshot) {
            // New composing snapshot on the first page; keep it unhighlighted until moved
            // (unless the "highlight first candidate" preference is enabled).
            highlightMovedInCurrentComposition = false
            // Reset movement baseline for the new snapshot to avoid false positive move detection.
            lastPagedCursor = normalizedCursor
            lastPagedHasPrev = data.hasPrev
        }

        if (!highlightMovedInCurrentComposition && !isNewFirstPageSnapshot) {
            val cursorChanged = lastPagedCursor >= 0 && normalizedCursor >= 0 && normalizedCursor != lastPagedCursor
            val pageChanged = data.hasPrev != lastPagedHasPrev
            if (cursorChanged || pageChanged) {
                highlightMovedInCurrentComposition = true
            }
        }

        val effectiveActiveIndex = if (
            !highlightFirstCandidate &&
            !highlightMovedInCurrentComposition &&
            normalizedCursor == 0
        ) {
            -1
        } else {
            normalizedCursor
        }

        val samePresentation =
            candidates.contentEquals(lastRenderedCandidatesSnapshot) &&
            effectiveActiveIndex == lastRenderedActiveIndex

        // Keep direct array references as snapshots; contentEquals avoids the
        // per-keystroke asList() wrapper allocations.
        lastPagedCandidatesSnapshot = candidates
        lastPagedCursor = normalizedCursor
        lastPagedHasPrev = data.hasPrev
        lastRenderedCandidatesSnapshot = candidates
        lastRenderedActiveIndex = effectiveActiveIndex

        if (samePresentation && allCandidates.size == candidates.size && adapter.updateSelectionTargets(candidates)) {
            // A lazy tail may change while this visible page stays identical.
            // Advance its load version and click targets without re-binding text.
            allCandidates = candidates
            allActiveIndex = effectiveActiveIndex
            if (candidateGeneration.onCandidates(candidates, -1)) {
                cancelCandidateAnimation()
                refreshExpanded()
            }
            if (pendingEnsureVisible != null) pendingEnsureVisible = Triple(candidates, -1, effectiveActiveIndex)
            return
        }
        resetHorizontalPaging()
        updateCandidates(candidates, -1, effectiveActiveIndex)
        if (isNewFirstPageSnapshot) {
            layoutManager.scrollToPosition(0)
        }
        val nextContext = candidates.firstOrNull()?.selectionTarget?.context
        if (data.hasNext && !data.hasPrev && nextContext != null && candidates.isNotEmpty()) {
            horizontalPagedContext = nextContext
            horizontalLoadedCandidates = candidates
            horizontalHasMore = true
            maybeLoadMoreHorizontalCandidates()
        }
    }

    private fun updateCandidates(
        candidates: Array<CandidateWord>,
        total: Int,
        activeIndex: Int,
        advanceGeneration: Boolean = true,
    ) {
        val sameWindow = adapter.total == total && allActiveIndex == activeIndex && allCandidates.contentEquals(candidates)
        // 先推进 generation 再更新 adapter：adapter 的 notify 会触发一次布局，
        // 那次布局的 onLayoutCompleted 正是读取 generation 的地方。
        // 候选内容没变（例如只移动了高亮）或仅横向追加同一代次的尾部候选时，
        // generation 不动，展开面板就不会重新分页。
        val generationChanged = if (advanceGeneration) {
            candidateGeneration.onCandidates(candidates, total)
        } else {
            false
        }
        if (generationChanged) cancelCandidateAnimation()
        allCandidates = candidates
        allActiveIndex = activeIndex
        // Always use natural fixed candidate width & spacing regardless of candidate count or
        // candidate bar width so horizontal scrolling feels uniform across all inputs.
        layoutMinWidth = 0
        layoutFlexGrow = 0f
        secondLayoutPassNeeded = false
        secondLayoutPassDone = false
        // Phase 0 perf tracing: candidate binding/notify on the UI thread.
        trace("updateCandidates") {
            renderCandidateWindow(total)
        }
        pendingEnsureVisible = Triple(candidates, total, activeIndex)
        if (generationChanged && sameWindow) refreshExpanded()
        // not sure why empty candidates won't trigger `FlexboxLayoutManager#onLayoutCompleted()`
        if (candidates.isEmpty()) {
            refreshExpanded()
        }
    }
}
