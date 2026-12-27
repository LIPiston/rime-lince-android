/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings

import androidx.preference.SwitchPreferenceCompat
import androidx.test.core.app.ApplicationProvider
import org.fcitx.fcitx5.android.data.LinceInputSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SwitchPreferenceDoubleToggleTest {
    private val source = """
        grammar:
          language: source-language
    """.trimIndent()
    private val custom = "patch: {}\n"

    @Test fun firstPreferenceClickCommitsTheAbsoluteModelTarget() {
        val original = LinceInputSettings.Document("lince", source, custom)
        val requested = mutableListOf<Boolean>()
        var saved: String? = null
        val preference = SwitchPreferenceCompat(ApplicationProvider.getApplicationContext()).apply {
            isPersistent = false
            isChecked = false
            setOnPreferenceChangeListener { _, value ->
                val enabled = value as Boolean
                requested += enabled
                saved = original.model(enabled)
                true
            }
        }

        assertTrue(preference.performClick())
        assertEquals(listOf(true), requested)
        assertTrue(preference.isChecked)
        assertTrue(LinceInputSettings.Document("lince", source, requireNotNull(saved)).modelEnabled())
    }

    @Test fun preferenceDoesNotPersistOrInvertItsValueBehindTheOwner() {
        val preference = SwitchPreferenceCompat(ApplicationProvider.getApplicationContext()).apply {
            isPersistent = false
            isChecked = true
            setOnPreferenceChangeListener { _, value -> value == false }
        }

        assertFalse(preference.performClick())
        assertTrue(preference.isChecked)
        assertFalse(preference.isPersistent)
    }
}
