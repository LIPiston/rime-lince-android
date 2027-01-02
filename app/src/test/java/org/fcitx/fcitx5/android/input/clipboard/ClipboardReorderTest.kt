/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.app.Activity
import android.net.Uri
import android.os.Looper
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.paging.PagingData
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * Regression coverage for tapping a clipboard card: markUsed bumps only timestamp, and the
 * keyboard grid must not rebind or dispatch content changes for that refresh.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w393dp-h851dp-mdpi")
class ClipboardReorderTest {

    private class TestAdapter(theme: Theme) : ClipboardAdapter(theme, 8f, true) {
        var binds = 0
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            binds++
            super.onBindViewHolder(holder, position)
        }

        override fun onPaste(entry: ClipboardEntry) {}
        override fun onPin(id: Int) {}
        override fun onUnpin(id: Int) {}
        override fun onEdit(id: Int) {}
        override fun onOpenFile(entry: ClipboardEntry) {}
        override fun onShare(entry: ClipboardEntry) {}
        override fun onSplitText(text: String) {}
        override fun onSearch(query: String) {}
        override fun onDial(number: String) {}
        override fun onOpenLink(uri: Uri) {}
        override fun onViewImage(uri: Uri) {}
        override fun onDelete(id: Int) {}
    }

    private class Owner : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }

    private fun entry(id: Int, text: String) = ClipboardEntry(
        id = id,
        text = text,
        timestamp = id.toLong(),
    )

    private fun awaitItems(adapter: TestAdapter, expected: List<ClipboardEntry>) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            if (adapter.snapshot().items == expected) return
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
        error("paging refresh timed out: ${adapter.snapshot().items}")
    }

    private fun layout(view: RecyclerView) {
        shadowOf(Looper.getMainLooper()).idle()
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, 1080, 1200)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun events(adapter: TestAdapter): MutableList<String> {
        val result = mutableListOf<String>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeMoved(from: Int, to: Int, count: Int) {
                result += "move($from->$to)"
            }

            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
                result += "change($positionStart,$itemCount)"
            }

            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                result += "change($positionStart,$itemCount)"
            }

            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                result += "insert($positionStart,$itemCount)"
            }

            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                result += "remove($positionStart,$itemCount)"
            }

            override fun onChanged() {
                result += "changedAll"
            }
        })
        return result
    }

    @Test
    fun timestampOnlyRefreshDoesNotRebindOrChangeRows() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = Owner()
        try {
            val entries = listOf(
                entry(1, "one"),
                entry(2, "two\nsecond\nthird\nfourth"),
                entry(3, "three"),
                entry(4, "four\nsecond"),
                entry(5, "five"),
                entry(6, "six\nsecond\nthird"),
                entry(7, "seven"),
                entry(8, "eight\nsecond"),
            )
            val adapter = TestAdapter(ThemePreset.PixelLight)
            val recycler = RecyclerView(controller.get()).apply {
                layoutManager = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
                itemAnimator = null
                this.adapter = adapter
            }
            recycler.addItemDecoration(SpacesItemDecoration(8))
            controller.get().setContentView(recycler)
            owner.lifecycle.currentState = Lifecycle.State.RESUMED

            adapter.submitData(owner.lifecycle, PagingData.from(entries))
            awaitItems(adapter, entries)
            layout(recycler)

            val observed = events(adapter)
            val bindsBefore = adapter.binds

            // A tap on an already-visible row only bumps timestamp in the DB.
            val touched = entries.map { if (it.id == 1) it.copy(timestamp = 999) else it }
            adapter.submitData(owner.lifecycle, PagingData.from(touched))
            awaitItems(adapter, touched)
            layout(recycler)

            assertEquals(emptyList<String>(), observed)
            assertEquals(bindsBefore, adapter.binds)
        } finally {
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            shadowOf(Looper.getMainLooper()).idle()
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun moveToTopUsesMoveWithoutRebindingTheMovedCard() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val owner = Owner()
        try {
            val entries = listOf(
                entry(1, "one"),
                entry(2, "two\nsecond\nthird\nfourth"),
                entry(3, "three"),
                entry(4, "four\nsecond"),
                entry(5, "five"),
                entry(6, "six\nsecond\nthird"),
                entry(7, "seven"),
                entry(8, "eight\nsecond"),
            )
            val adapter = TestAdapter(ThemePreset.PixelLight)
            val recycler = RecyclerView(controller.get()).apply {
                layoutManager = StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL)
                itemAnimator = null
                this.adapter = adapter
            }
            recycler.addItemDecoration(SpacesItemDecoration(8))
            controller.get().setContentView(recycler)
            owner.lifecycle.currentState = Lifecycle.State.RESUMED

            adapter.submitData(owner.lifecycle, PagingData.from(entries))
            awaitItems(adapter, entries)
            layout(recycler)

            val observed = events(adapter)
            val bindsBefore = adapter.binds

            // Tapping entry 4 moves it to the top and bumps its timestamp.
            val moved = listOf(entries[3].copy(timestamp = 1000)) + entries.filterIndexed { i, _ -> i != 3 }
            adapter.submitData(owner.lifecycle, PagingData.from(moved))
            awaitItems(adapter, moved)
            layout(recycler)

            assertEquals(4, adapter.snapshot().items.first().id)
            assertTrue("expected only a row move, got $observed", observed.all { it.startsWith("move(") })
            assertEquals(1, observed.size)
            assertEquals(bindsBefore, adapter.binds)
        } finally {
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            shadowOf(Looper.getMainLooper()).idle()
            controller.pause().stop().destroy()
        }
    }
}
