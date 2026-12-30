/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.editing

import android.view.ContextThemeWrapper
import android.view.View
import androidx.core.view.allViews
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.wrapToUniqueComponent
import org.mechdancer.dependency.plusAssign
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class NativeTextEditingWindowTest {
    @Test fun savedEditorOverrideCannotReplaceTheNativeControlsOrTheirSelectionState() {
        val preference = AppPrefs.getInstance().textEditing.layoutOverride
        val saved = preference.getValue()
        preference.setValue("editor")
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), 0)
        val window = TextEditingWindow()
        val scope = DynamicScope().apply {
            this += context.wrapToUniqueComponent()
            this += (ThemePreset.PixelLight as Theme).wrapToUniqueComponent()
            this += window
        }
        try {
            val root = window.onCreateView()
            val views = root.allViews.toList()
            for (description in listOf(R.string.move_cursor_left, R.string.move_cursor_right,
                R.string.move_cursor_up, R.string.move_cursor_down, R.string.move_cursor_to_start,
                R.string.move_cursor_to_end, R.string.backspace)) {
                assertEquals(1, views.count { it.contentDescription == context.getString(description) })
            }
            val selectAll = views.filterIsInstance<android.widget.TextView>()
                .single { it.text == context.getString(android.R.string.selectAll) }
            val cut = views.filterIsInstance<android.widget.TextView>()
                .single { it.text == context.getString(android.R.string.cut) }
            window.onSelectionUpdate(1, 3)
            assertEquals(View.GONE, (selectAll.parent as View).visibility)
            assertEquals(View.VISIBLE, (cut.parent as View).visibility)
            window.onSelectionUpdate(3, 3)
            assertEquals(View.VISIBLE, (selectAll.parent as View).visibility)
            assertEquals(View.GONE, (cut.parent as View).visibility)
            assertEquals("editor", preference.getValue())
            val extension = window.onCreateBarExtension().allViews.toList()
            assertTrue(extension.any { it.contentDescription == context.getString(R.string.undo) })
            assertTrue(extension.any { it.contentDescription == context.getString(R.string.redo) })
            assertTrue(extension.any { it.contentDescription == context.getString(R.string.clipboard) })
        } finally { scope.clear(); preference.setValue(saved) }
    }
}
