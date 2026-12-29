/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main

import android.content.Context
import android.widget.ImageView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference

/** M3 Expressive permission prompt placed directly below the settings search field. */
internal class NotificationPermissionCardPreference(context: Context) : Preference(context) {

    private val bellRipple = BellRippleDrawable(context)
    private val disableAnimation = AppPrefs.getInstance().advanced.disableAnimation
    private val animationPreferenceListener = ManagedPreference.OnChangeListener<Boolean> { _, disabled ->
        bellRipple.setAnimationEnabled(!disabled)
    }

    var onEnableNotifications: (() -> Unit)? = null
    var onDismiss: (() -> Unit)? = null

    init {
        key = KEY
        isPersistent = false
        isSelectable = false
        isIconSpaceReserved = false
        layoutResource = R.layout.preference_notification_permission_card
        bellRipple.setAnimationEnabled(!disableAnimation.getValue())
        disableAnimation.registerOnChangeListener(animationPreferenceListener)
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        holder.itemView.findViewById<ImageView>(R.id.notification_permission_bell)
            ?.setImageDrawable(bellRipple)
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
