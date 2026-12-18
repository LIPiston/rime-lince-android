/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.picker

import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.keyboard.KeyActionListener
import org.fcitx.fcitx5.android.input.popup.PopupActionListener
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class PickerPagesTest {
    @Test fun emptyCategoriesDoNotCreateInvalidPagesAndCatalogChangesRebuildRanges() {
        val density = PickerPageUi.Density.High
        val adapter = PickerPagesAdapter(ThemePreset.PixelLight, KeyActionListener { _, _ -> },
            PopupActionListener { }, listOf(
                PickerData.Category(label = "empty") to emptyArray(),
                PickerData.Category(label = "symbols") to Array(density.pageSize + 1) { "$it" }),
            density, "picker-pages-test", false, DefaultPickerPolicy())
        assertEquals(3, adapter.itemCount)
        assertEquals(2, adapter.getCategoryList().size)
        assertEquals(1..2, adapter.getRangeOfCategoryIndex(1))
        assertTrue(adapter.refreshIfNeeded(listOf(PickerData.Category(label = "new") to arrayOf("；"))))
        assertEquals(2, adapter.itemCount)
        assertEquals("new", adapter.getCategoryList()[1].label)
        assertEquals(1..1, adapter.getRangeOfCategoryIndex(1))
        assertFalse(adapter.refreshIfNeeded(listOf(PickerData.Category(label = "new") to arrayOf("；"))))
        assertTrue(adapter.refreshIfNeeded(emptyList()))
        assertEquals(1, adapter.itemCount) // The recent page remains a valid target.
        assertEquals(0, adapter.getCategoryIndexOfPage(0))
    }
}
