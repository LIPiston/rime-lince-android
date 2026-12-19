/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 28], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class InputViewPreloaderTest {
    private class FrameView : View(RuntimeEnvironment.getApplication()) {
        val frames = mutableListOf<Runnable>()

        override fun postOnAnimation(action: Runnable) { frames += action }
        override fun removeCallbacks(action: Runnable): Boolean = frames.remove(action)

        fun drawFrame() {
            val pending = frames.toList()
            frames.clear()
            pending.forEach { it.run() }
        }
    }

    private fun idle() {
        // The frame callback is driven manually here; give the real queue a message
        // to finish so Robolectric also performs the transition to queue-idle.
        Handler(Looper.getMainLooper()).post { }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun preparesOneStepPerFrameAndIdleWithoutBlockingTheCaller() {
        val view = FrameView()
        val completed = mutableListOf<Int>()
        val preloader = InputViewPreloader(view, List(3) { step -> { completed += step } }) { true }
        preloader.start()
        preloader.start()
        assertTrue(completed.isEmpty())
        assertEquals(1, view.frames.size)

        repeat(3) { step ->
            view.drawFrame()
            assertEquals(step, completed.size)
            idle()
            assertEquals((0..step).toList(), completed)
        }
        preloader.start()
        assertTrue(view.frames.isEmpty())
    }

    @Test fun pausingBeforeTheFrameOrIdlePreservesProgressUntilResumed() {
        val view = FrameView()
        val completed = mutableListOf<Int>()
        val preloader = InputViewPreloader(view, List(2) { step -> { completed += step } }) { true }
        preloader.start()
        preloader.pause()
        view.drawFrame()
        idle()
        assertTrue(completed.isEmpty())

        preloader.start()
        view.drawFrame()
        idle()
        assertEquals(listOf(0), completed)
        view.drawFrame()
        preloader.pause()
        idle()
        assertEquals(listOf(0), completed)

        preloader.start()
        view.drawFrame()
        idle()
        assertEquals(listOf(0, 1), completed)
    }

    @Test fun staleOrHiddenViewCannotRunQueuedWorkAndCanResumeWhenVisible() {
        val view = FrameView()
        var visible = true
        var completed = 0
        val preloader = InputViewPreloader(view, listOf({ completed++ })) { visible }
        preloader.start()
        view.drawFrame()
        visible = false
        idle()
        assertEquals(0, completed)
        assertTrue(view.frames.isEmpty())

        visible = true
        preloader.start()
        view.drawFrame()
        idle()
        assertEquals(1, completed)
    }

    @Test fun cancellationRemovesIdleWorkAndPermanentlyRejectsRestart() {
        val view = FrameView()
        var completed = 0
        val preloader = InputViewPreloader(view, listOf({ completed++ })) { true }
        preloader.start()
        view.drawFrame()
        preloader.cancel()
        preloader.start()
        idle()
        view.drawFrame()
        idle()
        assertEquals(0, completed)
        assertTrue(view.frames.isEmpty())
    }
}
