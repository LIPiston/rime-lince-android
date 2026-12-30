/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main

import android.app.Activity
import android.animation.ValueAnimator
import android.view.View
import android.widget.FrameLayout
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class SettingsHomeHeaderTest {
    @Test
    fun clickRotatesCenteredContentAndDisablingAnimationStopsIt() {
        val preference = AppPrefs.getInstance().advanced.disableAnimation
        val originalDisabled = preference.getValue()
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        var updateChecks = 0

        try {
            preference.setValue(false)
            val activity = controller.get()
            activity.setTheme(R.style.Theme_FcitxSettings_System)
            controller.start().visible()
            val header = SettingsHomeHeader(activity, updateChecksEnabled = true) { updateChecks++ }
            activity.setContentView(header)
            val width = 400
            val height = header.expandedHeight
            header.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            header.layout(0, 0, width, height)

            val icon = header.findViewById<FrameLayout>(R.id.settings_home_icon)
            val iconContent = header.findViewById<FrameLayout>(R.id.settings_home_icon_content)
            assertEquals(iconContent.width / 2f, iconContent.pivotX, 0f)
            assertEquals(iconContent.height / 2f, iconContent.pivotY, 0f)
            assertEquals(0f, icon.pivotX, 0f)
            assertEquals(0f, icon.pivotY, 0f)

            assertTrue(icon.performClick())
            assertEquals(1, updateChecks)
            val running = ReflectionHelpers.getField<ValueAnimator>(header, "rotationAnimator")
            running.currentPlayTime = 360L
            assertTrue(iconContent.rotation > 0f && iconContent.rotation < 360f)
            assertEquals(0f, icon.rotation, 0f)
            assertEquals(0f, icon.pivotX, 0f)
            assertEquals(0f, icon.pivotY, 0f)
            assertEquals(iconContent.width / 2f, iconContent.pivotX, 0f)
            assertEquals(iconContent.height / 2f, iconContent.pivotY, 0f)

            running.end()
            assertEquals(0f, iconContent.rotation, 0f)
            assertEquals(0f, icon.rotation, 0f)

            assertTrue(icon.performClick())
            val interrupted = ReflectionHelpers.getField<ValueAnimator>(header, "rotationAnimator")
            interrupted.currentPlayTime = 360L
            assertTrue(iconContent.rotation > 0f)
            preference.setValue(true)
            assertEquals(0f, iconContent.rotation, 0f)
            assertEquals(0f, icon.rotation, 0f)
            assertNull(ReflectionHelpers.getField<ValueAnimator?>(header, "rotationAnimator"))

            assertTrue(icon.performClick())
            assertEquals(3, updateChecks)
            assertEquals(0f, iconContent.rotation, 0f)
            assertEquals(0f, icon.rotation, 0f)
            assertNull(ReflectionHelpers.getField<ValueAnimator?>(header, "rotationAnimator"))
        } finally {
            preference.setValue(originalDisabled)
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun disabledUpdateChecksLeaveTheHomeIconInertAndExplainWhy() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        try {
            val activity = controller.get()
            activity.setTheme(R.style.Theme_FcitxSettings_System)
            controller.start().visible()
            val header = SettingsHomeHeader(activity, updateChecksEnabled = false) { error("Update check should be disabled") }
            activity.setContentView(header)

            val icon = header.findViewById<FrameLayout>(R.id.settings_home_icon)
            val hint = header.findViewById<android.widget.TextView>(R.id.settings_home_update_hint)
            assertFalse(icon.isClickable)
            assertFalse(icon.isFocusable)
            icon.performClick()
            assertEquals(activity.getString(R.string.settings_home_update_hint_disabled), hint.text)
            header.setCheckingUpdates(true)
            assertEquals(activity.getString(R.string.settings_home_update_hint_disabled), hint.text)
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
