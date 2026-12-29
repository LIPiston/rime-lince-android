/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main

import android.content.Context
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import org.fcitx.fcitx5.android.R

/** M3 Expressive permission prompt placed directly below the settings search field. */
internal class NotificationPermissionCardPreference(context: Context) : Preference(context) {

    var onEnableNotifications: (() -> Unit)? = null
    var onDismiss: (() -> Unit)? = null

    init {
        key = KEY
        isPersistent = false
        isSelectable = false
        isIconSpaceReserved = false
        layoutResource = R.layout.preference_notification_permission_card
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.itemView.findViewById<android.view.View>(R.id.notification_permission_enable)
            ?.setOnClickListener { onEnableNotifications?.invoke() }
        holder.itemView.findViewById<android.view.View>(R.id.notification_permission_dismiss)
            ?.setOnClickListener { onDismiss?.invoke() }
    }

    companion object {
        const val KEY = "notification_permission_card"
    }
}

/** Visibility rules are kept independent of Android UI so all entry conditions are testable. */
internal object NotificationPermissionCardState {
    fun shouldShow(
        sdkInt: Int,
        granted: Boolean,
        userDismissed: Boolean,
        hasQuery: Boolean = false
    ): Boolean = sdkInt >= 33 && !granted && !userDismissed && !hasQuery
}
