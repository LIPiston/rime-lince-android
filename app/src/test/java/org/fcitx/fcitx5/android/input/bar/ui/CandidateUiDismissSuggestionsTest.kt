/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.bar.ui

import android.view.View
import androidx.constraintlayout.widget.ConstraintLayout
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class CandidateUiDismissSuggestionsTest {
    private class HostActivity : SettingsUiActivity()

    @Test fun dismissButtonSitsLeftOfAndBeneathExpandButtonAndSlidesOutFromIt() {
        val controller = Robolectric.buildActivity(HostActivity::class.java).setup()
        try {
            val activity = controller.get()
            val candidateView = View(activity)
            val ui = CandidateUi(activity, ThemePreset.PixelLight, candidateView)
            activity.setContentView(ui.root)

            val dismissParams = ui.dismissSuggestionsButton.layoutParams as ConstraintLayout.LayoutParams
            assertEquals(ui.expandButton.id, dismissParams.endToStart)
            assertTrue(
                "dismissSuggestionsButton must draw beneath expandButton so it emerges from behind it",
                ui.root.indexOfChild(ui.dismissSuggestionsButton) < ui.root.indexOfChild(ui.expandButton)
            )
            assertEquals(View.GONE, ui.expandButton.visibility)
            assertEquals(View.GONE, ui.dismissSuggestionsButton.visibility)

            ui.applyToolbarScale()
            assertEquals(ui.expandButton.layoutParams.width, ui.dismissSuggestionsButton.layoutParams.width)
            assertEquals(ui.expandButton.layoutParams.height, ui.dismissSuggestionsButton.layoutParams.height)

            ui.setDismissSuggestionsVisible(true, animate = true)
            assertEquals(View.VISIBLE, ui.dismissSuggestionsButton.visibility)
            assertEquals(0f, ui.dismissSuggestionsButton.alpha, 0.001f)
            assertTrue("LTR reveal should start shifted right toward expandButton", ui.dismissSuggestionsButton.translationX > 0f)

            ui.setDismissSuggestionsVisible(false, animate = false)
            assertEquals(View.GONE, ui.dismissSuggestionsButton.visibility)
            assertEquals(0f, ui.dismissSuggestionsButton.alpha, 0.001f)
            assertEquals(0f, ui.dismissSuggestionsButton.translationX, 0.001f)

            ui.root.layoutDirection = View.LAYOUT_DIRECTION_RTL
            ui.setDismissSuggestionsVisible(true, animate = true)
            assertTrue("RTL reveal should start shifted left toward expandButton", ui.dismissSuggestionsButton.translationX < 0f)

            ui.setDismissSuggestionsVisible(false, animate = false)
            ui.setDismissSuggestionsVisible(true, animate = false)
            assertEquals(View.VISIBLE, ui.dismissSuggestionsButton.visibility)
            assertEquals(1f, ui.dismissSuggestionsButton.alpha, 0.001f)
            assertEquals(0f, ui.dismissSuggestionsButton.translationX, 0.001f)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
