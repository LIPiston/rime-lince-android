/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.bar.ui

import android.view.View
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class EditHintRippleTest {

    @Test fun repeatsSlowlyWithLongPauseBetweenCycles() {
        assertTrue(EditHintRipple.ACTIVE_DURATION_MS >= 1200L)
        assertTrue(EditHintRipple.PAUSE_DURATION_MS >= 1000L)
        assertTrue(EditHintRipple.isInActiveWindow(0L))
        assertTrue(EditHintRipple.isInActiveWindow(EditHintRipple.ACTIVE_DURATION_MS - 1L))
        assertFalse(EditHintRipple.isInActiveWindow(EditHintRipple.ACTIVE_DURATION_MS))
        assertFalse(EditHintRipple.isInActiveWindow(EditHintRipple.CYCLE_DURATION_MS - 1L))
        assertTrue(EditHintRipple.isInActiveWindow(EditHintRipple.CYCLE_DURATION_MS))

        assertEquals(0L, EditHintRipple.nextDelayMs(100L))
        assertEquals(
            EditHintRipple.PAUSE_DURATION_MS,
            EditHintRipple.nextDelayMs(EditHintRipple.ACTIVE_DURATION_MS)
        )
        assertEquals(
            1L,
            EditHintRipple.nextDelayMs(EditHintRipple.CYCLE_DURATION_MS - 1L)
        )
    }

    @Test fun emitsTwoStaggeredExpandingAndFadingWaterDropRings() {
        val start = EditHintRipple.sampleRings(0L)
        assertEquals(1, start.size)
        assertTrue(start[0].fillAlpha > 0f)
        assertTrue(start[0].strokeAlpha > 0f)

        val mid = EditHintRipple.sampleRings(EditHintRipple.ACTIVE_DURATION_MS / 2L)
        assertEquals(2, mid.size)
        assertTrue("Outer ring should have expanded past start radius", mid[0].radiusScale > start[0].radiusScale)
        assertTrue("Outer ring should fade out as it expands", mid[0].strokeAlpha < start[0].strokeAlpha)
        assertTrue("Second inner ring should trail behind the first", mid[1].radiusScale < mid[0].radiusScale)

        assertTrue(EditHintRipple.sampleRings(EditHintRipple.ACTIVE_DURATION_MS).isEmpty())
        assertTrue(EditHintRipple.sampleRings(EditHintRipple.CYCLE_DURATION_MS - 10L).isEmpty())
        assertEquals(1, EditHintRipple.sampleRings(EditHintRipple.CYCLE_DURATION_MS).size)
    }

    @Test fun staticFallbackIsVisibleWithoutFill() {
        val ring = EditHintRipple.staticRing()
        assertEquals(0f, ring.fillAlpha, 0.0001f)
        assertTrue(ring.strokeAlpha > 0f)
        assertTrue(ring.radiusScale > 0f)

        val activeRing = EditHintRipple.staticRing(isActive = true)
        assertTrue(activeRing.radiusScale > ring.radiusScale)
        assertTrue(activeRing.strokeAlpha > ring.strokeAlpha)
    }

    @Test fun activeItemsExpandBeyondCircleEdgeWithBolderCue() {
        val inactiveStart = EditHintRipple.sampleRings(0L, isActive = false).first()
        val activeStart = EditHintRipple.sampleRings(0L, isActive = true).first()
        assertTrue(activeStart.radiusScale > inactiveStart.radiusScale)
        assertTrue(activeStart.strokeAlpha > inactiveStart.strokeAlpha)
        assertTrue(EditHintRipple.strokeWidthDp(isActive = true) > EditHintRipple.strokeWidthDp(isActive = false))
    }

    @Test fun pauseFinishesCurrentCycleThenWaitsUntilResume() {
        var now = 1000L
        var nextFrame: Runnable? = null
        val host = View(RuntimeEnvironment.getApplication())
        val controller = EditHintRipple.Controller(
            host,
            animateEnabled = { true },
            nowMs = { now },
            postFrame = { nextFrame = it },
        )

        controller.start(now)
        assertFalse(controller.isWaitingForResume())
        assertTrue(controller.currentRings().isNotEmpty())

        // Pause mid-wave: current wave must finish playing.
        now = 1400L
        controller.setPaused(true)
        assertFalse(controller.isWaitingForResume())
        assertTrue(controller.currentRings().isNotEmpty())
        nextFrame?.run()
        assertFalse(controller.isWaitingForResume())

        // Once the active window ends, controller pauses instead of scheduling the next cycle.
        now = 1000L + EditHintRipple.ACTIVE_DURATION_MS
        nextFrame?.run()
        assertTrue(controller.isWaitingForResume())
        assertTrue(controller.currentRings().isEmpty())

        // Resume restarts a fresh cycle immediately.
        now = 5000L
        controller.setPaused(false)
        assertFalse(controller.isWaitingForResume())
        assertTrue(controller.currentRings().isNotEmpty())

        // Pausing while already in the quiet interval cancels the next cycle immediately.
        now = 5000L + EditHintRipple.ACTIVE_DURATION_MS + 100L
        controller.setPaused(true)
        assertTrue(controller.isWaitingForResume())
        assertTrue(controller.currentRings().isEmpty())

        controller.stop()
        assertFalse(controller.isWaitingForResume())
        assertTrue(controller.currentRings().isEmpty())
    }
}
