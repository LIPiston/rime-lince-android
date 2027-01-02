/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.clipboard

import android.content.ClipDescription
import androidx.recyclerview.widget.DiffUtil
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardEntryDiffTest {

    private fun entry(
        id: Int,
        text: String = "text $id",
        pinned: Boolean = false,
        timestamp: Long = id.toLong(),
    ) = ClipboardEntry(
        id = id,
        text = text,
        pinned = pinned,
        timestamp = timestamp,
        type = ClipDescription.MIMETYPE_TEXT_PLAIN,
    )

    @Test
    fun timestampOnlyChangeKeepsRenderedContentEqual() {
        val old = entry(1, timestamp = 100)
        val new = old.copy(timestamp = 200)

        assertTrue(ClipboardAdapter.diffCallback.areItemsTheSame(old, new))
        assertTrue(ClipboardAdapter.diffCallback.areContentsTheSame(old, new))
    }

    @Test
    fun everyRenderedFieldParticipatesInContentEquality() {
        val old = entry(1)
        val changed = listOf(
            old.copy(text = "other"),
            old.copy(originalText = "original"),
            old.copy(originalRootUri = "content://root"),
            old.copy(pinned = true),
            old.copy(type = ClipDescription.MIMETYPE_TEXT_HTML),
            old.copy(source = ClipboardEntry.SOURCE_REMOTE),
            old.copy(deleted = true),
            old.copy(sensitive = true),
        )

        changed.forEach { new ->
            assertFalse(
                "content equality must include ${old.diffFields(new)}",
                ClipboardAdapter.diffCallback.areContentsTheSame(old, new)
            )
        }
    }

    @Test
    fun differentIdIsDifferentItemEvenWhenContentMatches() {
        val old = entry(1)
        val new = old.copy(id = 2, timestamp = 3)

        assertFalse(ClipboardAdapter.diffCallback.areItemsTheSame(old, new))
    }

    @Test
    fun timestampBumpOnMoveToTopEmitsOnlyMove() {
        val old = listOf(entry(1), entry(2), entry(3))
        val new = listOf(old[2].copy(timestamp = 99), old[0], old[1])
        val events = mutableListOf<String>()

        DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = new.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                ClipboardAdapter.diffCallback.areItemsTheSame(
                    old[oldItemPosition], new[newItemPosition]
                )

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                ClipboardAdapter.diffCallback.areContentsTheSame(
                    old[oldItemPosition], new[newItemPosition]
                )
        }).dispatchUpdatesTo(object : androidx.recyclerview.widget.ListUpdateCallback {
            override fun onInserted(position: Int, count: Int) {
                events += "insert($position,$count)"
            }

            override fun onRemoved(position: Int, count: Int) {
                events += "remove($position,$count)"
            }

            override fun onMoved(fromPosition: Int, toPosition: Int) {
                events += "move($fromPosition->$toPosition)"
            }

            override fun onChanged(position: Int, count: Int, payload: Any?) {
                events += "change($position,$count)"
            }
        })

        assertEquals(listOf("move(2->0)"), events)
    }

    private fun ClipboardEntry.diffFields(other: ClipboardEntry) = buildList {
        if (text != other.text) add("text")
        if (originalText != other.originalText) add("originalText")
        if (originalRootUri != other.originalRootUri) add("originalRootUri")
        if (pinned != other.pinned) add("pinned")
        if (type != other.type) add("type")
        if (source != other.source) add("source")
        if (deleted != other.deleted) add("deleted")
        if (sensitive != other.sensitive) add("sensitive")
    }.joinToString()
}
