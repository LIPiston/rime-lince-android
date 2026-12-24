/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.status

import android.annotation.SuppressLint
import android.view.View
import android.view.ViewGroup
import android.view.MotionEvent
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme

abstract class StatusAreaAdapter : RecyclerView.Adapter<StatusAreaAdapter.Holder>() {
    inner class Holder(val ui: StatusAreaEntryUi) : RecyclerView.ViewHolder(ui.root)

    var entries: Array<StatusAreaEntry> = arrayOf()
        @SuppressLint("NotifyDataSetChanged")
        set(value) {
            field = value
            notifyDataSetChanged()
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        return Holder(StatusAreaEntryUi(parent.context, theme))
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = entries[position]
        holder.ui.setEntry(entry)
        // A tile can have been a drag source in the editor. RecyclerView reuses holders,
        // so every bind must clear the preview transform before assigning the new entry.
        holder.ui.root.animate().cancel()
        holder.ui.root.translationX = 0f
        holder.ui.root.translationY = 0f
        holder.ui.root.alpha = 1f
        holder.ui.root.scaleX = 1f
        holder.ui.root.scaleY = 1f
        holder.ui.root.elevation = 0f
        holder.ui.root.contentDescription = if (entry is StatusAreaEntry.Folder) {
            holder.ui.root.context.getString(R.string.toolbar_folder_count, entry.label, entry.button.members.size)
        } else null
        holder.ui.root.setOnClickListener {
            onItemClick(it, entry)
        }
        holder.ui.root.setOnTouchListener { view, event ->
            onItemTouch(view, entry, event)
        }
        // Long press is offered for entries whose action defines one (ButtonAction.hasLongPress,
        // e.g. theme_toggle opening the theme settings page); the window dispatches it via
        // onItemLongClick.
        if (entry is StatusAreaEntry.Folder || entry is StatusAreaEntry.ActionEntry && entry.buttonAction.hasLongPress) {
            holder.ui.root.setOnLongClickListener {
                onItemLongClick(it, entry)
            }
        } else {
            holder.ui.root.setOnLongClickListener(null)
        }
    }

    abstract val theme: Theme

    override fun getItemCount() = entries.size

    abstract fun onItemClick(view: View, entry: StatusAreaEntry)

    open fun onItemTouch(view: View, entry: StatusAreaEntry, event: MotionEvent): Boolean {
        return false
    }

    open fun onItemLongClick(view: View, entry: StatusAreaEntry): Boolean {
        return false
    }
}
