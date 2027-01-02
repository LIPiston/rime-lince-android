/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data

import android.os.Build
import androidx.annotation.StringRes
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.InputFeedbacks.InputFeedbackMode
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.utils.appContext
import org.fcitx.fcitx5.android.utils.vibrator

/**
 * Why the vibration-amplitude preference cannot be edited.
 *
 * Keep this in sync with [InputFeedbacks.hapticFeedback]: amplitude is only used when a custom
 * duration is set and the vibrator advertises amplitude control. A disabled row must say which
 * of these conditions is missing instead of silently grey-ing out.
 */
object HapticAmplitudeAvailability {

    enum class Blocker(@StringRes val messageRes: Int) {
        DeviceUnsupported(R.string.button_vibration_amplitude_unavailable_device),
        HapticDisabled(R.string.button_vibration_amplitude_unavailable_haptic_disabled),
        DurationDefault(R.string.button_vibration_amplitude_unavailable_duration_default),
    }

    fun deviceSupportsAmplitudeControl(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && appContext.vibrator.hasAmplitudeControl()

    /**
     * Returns the first condition that makes amplitude unusable, or null when it is editable.
     * A permanent hardware limitation takes precedence over settings the user can change.
     */
    fun blocker(
        hapticEnabled: Boolean,
        pressDurationMs: Int,
        longPressDurationMs: Int,
        supportsAmplitudeControl: Boolean,
    ): Blocker? = when {
        !supportsAmplitudeControl -> Blocker.DeviceUnsupported
        !hapticEnabled -> Blocker.HapticDisabled
        pressDurationMs == 0 && longPressDurationMs == 0 -> Blocker.DurationDefault
        else -> null
    }

    fun currentBlocker(): Blocker? {
        val keyboard = AppPrefs.getInstance().keyboard
        return blocker(
            hapticEnabled = keyboard.hapticOnKeyPress.getValue() != InputFeedbackMode.Disabled,
            pressDurationMs = keyboard.buttonPressVibrationMilliseconds.getValue(),
            longPressDurationMs = keyboard.buttonLongPressVibrationMilliseconds.getValue(),
            supportsAmplitudeControl = deviceSupportsAmplitudeControl(),
        )
    }
}
