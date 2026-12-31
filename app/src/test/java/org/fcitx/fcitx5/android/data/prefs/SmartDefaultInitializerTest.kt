/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.prefs

import org.fcitx.fcitx5.android.utils.DeviceType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartDefaultInitializerTest {
    @Test fun phonesDisableSplitByDefault() {
        for (type in listOf(DeviceType.SMALL_PHONE, DeviceType.PHONE, DeviceType.LARGE_PHONE)) {
            assertFalse("$type should default to landscape floating", SmartDefaultInitializer.getSmartDefaults(type).first)
        }
    }

    @Test fun tabletsAndFoldablesKeepAlwaysSplitDefault() {
        assertTrue(SmartDefaultInitializer.getSmartDefaults(DeviceType.TABLET).first)
        assertTrue(SmartDefaultInitializer.getSmartDefaults(DeviceType.FOLDABLE).first)
    }
}
