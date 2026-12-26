/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.candidates.horizontal

import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.CandidateWord
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mechdancer.dependency.DynamicScope
import org.mechdancer.dependency.manager.wrapToUniqueComponent
import org.mechdancer.dependency.plusAssign
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class HorizontalCandidateScrollTest {
    private class HostActivity : SettingsUiActivity()

    @Test fun horizontalCandidateStripUsesLinearHorizontalScrollingAndFixedSpacing() {
        val controller = Robolectric.buildActivity(HostActivity::class.java).setup()
        try {
            val activity = controller.get()
            val component = HorizontalCandidateComponent()
            val scope = DynamicScope()
            scope += (activity as ContextThemeWrapper).wrapToUniqueComponent()
            scope += (ThemePreset.PixelLight as Theme).wrapToUniqueComponent()
            scope += KawaiiBarComponent()
            scope += component

            val lm = component.layoutManager
            assertEquals(RecyclerView.HORIZONTAL, lm.orientation)
            assertTrue(lm.canScrollHorizontally())
            assertFalse(lm.canScrollVertically())
            assertTrue(lm.isItemPrefetchEnabled)
            assertEquals(8, lm.initialPrefetchItemCount)

            val adapter = HorizontalCandidateViewAdapter(ThemePreset.PixelLight)
            ReflectionHelpers.setField(component, "adapter\$delegate", lazyOf(adapter))
            ReflectionHelpers.callInstanceMethod<Unit>(
                component,
                "updateCandidates",
                ReflectionHelpers.ClassParameter.from(Array<CandidateWord>::class.java, arrayOf(CandidateWord("1", "你", ""))),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, -1),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, -1),
                ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            )

            assertEquals(0, ReflectionHelpers.getField<Int>(component, "layoutMinWidth"))
            assertEquals(0f, ReflectionHelpers.getField<Float>(component, "layoutFlexGrow"), 0.0001f)
            assertFalse(ReflectionHelpers.getField<Boolean>(component, "secondLayoutPassNeeded"))

            val holder = adapter.onCreateViewHolder(FrameLayout(activity), 0)
            val lp = holder.itemView.layoutParams
            assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, lp.width)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, lp.height)

            assertEquals(1000, HorizontalCandidateComponent.clampFlingVelocity(5000, 1000))
            assertEquals(-1000, HorizontalCandidateComponent.clampFlingVelocity(-5000, 1000))
            assertEquals(420, HorizontalCandidateComponent.clampFlingVelocity(420, 1000))
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
