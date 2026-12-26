/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.bar.ui.idle

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.bar.ToolbarMetrics
import org.fcitx.fcitx5.android.input.bar.ui.EditHintRipple
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import splitties.dimensions.dp
import timber.log.Timber
import java.util.IdentityHashMap
import kotlin.math.abs

/**
 * Single-row container for the Kawaii Bar center buttons.
 *
 * Replaces the previous RecyclerView + FlexboxLayoutManager + adapter stack, which kept derived
 * layout state (flex lines, scroll anchor, cached measured views, widths read from the
 * RecyclerView's *frame* width at bind time) across width changes. That state could survive a
 * floating/docked toggle and leave the strip empty until something else forced a full rebind —
 * the reported "center toolbar goes blank" bug.
 *
 * This container owns *no* derived state: every measure/layout pass recomputes the row from the
 * measure spec it is currently given, so a width change can never leave a stale layout behind
 * and `requestLayout()` is always enough to repair the row.
 *
 * Behavior kept from the old implementation:
 * - buttons are evenly distributed while every button keeps [minButtonWidth];
 * - below that the row scrolls horizontally (drag and fling) instead of squeezing buttons;
 * - children are created and owned by `ButtonsBarUi`; this view never recycles them.
 */
class KawaiiBarRowLayout(context: Context) : ViewGroup(context) {

    /**
     * 行布局的「平分宽度」阈值：每格低于它整行就退回横向滚动。
     *
     * **不随「工具栏大小」变化**是重点——这是「调大工具栏不会让可见按钮个数骤减」的
     * 根本保证。阈值若跟着百分比长大，8 个按钮很快就满足不了，整行退回横向滚动，
     * 用户只看得见 3 个（初版 200% 时就是这样）。
     *
     * 取值 40dp 与改动前一致，避免默认外观漂移；行里每个按钮实际占 [BUTTON_FOOTPRINT_DP]。
     */
    val minButtonWidth: Int
        get() = context.dp(ToolbarMetrics.MIN_BUTTON_WIDTH_DP)

    /** Total horizontal margin consumed by one button (2dp on each side). */
    private val buttonSpacing: Int = context.dp(4)

    private val barHeight: Int
        get() = KawaiiBarComponent.resolveHeightPx(context)

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minimumFlingVelocity = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private val maximumFlingVelocity = ViewConfiguration.get(context).scaledMaximumFlingVelocity

    private val scroller = OverScroller(context)
    private var velocityTracker: VelocityTracker? = null
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var dragging = false

    @Deprecated("Kawaii Bar buttons always use even distribution")
    var buttonPosition: Int? = null
    private var startOffset = 0

    /** Editing disables the row's scroll gesture so a drag can reorder its children. */
    var editing = false
        set(value) {
            val changed = field != value
            field = value
            isClickable = value
            isLongClickable = value
            abortFling()
            resetEditGesture()
            if (value) {
                editHintRipple.start()
                if (changed) {
                    for (i in 0 until childCount) {
                        val child = getChildAt(i)
                        if (child.visibility == View.VISIBLE) {
                            EditHintRipple.playPopAnimation(child)
                        }
                    }
                }
            } else {
                editHintRipple.stop()
                if (changed) {
                    for (i in 0 until childCount) {
                        EditHintRipple.resetPopAnimation(getChildAt(i))
                    }
                }
            }
        }
    private val editHintRipple = EditHintRipple.Controller(this)

    internal fun setEditRipplePaused(paused: Boolean) {
        editHintRipple.setPaused(paused)
    }
    var onButtonDrop: ((String, Int, Float, Float) -> Unit)? = null
    var onButtonDrag: ((String, Float, Float) -> Unit)? = null
    var onButtonDragFinished: (() -> Unit)? = null
    private var dragChild: View? = null
    private var dragStartX = 0f
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var draggingChild = false
    private var dropIndex = -1
    private var dropGuideX = Float.NaN
    private var dropGuideVisible = false
    private var dropPreviewMode = DropPreviewMode.NONE
    private val previewTargets = IdentityHashMap<View, PreviewTarget>()

    private enum class DropPreviewMode { NONE, INTERNAL, EXTERNAL }
    private data class PreviewTarget(val translationX: Float, val scaleX: Float)

