/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.clipboard

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.test.platform.app.InstrumentationRegistry
import org.fcitx.fcitx5.android.data.clipboard.ClipboardCategory
import org.fcitx.fcitx5.android.data.prefs.SettingsUiPreferences
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.ui.main.update.UpdateMirrorListActivity
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Isolated widget fixtures; never reads or changes the user's clipboard/history/account. */
class ClipboardPinDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun pinCanBeTouchedInEmptyListsWithNarrowRtlAndLargeFontLayouts() {
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, UpdateMirrorListActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
        instrumentation.waitForIdleSync()
        try {
            onMain {
                val host = FrameLayout(activity)
                activity.setContentView(host)
                for (dark in listOf(false, true)) for (search in listOf(false, true)) for (rtl in listOf(false, true)) {
                    val config = Configuration(activity.resources.configuration).apply { fontScale = 2f }
                    val context = SettingsUiPreferences.themedContext(activity.createConfigurationContext(config),
                        SettingsUiPreferences.read(activity).copy(mode = if (dark) SettingsUiPreferences.MODE_DARK else SettingsUiPreferences.MODE_LIGHT,
                            followKeyboardTheme = false))
                    val density = context.resources.displayMetrics.density
                    fun dp(value: Int) = (value * density).toInt()
                    val ui = ClipboardUi(context, if (dark) ThemePreset.PixelDark else ThemePreset.PixelLight, search)
                    val selections = mutableListOf<ClipboardCategory>()
                    ui.setOnCategorySelectedListener { selections += it }
                    val fixture = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                        addView(ui.extension, LinearLayout.LayoutParams(-1, dp(48)))
                        addView(ui.root, LinearLayout.LayoutParams(-1, dp(160)))
                    }
                    host.addView(fixture, FrameLayout.LayoutParams(dp(280), dp(208)))
                    fixture.measure(View.MeasureSpec.makeMeasureSpec(dp(280), View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(dp(208), View.MeasureSpec.EXACTLY))
                    fixture.layout(0, 0, fixture.measuredWidth, fixture.measuredHeight)
                    assertTrue(ui.pinButton.isAttachedToWindow)
                    assertTrue(ui.pinButton.width >= dp(48))
                    assertTrue(ui.pinButton.height >= dp(48))
                    assertEquals(3, ui.extension.childCount)
                    assertFalse(descendants(ui.root).any { it is com.google.android.material.chip.Chip })
                    ui.switchUiByState(ClipboardStateMachine.State.AddMore)
                    fun tap() {
                        val down = SystemClock.uptimeMillis()
                        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                                ui.pinButton.width / 2f, ui.pinButton.height / 2f, 0)
                            try { assertTrue(ui.pinButton.dispatchTouchEvent(event)) } finally { event.recycle() }
                        }
                    }
                    tap()
                    assertTrue(ui.pinButton.isSelected)
                    assertEquals(listOf(ClipboardCategory.Favorites), selections)
                    if (!rtl) {
                        val bitmap = Bitmap.createBitmap(fixture.width, fixture.height, Bitmap.Config.ARGB_8888)
                        fixture.draw(Canvas(bitmap))
                        File(instrumentation.targetContext.cacheDir, "clipboard-pin-${if (dark) "dark" else "light"}-$search.png")
                            .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        bitmap.recycle()
                    }
                    tap()
                    assertFalse(ui.pinButton.isSelected)
                    assertEquals(listOf(ClipboardCategory.Favorites, ClipboardCategory.All), selections)
                    host.removeView(fixture)
                }
            }
        } finally {
            onMain { activity.finish() }
            instrumentation.waitForIdleSync()
        }
    }

    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    private fun onMain(block: () -> Unit) {
        var failure: Throwable? = null
        instrumentation.runOnMainSync { try { block() } catch (error: Throwable) { failure = error } }
        failure?.let { throw it }
    }
}
