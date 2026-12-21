/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import org.fcitx.fcitx5.android.data.theme.ThemeFamily
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.junit.Assert.*
import org.junit.Test

class ThemeLibrarySectionsTest {
    @Test fun editedAndSameNameImportedPresetsStayInMyThemes() {
        val shipped = ThemePreset.PixelDark.deriveCustomNoBackground("LIPiston")
        val unchanged = ThemeFamily.group(listOf(shipped)).single()
        val edited = ThemeFamily.group(listOf(shipped.copy(keyBackgroundColor = shipped.keyBackgroundColor xor 0xff))).single()
        val unknown = ThemeFamily.group(listOf(shipped.copy(name = "Imported"))).single()
        val builtin = ThemeFamily.group(listOf(ThemePreset.PixelLight)).single()
        val sections = ThemeLibrarySections.classify(listOf(builtin, unchanged, edited, unknown), listOf(shipped))
        assertEquals(listOf(unchanged, builtin), sections.presets)
        assertEquals(listOf(edited, unknown), sections.mine)
    }

    @Test fun editingEitherVariantMakesTheWholeFamilyAUserTheme() {
        val light = ThemePreset.PixelLight.deriveCustomNoBackground("Pair·浅色")
        val dark = ThemePreset.PixelDark.deriveCustomNoBackground("Pair·深色")
        val family = ThemeFamily.group(listOf(light, dark.copy(barColor = 123))).single()
        val sections = ThemeLibrarySections.classify(listOf(family), listOf(light, dark))
        assertEquals(listOf(family), sections.mine)
        assertTrue(sections.presets.isEmpty())
    }
}