    /** The accent line is deliberately independent of the button background theme. */
    var dropIndicatorColor: Int = Color.TRANSPARENT
        set(value) {
            field = value
            invalidate()
        }

    private val editAnimationDuration: Long
        get() = if (ToolButton.disableAnimation) 0L else 140L
    private val editAnimationInterpolator = DecelerateInterpolator()
    private val dropIndicatorPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** True when all buttons fit in a single non-scrolling row. */
    var isEvenDistributionMode = true
        private set

    /** Total width of the laid out children, including their margins and the row padding. */
    private var contentWidth = 0

    private var loggedMode = -1
    private var loggedViewport = -1
    private var loggedContent = -1

    init {
        overScrollMode = View.OVER_SCROLL_NEVER
        isHorizontalScrollBarEnabled = false
        setWillNotDraw(false)
    }

    // region measurement

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val heightSize = MeasureSpec.getSize(heightMeasureSpec)
        val heightMode = MeasureSpec.getMode(heightMeasureSpec)

        val viewport = (widthSize - paddingLeft - paddingRight).coerceAtLeast(0)
        val metrics = resolveKawaiiBarRowMetrics(
            availableWidth = viewport,
            buttonCount = childCount,
            spacing = buttonSpacing,
            minButtonWidth = minButtonWidth,
            position = null
        )
        startOffset = metrics.startOffset
        isEvenDistributionMode = metrics.evenDistribution
        isHorizontalScrollBarEnabled = !metrics.evenDistribution

        val innerHeight = if (heightMode == MeasureSpec.UNSPECIFIED || heightSize <= 0) {
            barHeight
        } else {
            (heightSize - paddingTop - paddingBottom).coerceAtLeast(0)
        }

