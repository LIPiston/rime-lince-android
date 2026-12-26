/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.prefs

import android.content.Context
import android.os.Build
import androidx.core.content.edit
import androidx.preference.PreferenceManager

/** Motion belongs to the settings shell, independently of keyboard animation preferences. */
object SettingsUiMotionPreferences {
    const val KEY_ENTER = "settings_ui_motion_enter"
    const val KEY_RETURN = "settings_ui_motion_return"
    const val KEY_DURATION = "settings_ui_motion_duration"
    const val KEY_PREDICTIVE = "settings_ui_motion_predictive"
    const val DURATION_FAST = 200L
    const val DURATION_STANDARD = 300L
    const val DURATION_SLOW = 450L

    enum class Style(val value: String) {
        FOLLOW("follow"), MD3_HORIZONTAL("md3_horizontal"), HORIZONTAL("horizontal"),
        VERTICAL("vertical"), SCALE("scale"), FADE("fade"), NONE("none");

        companion object {
            fun fromValue(value: String?, fallback: Style): Style =
                entries.firstOrNull { it.value == value } ?: fallback
        }
    }

    data class Selection(
        val enter: Style = Style.MD3_HORIZONTAL,
        val returning: Style = Style.FOLLOW,
        val durationMillis: Long = DURATION_STANDARD,
        val predictiveBack: Boolean = Build.VERSION.SDK_INT >= 34
    ) {
        val returnStyle: Style get() = if (returning == Style.FOLLOW) enter else returning
        val hasAnimation: Boolean get() = enter != Style.NONE || returnStyle != Style.NONE
    }

    fun read(context: Context): Selection {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val enter = Style.fromValue(prefs.getString(KEY_ENTER, null), Style.MD3_HORIZONTAL)
            .takeUnless { it == Style.FOLLOW } ?: Style.MD3_HORIZONTAL
        return Selection(
            enter = enter,
            returning = Style.fromValue(prefs.getString(KEY_RETURN, null), Style.FOLLOW),
            // Preserve the selected speed tier across legacy 180/300/450 and 350/500/650 ms values.
            durationMillis = when (prefs.getString(KEY_DURATION, null)?.toLongOrNull()) {
                180L, 350L, DURATION_FAST -> DURATION_FAST
                650L, DURATION_SLOW -> DURATION_SLOW
                else -> DURATION_STANDARD
            },
            predictiveBack = Build.VERSION.SDK_INT >= 34
        )
    }

    fun save(context: Context, selection: Selection) {
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putString(KEY_ENTER, selection.enter.value)
            putString(KEY_RETURN, selection.returning.value)
            putString(KEY_DURATION, selection.durationMillis.toString())
            putBoolean(KEY_PREDICTIVE, selection.predictiveBack)
        }
    }
}
