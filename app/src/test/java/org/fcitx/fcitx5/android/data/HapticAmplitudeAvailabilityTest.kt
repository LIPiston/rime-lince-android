/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data

import org.fcitx.fcitx5.android.data.HapticAmplitudeAvailability.Blocker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HapticAmplitudeAvailabilityTest {

    private fun blocker(
        hapticEnabled: Boolean = true,
        pressDurationMs: Int = 20,
        longPressDurationMs: Int = 0,
        supportsAmplitudeControl: Boolean = true,
    ) = HapticAmplitudeAvailability.blocker(
        hapticEnabled = hapticEnabled,
        pressDurationMs = pressDurationMs,
        longPressDurationMs = longPressDurationMs,
        supportsAmplitudeControl = supportsAmplitudeControl,
    )

    @Test
    fun hardwareLimitationWinsOverSettings() {
        // Telling the user to enable haptics or change durations cannot help this device.
        assertEquals(
            Blocker.DeviceUnsupported,
            blocker(
                hapticEnabled = false,
                pressDurationMs = 0,
                longPressDurationMs = 0,
                supportsAmplitudeControl = false,
            )
        )
    }

    @Test
    fun disabledHapticIsReportedBeforeDefaultDuration() {
        assertEquals(
            Blocker.HapticDisabled,
            blocker(hapticEnabled = false, pressDurationMs = 0, longPressDurationMs = 0)
        )
    }

    @Test
    fun bothDefaultDurationsExplainWhyAmplitudeIsInactive() {
        assertEquals(
            Blocker.DurationDefault,
            blocker(pressDurationMs = 0, longPressDurationMs = 0)
        )
    }

    @Test
    fun customDurationOfEitherPressUnlocksAmplitude() {
        assertNull(blocker(pressDurationMs = 1, longPressDurationMs = 0))
        assertNull(blocker(pressDurationMs = 0, longPressDurationMs = 1))
        assertNull(blocker(pressDurationMs = 50, longPressDurationMs = 100))
    }
}