        var measuredContent = 0
        var maxChildHeight = 0
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            val lp = child.layoutParams as MarginLayoutParams
            val childWidthSpec = when {
                metrics.evenDistribution && metrics.buttonWidth > 0 ->
                    MeasureSpec.makeMeasureSpec(metrics.buttonWidth, MeasureSpec.EXACTLY)

                // Scroll mode: intrinsic width, capped at one button's 44dp footprint. The cap
                // is what keeps the (possibly enlarged) icon inside its own格子 instead of
                // stretching the row into showing fewer buttons.
                viewport > 0 ->
                    MeasureSpec.makeMeasureSpec(
                        minOf(viewport, context.dp(ToolbarMetrics.BUTTON_FOOTPRINT_DP)),
                        MeasureSpec.AT_MOST
                    )

                // Width still unknown (first pass of a not yet measured parent): keep the
                // intrinsic size instead of squeezing the buttons to zero. The next pass with a
                // real width measures them again.
                else -> MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            }
            val childHeight = (innerHeight - lp.topMargin - lp.bottomMargin).coerceAtLeast(0)
            child.measure(childWidthSpec, MeasureSpec.makeMeasureSpec(childHeight, MeasureSpec.EXACTLY))
            measuredContent += child.measuredWidth + lp.leftMargin + lp.rightMargin
            maxChildHeight = maxOf(maxChildHeight, child.measuredHeight + lp.topMargin + lp.bottomMargin)
        }

        val measuredWidth = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> maxOf(measuredContent + paddingLeft + paddingRight, widthSize)
            else -> widthSize
        }
        val measuredHeight = when (heightMode) {
            MeasureSpec.UNSPECIFIED -> maxOf(maxChildHeight + paddingTop + paddingBottom, barHeight)
            else -> heightSize
        }
        setMeasuredDimension(measuredWidth, measuredHeight)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val height = b - t
        val innerBottom = (height - paddingBottom).coerceAtLeast(paddingTop)

        var x = paddingLeft + startOffset
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child.visibility == View.GONE) continue
            val lp = child.layoutParams as MarginLayoutParams
            x += lp.leftMargin
            val top = (paddingTop + lp.topMargin).coerceAtMost(innerBottom)
            val bottom = (innerBottom - lp.bottomMargin).coerceAtLeast(top)
            child.layout(x, top, x + child.measuredWidth, bottom)
            x += child.measuredWidth + lp.rightMargin
        }
        contentWidth = (x - paddingLeft).coerceAtLeast(0) + paddingRight
        if (isEvenDistributionMode) {
            // Even distribution always fits: any leftover offset is stale and must go.
            scroller.abortAnimation()
            if (scrollX != 0) scrollTo(0, 0)
        } else {
            clampScroll()
        }
        logLayoutStateIfChanged()
    }

    override fun onViewRemoved(child: View) {
        previewTargets.remove(child)
        super.onViewRemoved(child)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (editing && dropIndicatorColor != Color.TRANSPARENT) {
            val inactiveRings = editHintRipple.currentRings(isActive = false)
            val activeRings = editHintRipple.currentRings(isActive = true)
            if (inactiveRings.isNotEmpty() || activeRings.isNotEmpty()) {
                for (i in 0 until childCount) {
                    val child = getChildAt(i)
                    if (child.visibility != View.VISIBLE || child === dragChild && draggingChild) continue
                    val isActive = (child as? ToolButton)?.isButtonActive == true
                    val rings = if (isActive) activeRings else inactiveRings
                    if (rings.isEmpty()) continue
                    val cx = child.left + child.width / 2f + child.translationX - scrollX
                    val cy = child.top + child.height / 2f + child.translationY
                    val baseRadius = minOf(child.width, child.height) * 0.34f
                    editHintRipple.drawAt(canvas, cx, cy, baseRadius, dropIndicatorColor, rings, isActive)
                }
            }
        }
        super.dispatchDraw(canvas)
        if (!dropGuideVisible || dropGuideX.isNaN() || dropIndicatorColor == Color.TRANSPARENT) return
        dropIndicatorPaint.color = dropIndicatorColor
        val x = dropGuideX - scrollX
        val top = paddingTop + context.dp(7).toFloat()
        val bottom = (height - paddingBottom - context.dp(7)).coerceAtLeast(top.toInt()).toFloat()
        canvas.drawRoundRect(
            x - context.dp(1.5f), top, x + context.dp(1.5f), bottom,
            context.dp(1.5f), context.dp(1.5f), dropIndicatorPaint
        )
    }

    private fun logLayoutStateIfChanged() {
        val mode = if (isEvenDistributionMode) 1 else 0
        val viewport = width - paddingLeft - paddingRight
        if (mode == loggedMode && viewport == loggedViewport && contentWidth == loggedContent) return
        loggedMode = mode
        loggedViewport = viewport
        loggedContent = contentWidth
        Timber.d(
            "KawaiiBarRow: mode=${if (isEvenDistributionMode) "even" else "scroll"} " +
                "viewport=$viewport content=$contentWidth children=$childCount"
        )
    }

    // endregion

    // region horizontal scrolling

    private val maxScroll: Int
        get() = (contentWidth - (width - paddingLeft - paddingRight)).coerceAtLeast(0)

    private fun clampScroll() {
        val clamped = scrollX.coerceIn(0, maxScroll)
        if (clamped != scrollX) scrollTo(clamped, 0)
    }

    override fun computeHorizontalScrollRange(): Int = contentWidth

    override fun computeHorizontalScrollOffset(): Int = scrollX

    override fun computeHorizontalScrollExtent(): Int =
        (width - paddingLeft - paddingRight).coerceAtLeast(0)

    /**
     * Fling is driven by a self-posting runnable rather than [computeScroll]: hardware
     * accelerated children are drawn through a render node, in which case the framework does not
     * call `computeScroll()` at all.
     */
    private val flingRunnable = object : Runnable {
        override fun run() {
            if (!scroller.computeScrollOffset()) return
            val target = scroller.currX.coerceIn(0, maxScroll)
            if (target != scrollX) scrollTo(target, 0)
            if (!scroller.isFinished) postOnAnimation(this)
        }
    }

    private fun startFling(velocityX: Float) {
        removeCallbacks(flingRunnable)
        scrollTo(scrollX.coerceIn(0, maxScroll), 0)
        scroller.fling(scrollX, 0, (-velocityX).toInt(), 0, 0, maxScroll, 0, 0)
        postOnAnimation(flingRunnable)
    }

    private fun abortFling() {
        removeCallbacks(flingRunnable)
        scroller.abortAnimation()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (editing) return true
        if (isEvenDistributionMode || maxScroll == 0) {
            dragging = false
            return false
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = ev.x
                lastTouchY = ev.y
                dragging = false
                abortFling()
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - lastTouchX
                val dy = ev.y - lastTouchY
                if (!dragging && abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                    dragging = true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (editing) return editTouch(event)
        if (isEvenDistributionMode || maxScroll == 0) return super.onTouchEvent(event)
        val tracker = velocityTracker ?: VelocityTracker.obtain().also { velocityTracker = it }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x
                lastTouchY = event.y
                abortFling()
                tracker.addMovement(event)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                tracker.addMovement(event)
                val dx = event.x - lastTouchX
                if (!dragging && abs(dx) > touchSlop) dragging = true
                if (dragging) {
                    lastTouchX = event.x
                    lastTouchY = event.y
                    val target = (scrollX - dx.toInt()).coerceIn(0, maxScroll)
                    if (target != scrollX) scrollTo(target, 0)
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                tracker.addMovement(event)
                tracker.computeCurrentVelocity(1000, maximumFlingVelocity.toFloat())
                val velocityX = tracker.xVelocity
                val wasDragging = dragging
                recycleVelocityTracker()
                dragging = false
                if (wasDragging && abs(velocityX) > minimumFlingVelocity) {
                    startFling(velocityX)
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                abortFling()
                recycleVelocityTracker()
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun editTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                resetEditGesture()
                touchDownX = event.x
                touchDownY = event.y
                val contentX = event.x + scrollX
                dragChild = (0 until childCount).map(::getChildAt).firstOrNull {
                    contentX >= it.left && contentX <= it.right && event.y >= it.top && event.y <= it.bottom
                }
                dragChild?.let { dragStartX = contentX - it.left }
                draggingChild = false
        editHintRipple.setPaused(false)
                return true
            }
            MotionEvent.ACTION_MOVE -> dragChild?.let { child ->
                if (!draggingChild && (kotlin.math.abs(event.x - touchDownX) > touchSlop ||
                    kotlin.math.abs(event.y - touchDownY) > touchSlop)) {
                    draggingChild = true
                    editHintRipple.setPaused(true)
                    child.animate().cancel()
                    child.animate()
                        .alpha(0.72f)
                        .scaleX(1.06f)
                        .scaleY(1.06f)
                        .setDuration(editAnimationDuration)
                        .setInterpolator(editAnimationInterpolator)
                        .start()
                }
                if (draggingChild) {
                    val contentX = event.x + scrollX
                    child.translationX = contentX - dragStartX - child.left
                    child.translationY = event.y - touchDownY
                    child.elevation = context.dp(8).toFloat()
                    val draggedCenter = contentX - dragStartX + child.measuredWidth / 2f
                    updateEditPreview(draggedCenter)
                    (child.tag as? String)?.let { onButtonDrag?.invoke(it, event.rawX, event.rawY) }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.actionMasked == MotionEvent.ACTION_UP && draggingChild) {
                    val contentX = event.x + scrollX
                    val child = dragChild
                    if (child != null) {
                        updateEditPreview(contentX - dragStartX + child.measuredWidth / 2f)
                        (child.tag as? String)?.let { onButtonDrag?.invoke(it, event.rawX, event.rawY) }
                    }
                }
                val dropped = if (event.actionMasked == MotionEvent.ACTION_UP && draggingChild) {
                    val id = dragChild?.tag as? String
                    val callback = onButtonDrop
                    if (id != null && callback != null) Triple(id, dropIndex, callback) else null
                } else {
                    null
                }
                resetEditGesture(animateBack = dropped == null)
                onButtonDragFinished?.invoke()
                dropped?.third?.invoke(dropped.first, dropped.second, event.rawX, event.rawY)
                return true
            }
        }
        return true
    }

    /** Animate the occupied slots out of the way as the dragged button crosses them. */
    private fun updateEditPreview(draggedCenter: Float) {
        val dragged = dragChild ?: return
        dropPreviewMode = DropPreviewMode.INTERNAL
        val others = (0 until childCount).map(::getChildAt).filter { it !== dragged && it.visibility != View.GONE }
        val gap = others.count { draggedCenter > (it.left + it.right) / 2f }
        val desiredOrder = others.toMutableList().apply { add(gap, dragged) }
        val targetLefts = layoutLefts(desiredOrder)
        // The callback consumes a gap in the original order, including the source. The
        // animation preview consumes a gap after temporarily removing the source.
        dropIndex = (0 until childCount).count { index ->
            val child = getChildAt(index)
            child.visibility != View.GONE && draggedCenter > (child.left + child.right) / 2f
        }
        dropGuideX = if (gap < desiredOrder.size) {
            (targetLefts[gap] - context.dp(2)).toFloat()
        } else {
            val last = desiredOrder.lastOrNull()
            if (last == null) (paddingLeft + startOffset).toFloat()
            else (targetLefts.last() + last.measuredWidth + context.dp(2)).toFloat()
        }
        dropGuideVisible = true

        others.forEach { child ->
            val targetIndex = desiredOrder.indexOf(child)
            val targetTranslation = (targetLefts[targetIndex] - child.left).toFloat()
            animatePreview(child, targetTranslation, 1f)
        }
        invalidate()
    }

    private fun layoutLefts(order: List<View>): List<Int> {
        var x = paddingLeft + startOffset
        return order.map { child ->
            val lp = child.layoutParams as MarginLayoutParams
            x += lp.leftMargin
            val left = x
            x += child.measuredWidth + lp.rightMargin
            left
        }
    }

    /** Keep the row preview current when the dragged item originated in the status-area grid. */
    fun previewExternalDrop(sourceId: String, rawX: Float, rawY: Float, toolbarIsFull: Boolean) {
        if (!editing) return
        val location = IntArray(2).also { getLocationOnScreen(it) }
        if (rawX < location[0] || rawX > location[0] + width ||
            rawY < location[1] || rawY > location[1] + height
        ) {
            clearExternalDropPreview()
            return
        }

        val x = rawX - location[0] + scrollX
        val indexes = (0 until childCount).filter { getChildAt(it).visibility != View.GONE }
        if (indexes.isEmpty()) {
            clearExternalDropPreview()
            return
        }
        if (indexes.any { getChildAt(it).tag == sourceId }) return
        dropPreviewMode = DropPreviewMode.EXTERNAL
        val gap = indexes.count { index ->
            val child = getChildAt(index)
            x > (child.left + child.right) / 2f
        }.coerceIn(0, indexes.size)
        val capacity = toolbarIsFull
        if (capacity) {
            val targetIndex = indexes.minByOrNull { index ->
                abs(x - (getChildAt(index).left + getChildAt(index).right) / 2f)
            } ?: return
            val target = getChildAt(targetIndex)
            indexes.forEach { index ->
                val child = getChildAt(index)
                if (child === dragChild) return@forEach
                val scale = if (child === target) 1.06f else 1f
                animatePreview(child, child.translationX, scale)
            }
            dropGuideX = (target.left + target.right) / 2f
            dropIndex = indexes.indexOf(targetIndex)
            dropGuideVisible = true
            invalidate()
            return
        }

        val viewport = (width - paddingLeft - paddingRight).coerceAtLeast(0)
        val metrics = resolveKawaiiBarRowMetrics(
            availableWidth = viewport,
            buttonCount = indexes.size + 1,
            spacing = buttonSpacing,
            minButtonWidth = minButtonWidth
        )
        if (!metrics.evenDistribution || metrics.buttonWidth <= 0) {
            clearExternalDropPreview()
            return
        }
        val stride = metrics.buttonWidth + buttonSpacing
        val firstSlot = paddingLeft + metrics.startOffset
        val guide = (firstSlot + gap * stride).toFloat()
        indexes.forEachIndexed { ordinal, index ->
            val child = getChildAt(index)
            val lp = child.layoutParams as MarginLayoutParams
            val targetSlot = if (ordinal < gap) ordinal else ordinal + 1
            val targetLeft = firstSlot + targetSlot * stride + lp.leftMargin
            val targetCenter = targetLeft + metrics.buttonWidth / 2f
            val targetTranslation = targetCenter - (child.left + child.right) / 2f
            val targetScale = (metrics.buttonWidth.toFloat() / child.measuredWidth.coerceAtLeast(1)).coerceAtMost(1f)
            if (child !== dragChild) animatePreview(child, targetTranslation, targetScale)
        }
        dropGuideX = guide
        dropIndex = gap
        dropGuideVisible = true
        invalidate()
    }

    fun clearInternalDropPreview() {
        if (dropPreviewMode != DropPreviewMode.INTERNAL) return
        val dragged = dragChild
        (0 until childCount).map(::getChildAt).filter { it !== dragged }.forEach { child ->
            resetPreview(child, resetTranslationY = true, resetAlpha = true)
        }
        dropPreviewMode = DropPreviewMode.NONE
        dropGuideX = Float.NaN
        dropGuideVisible = false
        dropIndex = -1
        invalidate()
    }

    fun clearExternalDropPreview() {
        if (dropPreviewMode != DropPreviewMode.EXTERNAL) return
        val dragged = dragChild
        (0 until childCount).map(::getChildAt).filter { it !== dragged }.forEach { child ->
            resetPreview(child, resetTranslationY = true, resetAlpha = false)
        }
        dropPreviewMode = DropPreviewMode.NONE
        if (dragged == null) {
            dropGuideX = Float.NaN
            dropGuideVisible = false
        }
        invalidate()
    }

    private fun animatePreview(child: View, translationX: Float, scaleX: Float) {
        val target = PreviewTarget(translationX, scaleX)
        if (previewTargets[child] == target) return
        previewTargets[child] = target
        if (editAnimationDuration == 0L) {
            child.animate().cancel()
            child.translationX = translationX
            child.scaleX = scaleX
            child.scaleY = 1f
        } else if (abs(child.translationX - translationX) > 0.5f || abs(child.scaleX - scaleX) > 0.005f) {
            child.animate().cancel()
            child.animate()
                .translationX(translationX)
                .scaleX(scaleX)
                .scaleY(1f)
                .setDuration(editAnimationDuration)
                .setInterpolator(editAnimationInterpolator)
                .start()
        }
    }

    private fun resetPreview(child: View, resetTranslationY: Boolean, resetAlpha: Boolean) {
        val hadPreviewTarget = previewTargets.remove(child) != null
        if (!hadPreviewTarget && abs(child.translationX) <= 0.5f &&
            (!resetTranslationY || abs(child.translationY) <= 0.5f) &&
            (!resetAlpha || abs(child.alpha - 1f) <= 0.005f) &&
            abs(child.scaleX - 1f) <= 0.005f && abs(child.scaleY - 1f) <= 0.005f
        ) return
        child.animate().cancel()
        child.translationX = 0f
        if (resetTranslationY) child.translationY = 0f
        if (resetAlpha) child.alpha = 1f
        child.scaleX = 1f
        child.scaleY = 1f
    }

    private fun resetEditGesture(animateBack: Boolean = false) {
        val dragged = dragChild
        previewTargets.clear()
        dropPreviewMode = DropPreviewMode.NONE
        if (animateBack && draggingChild && editAnimationDuration > 0L) {
            (0 until childCount).map(::getChildAt).forEach { child ->
                child.animate().cancel()
                child.animate()
                    .translationX(0f)
                    .translationY(if (child === dragged) 0f else child.translationY)
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(editAnimationDuration)
                    .setInterpolator(editAnimationInterpolator)
                    .start()
            }
            dragged?.elevation = 0f
        } else {
            (0 until childCount).map(::getChildAt).forEach { child ->
                child.animate().cancel()
                child.translationX = 0f
                child.translationY = 0f
                child.alpha = 1f
                child.scaleX = 1f
                child.scaleY = 1f
                child.elevation = 0f
            }
        }
        dropGuideX = Float.NaN
        dropGuideVisible = false
        invalidate()
        dragChild = null
        draggingChild = false
        editHintRipple.setPaused(false)
        dropIndex = -1
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        abortFling()
        recycleVelocityTracker()
        dragging = false
        editing = false
        onButtonDrop = null
        onButtonDrag = null
        onButtonDragFinished?.invoke()
        onButtonDragFinished = null
        resetEditGesture()
    }

    // endregion

    // region layout params

    override fun generateDefaultLayoutParams(): LayoutParams =
        MarginLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT)

    override fun generateLayoutParams(p: LayoutParams): LayoutParams = MarginLayoutParams(p)

    override fun generateLayoutParams(attrs: AttributeSet?): LayoutParams = MarginLayoutParams(context, attrs)

    override fun checkLayoutParams(p: LayoutParams): Boolean = p is MarginLayoutParams

    // endregion
}
