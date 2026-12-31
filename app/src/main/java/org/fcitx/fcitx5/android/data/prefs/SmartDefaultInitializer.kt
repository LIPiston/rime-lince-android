/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.prefs

import android.content.Context
import android.util.Log
import org.fcitx.fcitx5.android.utils.DeviceInfoCollector
import org.fcitx.fcitx5.android.utils.DeviceType

/**
 * Smart default value initializer.
 *
 * Automatically sets split keyboard defaults based on device type during first installation.
 */
object SmartDefaultInitializer {

    private const val TAG = "SmartDefaultInitializer"

    /**
     * Initialize settings (only executed on first installation).
     */
    fun initialize(context: Context, prefs: AppPrefs) {
        if (prefs.internal.settingsInitialized.getValue()) {
            return
        }

        val deviceInfo = DeviceInfoCollector.collect(context)
        val (enableSplit, threshold) = getSmartDefaults(deviceInfo.deviceType)

        prefs.keyboard.splitKeyboardEnabled.setValue(enableSplit)
        prefs.keyboard.splitKeyboardThreshold.setValue(threshold)
        prefs.keyboard.splitKeyboardGapPercent.setValue(20)
        prefs.internal.settingsInitialized.setValue(true)

        Log.i(
            TAG,
            "Smart init: device=${deviceInfo.deviceType}, " +
                "model=${deviceInfo.modelName}, " +
                "smallestWidth=${deviceInfo.smallestWidthDp}dp, " +
                "enable=$enableSplit, threshold=$threshold"
        )
    }

    /**
     * Get smart defaults based on device type.
     *
     * Phones keep split off so landscape uses the default automatic floating keyboard;
     * tablets and foldables keep always-split as their device default.
     *
     * @return Pair<enable split, threshold dp>
     */
    fun getSmartDefaults(deviceType: DeviceType): Pair<Boolean, Int> {
        return when (deviceType) {
            // Tablet: enabled + low threshold for always split
            DeviceType.TABLET -> true to 420

            // Foldable: enabled + balanced threshold for inner/outer screens
            DeviceType.FOLDABLE -> true to 440

            // Large phone: disabled by default; threshold kept for manual split
            DeviceType.LARGE_PHONE -> false to 520

            // Small phone: disabled by default; threshold kept for manual split
            DeviceType.SMALL_PHONE -> false to 500

            // Standard phone: disabled by default; threshold kept for manual split
            DeviceType.PHONE -> false to 470
        }
    }
}
