/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.button.MaterialButton
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.WrappingActionRow

/** Presentation only; the fragment retains ownership of backup jobs and picker results. */
internal class BackupActionsPreference(
    context: Context,
    private val onExport: () -> Unit,
    private val onImport: () -> Unit
) : Preference(context) {
    private var details: String? = null
    private var busy = false
    private var actionsEnabled = true

    init {
        key = "backup_actions"
        layoutResource = R.layout.preference_backup_actions
        isSelectable = false
        isPersistent = false
        setTitle(R.string.backup_status_ready)
    }

    fun render(message: String, details: String?, busy: Boolean, actionsEnabled: Boolean) {
        title = message
        this.details = details
        this.busy = busy
        this.actionsEnabled = actionsEnabled
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        (holder.findViewById(R.id.backup_actions_row) as WrappingActionRow).gravity = Gravity.START
        (holder.findViewById(R.id.backup_operation_details) as TextView).apply {
            text = details
            visibility = if (details == null) View.GONE else View.VISIBLE
        }
        holder.findViewById(R.id.backup_operation_progress).visibility =
            if (busy) View.VISIBLE else View.GONE
        (holder.findViewById(R.id.backup_export) as MaterialButton).apply {
            isEnabled = actionsEnabled
            setOnClickListener { onExport() }
        }
        (holder.findViewById(R.id.backup_import) as MaterialButton).apply {
            isEnabled = actionsEnabled
            setOnClickListener { onImport() }
        }
    }
}
