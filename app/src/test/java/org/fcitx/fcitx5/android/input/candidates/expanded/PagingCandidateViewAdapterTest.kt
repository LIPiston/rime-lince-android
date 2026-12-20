/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates.expanded

import android.app.Activity
import kotlin.math.roundToInt
import android.os.Looper
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.view.View
import android.view.ViewGroup
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.paging.PagingData
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.CandidateActionContext
import org.fcitx.fcitx5.android.core.CandidateSelectionTarget
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.candidates.CandidateViewHolder
import org.fcitx.fcitx5.android.input.candidates.expanded.window.BaseExpandedCandidateWindow
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class PagingCandidateViewAdapterTest {
    @Test fun newOffsetIsAcceptedAndRebindingKeepsTheDisplayedSelectionTarget() = fixture { view, adapter, candidates ->
        val holder = view.findViewHolderForAdapterPosition(0) as CandidateViewHolder
        adapter.refreshWithOffset(8, 11)
        assertEquals(8, adapter.offset)
        assertEquals(11L, adapter.generation)
        assertEquals(candidates[0].selectionTarget, holder.selectionFor(adapter.peek(0)))
        adapter.onBindViewHolder(holder, 0)
        assertEquals(8, holder.idx)
        assertRenderingAndTarget(holder, adapter, candidates)
    }

    @Test fun newCandidateGenerationIsAcceptedAtTheSameOffset() = fixture { view, adapter, candidates ->
        adapter.refreshWithOffset(5, 12)
        assertEquals(5, adapter.offset)
        assertEquals(12L, adapter.generation)
        val holder = view.findViewHolderForAdapterPosition(0) as CandidateViewHolder
        adapter.onBindViewHolder(holder, 0)
        assertEquals(5, holder.idx)
        assertRenderingAndTarget(holder, adapter, candidates)
    }

    @Test fun identicalRequestDoesNotRebindTheDisplayedPage() = fixture { view, adapter, candidates ->
        adapter.fullBinds = 0
        adapter.refreshWithOffset(5, 11)
        layout(view)
        assertEquals(0, adapter.fullBinds)
        assertRenderingAndTarget(view.findViewHolderForAdapterPosition(0) as CandidateViewHolder, adapter, candidates)
    }

    @Test fun bindingOneRowDoesNotConsumeTheNewOffsetRequest() = fixture { view, adapter, candidates ->
        adapter.onBindViewHolder(view.findViewHolderForAdapterPosition(0) as CandidateViewHolder, 0)
        adapter.refreshWithOffset(8, 11)
        assertEquals(8, adapter.offset)
        assertEquals(11L, adapter.generation)
        for (position in candidates.indices) {
            val holder = view.findViewHolderForAdapterPosition(position) as CandidateViewHolder
            adapter.onBindViewHolder(holder, position)
            assertEquals(8 + position, holder.idx)
            assertRenderingAndTarget(holder, adapter, candidates, position)
        }
    }

    @Test fun pagingRequestReachesTheAdapterThroughTheExistingWindowAfterOneRowBinds() = fixture { view, adapter, candidates ->
        val window = Window(adapter, view.layoutManager!!)
        adapter.onBindViewHolder(view.findViewHolderForAdapterPosition(0) as CandidateViewHolder, 0)
        val request = ExpandedCandidateRefreshRequest(5, 12)
        val runRefresh = BaseExpandedCandidateWindow::class.java.getDeclaredMethod(
            "runOffsetRefresh", ExpandedCandidateRefreshRequest::class.java,
        ).apply { isAccessible = true }
        runRefresh.invoke(window, request)
        assertEquals(5, adapter.offset)
        assertEquals(12L, adapter.generation)
        for (position in candidates.indices) {
            val holder = view.findViewHolderForAdapterPosition(position) as CandidateViewHolder
            adapter.onBindViewHolder(holder, position)
            assertEquals(5 + position, holder.idx)
            assertRenderingAndTarget(holder, adapter, candidates, position)
        }
        adapter.fullBinds = 0
        runRefresh.invoke(window, request)
        layout(view)
        assertEquals(0, adapter.fullBinds)
    }

    private class Window(
        override val adapter: PagingCandidateViewAdapter,
        override val layoutManager: RecyclerView.LayoutManager,
    ) : BaseExpandedCandidateWindow<Window>(Window::class) {
        override fun onCreateCandidateLayout(): ExpandedCandidateLayout = error("offset refresh must preserve the existing layout")
        override fun prevPage() {}
        override fun nextPage() {}
    }

    private fun assertRenderingAndTarget(holder: CandidateViewHolder, adapter: PagingCandidateViewAdapter,
        candidates: List<CandidateWord>, position: Int = 0) {
        val candidate = candidates[position]
        val text = (holder.ui.root.getChildAt(0) as ViewGroup).getChildAt(0) as AutoScaleTextView
        assertEquals("body comment", text.text.toString())
        assertEquals(AutoScaleTextView(text.context).typeface, text.typeface)
        assertEquals(20f * text.resources.displayMetrics.scaledDensity, text.textSize, 0.01f)
        val commentPaint = TextPaint(text.paint).apply {
            // Robolectric legacy Paint copies omit its shadow-held typeface.
            typeface = text.typeface
            (text.text as Spanned).getSpans(5, 6, CharacterStyle::class.java).forEach { it.updateDrawState(this) }
        }
        assertEquals(text.typeface, commentPaint.typeface)
        assertEquals((14f * text.resources.displayMetrics.scaledDensity).roundToInt().toFloat(), commentPaint.textSize, 0.01f)
        // Styling/offset changes never manufacture a target for the still displayed page.
        assertEquals(candidate.selectionTarget, holder.selectionFor(adapter.peek(position)))
        assertNull(holder.selectionFor(null))
        assertNull(holder.selectionFor(CandidateWord("1 ", "not-yet-displayed", "comment", true).apply {
            selectionTarget = CandidateSelectionTarget(CandidateActionContext(9, 12), 8, true)
        }))
    }

    private class Adapter : PagingCandidateViewAdapter(ThemePreset.MaterialLight) {
        var fullBinds = 0
        override fun onBindViewHolder(holder: CandidateViewHolder, position: Int) {
            fullBinds++
            super.onBindViewHolder(holder, position)
        }
    }

    private class Owner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    private fun fixture(block: (RecyclerView, Adapter, List<CandidateWord>) -> Unit) {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = Owner()
        try {
            val adapter = Adapter()
            adapter.refreshWithOffset(5, 11)
            val candidates = (5..6).mapIndexed { position, index ->
                CandidateWord("${position + 1} ", "body", "comment", true).apply {
                    selectionTarget = CandidateSelectionTarget(CandidateActionContext(9, 11), index, true)
                }
            }
            val view = RecyclerView(controller.get()).apply {
                layoutManager = LinearLayoutManager(context)
                itemAnimator = null
                this.adapter = adapter
            }
            controller.get().setContentView(view)
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
            adapter.submitData(owner.lifecycle, PagingData.from(candidates))
            layout(view)
            assertEquals(2, adapter.itemCount)
            assertNotNull(view.findViewHolderForAdapterPosition(0))
            assertNotNull(view.findViewHolderForAdapterPosition(1))
            block(view, adapter, candidates)
        } finally {
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            shadowOf(Looper.getMainLooper()).idle()
            controller.pause().stop().destroy()
        }
    }

    private fun layout(view: RecyclerView) {
        shadowOf(Looper.getMainLooper()).idle()
        view.measure(View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1400, 400)
        shadowOf(Looper.getMainLooper()).idle()
    }
}
