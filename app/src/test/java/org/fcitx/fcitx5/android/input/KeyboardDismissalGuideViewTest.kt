/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import splitties.dimensions.dp
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 35], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class KeyboardDismissalGuideViewTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val host = FrameLayout(activity).also { activity.setContentView(it) }
    private val prefs = AppPrefs(activity.getSharedPreferences("dismissal-guide", Context.MODE_PRIVATE))

    private fun guide(animate: Boolean = true): KeyboardDismissalGuideView =
        KeyboardDismissalGuideView(activity, ThemePreset.PixelLight, animate) {
            prefs.internal.hideKeyboardGuideDismissed.setValue(true)
            prefs.internal.hideKeyboardGuideAcknowledgedVersion.setValue(242)
            host.removeAllViews()
        }.also {
            host.addView(it, FrameLayout.LayoutParams(activity.dp(320), FrameLayout.LayoutParams.WRAP_CONTENT))
            layout(it, 320, 240)
        }

    @Test fun onlyTheArrowRepeatsWhileTheTextStaysVisibleAndStill() {
        val guide = guide()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8))
        val movement = ReflectionHelpers.getField<android.animation.ObjectAnimator>(guide, "movement")
        assertEquals(1f, guide.message.alpha)
        assertEquals(0f, guide.message.translationY)
        // Robolectric bounds infinite animators internally; retain the requested repeat policy.
        assertEquals(android.animation.ValueAnimator.INFINITE, shadowOf(movement).actualRepeatCount)
        movement.currentPlayTime = 1_400L
        val firstPosition = guide.arrow.translationY
        assertTrue(firstPosition > 0f)
        movement.currentPlayTime = 4_200L
        assertEquals(firstPosition, guide.arrow.translationY, 0.1f)
        assertSame(host, guide.parent)
        assertEquals(0, prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue())
        host.removeAllViews()
    }

    @Test fun explicitCloseRecordsThisVersionAndStopsTheHint() {
        val guide = guide()
        guide.closeButton.performClick()
        assertEquals(242, prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue())
        assertFalse(FirstKeyboardGuide.shouldShow(
            prefs.internal.hideKeyboardGuideDismissed.getValue(),
            prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue(), 242, toolbarEnabled = true
        ))
        assertFalse(FirstKeyboardGuide.shouldShow(
            prefs.internal.hideKeyboardGuideDismissed.getValue(),
            prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue(), 243, toolbarEnabled = true
        ))
        assertNull(guide.parent)
    }

    @Test fun interruptionAndLateCloseCannotAcknowledgeAnUnseenHint() {
        val interrupted = guide()
        host.removeAllViews()
        interrupted.closeButton.performClick()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        assertEquals(0, prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue())
        assertEquals(0f, interrupted.arrow.translationY)
        assertTrue(FirstKeyboardGuide.shouldShow(
            prefs.internal.hideKeyboardGuideDismissed.getValue(),
            prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue(), 242, toolbarEnabled = true
        ))
        guide(animate = false).closeButton.performClick()
        assertEquals(242, prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue())
    }

    @Test fun disposingBeforeDetachAndHiddenCloseDoNotAcknowledge() {
        val guide = guide()
        host.visibility = View.GONE
        guide.closeButton.performClick()
        assertEquals(0, prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue())
        host.visibility = View.VISIBLE
        guide.dispose()
        guide.closeButton.performClick()
        assertEquals(0, prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue())
        host.removeAllViews()
    }

    @Test fun disabledAnimationsKeepTheHintStaticUntilExplicitClose() {
        val guide = guide(animate = false)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        assertEquals(1f, guide.message.alpha)
        assertEquals(0f, guide.message.translationY)
        assertEquals(0f, guide.arrow.translationY)
        assertSame(host, guide.parent)
        guide.closeButton.performClick()
        assertEquals(242, prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue())
    }

    @Test fun legacyAutomaticDisplayRecordDoesNotCountAsExplicitAcknowledgement() {
        activity.getSharedPreferences("dismissal-guide", Context.MODE_PRIVATE).edit()
            .putInt("hide_keyboard_guide_version", 242).commit()
        assertTrue(FirstKeyboardGuide.shouldShow(
            prefs.internal.hideKeyboardGuideDismissed.getValue(),
            prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue(), 242, toolbarEnabled = true
        ))
    }

    @Test fun narrowRtlAndLargeTextKeepCloseReachableWithoutEditorFocus() {
        val guide = guide(animate = false)
        guide.layoutDirection = View.LAYOUT_DIRECTION_RTL
        guide.message.textSize = 30f
        guide.maximumHeight = activity.dp(140)
        layout(guide, 180, 140)
        val button = guide.closeButton
        assertTrue(button.width >= activity.dp(48))
        assertTrue(button.height >= activity.dp(48))
        assertTrue(button.top >= 0 && button.bottom <= guide.height)
        assertTrue(button.left >= 0 && button.right <= guide.width)
        assertEquals(activity.getString(R.string.hide_keyboard_guide_close), button.contentDescription)
        assertFalse(button.isFocusable)
        assertFalse(guide.isFocusable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, guide.arrow.importantForAccessibility)
        button.performClick()
        assertEquals(242, prefs.internal.hideKeyboardGuideAcknowledgedVersion.getValue())
    }

    private fun layout(view: View, widthDp: Int, maximumHeightDp: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(activity.dp(widthDp), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(activity.dp(maximumHeightDp), View.MeasureSpec.AT_MOST)
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }
}
