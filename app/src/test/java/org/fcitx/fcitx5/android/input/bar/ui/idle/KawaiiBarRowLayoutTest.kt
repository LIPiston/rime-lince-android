/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.bar.ui.idle

import android.app.Activity
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = FcitxApplication::class)
class KawaiiBarRowLayoutTest {
    @Test fun repeatedMovesWithinOneGapLetNeighbourAnimationFinishAndRetargetOnGapChange() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val animationPreference = AppPrefs.getInstance().advanced.disableAnimation
            val previousDisableAnimation = animationPreference.getValue()
            animationPreference.setValue(false)
            try {
                val row = KawaiiBarRowLayout(activity)
                listOf("undo", "redo", "clipboard").forEach { id ->
                    row.addView(View(activity).apply { tag = id },
                        ViewGroup.MarginLayoutParams(100, 60))
                }
                row.measure(exactly(400), exactly(60))
                row.layout(0, 0, 400, 60)
                row.editing = true

                val downTime = SystemClock.uptimeMillis()
                fun touch(action: Int, x: Float) {
                    val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, 30f, 0)
                    try { assertTrue(row.dispatchTouchEvent(event)) } finally { event.recycle() }
                }

                touch(MotionEvent.ACTION_DOWN, 64f)
                touch(MotionEvent.ACTION_MOVE, 260f)
                repeat(10) {
                    shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    touch(MotionEvent.ACTION_MOVE, 260f)
                }
                assertEquals(
                    (row.getChildAt(0).left - row.getChildAt(1).left).toFloat(),
                    row.getChildAt(1).translationX,
                    1f
                )

                touch(MotionEvent.ACTION_MOVE, 360f)
                repeat(10) {
                    shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    touch(MotionEvent.ACTION_MOVE, 360f)
                }
                assertEquals(
                    (row.getChildAt(1).left - row.getChildAt(2).left).toFloat(),
                    row.getChildAt(2).translationX,
                    1f
                )
                touch(MotionEvent.ACTION_CANCEL, 360f)
            } finally {
                animationPreference.setValue(previousDisableAnimation)
                controller.pause().stop().destroy()
            }
        }
    }

    @Test fun toolbarDragReportsTheFinalInsertionGapAndAlwaysFinishesPreview() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val row = KawaiiBarRowLayout(activity)
            listOf("undo", "redo").forEach { id ->
                row.addView(View(activity).apply { tag = id },
                    ViewGroup.MarginLayoutParams(100, 60))
            }
            row.measure(exactly(400), exactly(60))
            row.layout(0, 0, 400, 60)
            row.editing = true

            val drops = mutableListOf<Pair<String, Int>>()
            var dragFinished = 0
            row.onButtonDrop = { id, gap, _, _ -> drops += id to gap }
            row.onButtonDragFinished = { dragFinished++ }
            val downTime = SystemClock.uptimeMillis()
            fun touch(action: Int, x: Float) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, 30f, 0)
                try { assertTrue(row.dispatchTouchEvent(event)) } finally { event.recycle() }
            }

            touch(MotionEvent.ACTION_DOWN, 50f)
            touch(MotionEvent.ACTION_MOVE, 390f)
            touch(MotionEvent.ACTION_UP, 390f)

            assertEquals(listOf("undo" to 2), drops)
            assertEquals(1, dragFinished)
            assertEquals(0f, row.getChildAt(0).translationX, 0f)
            assertEquals(0f, row.getChildAt(1).translationX, 0f)
            controller.pause().stop().destroy()
        }
    }

    @Test fun cancelledToolbarDragCleansPreviewWithoutSavingOrder() {
        Robolectric.buildActivity(Activity::class.java).setup().use { controller ->
            val activity = controller.get()
            val row = KawaiiBarRowLayout(activity)
            row.addView(View(activity).apply { tag = "undo" },
                ViewGroup.MarginLayoutParams(100, 60))
            row.measure(exactly(200), exactly(60))
            row.layout(0, 0, 200, 60)
            row.editing = true

            var drops = 0
            var dragFinished = 0
            row.onButtonDrop = { _, _, _, _ -> drops++ }
            row.onButtonDragFinished = { dragFinished++ }
            val downTime = SystemClock.uptimeMillis()
            for ((action, x) in listOf(MotionEvent.ACTION_DOWN to 30f, MotionEvent.ACTION_MOVE to 150f,
                MotionEvent.ACTION_CANCEL to 150f)) {
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, 30f, 0)
                try { assertTrue(row.dispatchTouchEvent(event)) } finally { event.recycle() }
            }

            assertEquals(0, drops)
            assertEquals(1, dragFinished)
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            assertEquals(0f, row.getChildAt(0).translationX, 0f)
            controller.pause().stop().destroy()
        }
    }

    private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
}
