/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.floating

import android.os.Looper
import android.app.Activity
import android.app.Dialog
import android.inputmethodservice.InputMethodService
import android.graphics.Rect
import android.graphics.Region
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import java.lang.reflect.Array
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.Action
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.FcitxImmediateState
import org.fcitx.fcitx5.android.core.FormattedText
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.InputView
import org.fcitx.fcitx5.android.input.KeyboardDismissalGuideView
import org.fcitx.fcitx5.android.input.OneHandGeometry
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.keyboard.LayoutVariant
import org.fcitx.fcitx5.android.input.preedit.PreeditComponent
import org.fcitx.fcitx5.android.input.bar.KawaiiBarComponent
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.input.keyboard.KeyboardHeightPercentBase
import org.fcitx.fcitx5.android.input.popup.PopupAction
import org.fcitx.fcitx5.android.input.popup.PopupComponent
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.GraphicsMode
import org.robolectric.android.controller.ActivityController
import org.robolectric.util.ReflectionHelpers
import splitties.dimensions.dp

/** Real InputView, with an Activity window where attachment or dispatch is relevant. */
@Implements(InputMethodService::class)
class FloatingServiceShadow {
    @Implementation fun updateFullscreenMode() = Unit
    private val dialog by lazy { Dialog(RuntimeEnvironment.getApplication()) }
    @Implementation fun getWindow(): Dialog = dialog
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], qualifiers = "w393dp-h851dp-xhdpi", application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class, FloatingServiceShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InputViewFloatingTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val entry = InputMethodEntry("rime")
    private val panel = FcitxEvent.InputPanelEvent.Data()
    private val flow = MutableSharedFlow<FcitxEvent<*>>()
    private val api = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader,
        arrayOf(FcitxAPI::class.java)) { _, method, args ->
        when (method.name) {
            "getEventFlow" -> flow
            "getInputMethodEntryCached" -> entry
            "getStatusAreaActionsCached" -> emptyArray<Action>()
            "getClientPreeditCached" -> FormattedText.Empty
            "getInputPanelCached" -> panel
            "isReady", "getAcceptsInput" -> true
            "getInputSession" -> 1L
            "translate" -> args?.firstOrNull() as? String ?: ""
            else -> defaultValue(method.returnType)
        }
    } as FcitxAPI
    private val connection = object : FcitxConnection {
        override val interactiveDispatcher = Dispatchers.Unconfined
        override val lifecycleScope = scope
        override fun <T> runImmediately(block: FcitxImmediateState.() -> T): T = block(api)
        override suspend fun <T> runOnReady(block: suspend FcitxAPI.() -> T): T = block(api)
        override fun runIfReady(block: suspend FcitxAPI.() -> Unit) = Unit
    }
    private lateinit var input: InputView
    private var host: ActivityController<Activity>? = null
    private val chrome get() = ReflectionHelpers.getField<FloatingKeyboardChrome>(input, "floatingChrome")
    private val wm get() = ReflectionHelpers.getField<InputWindowManager>(input, "windowManager")
    private val prefs get() = AppPrefs.getInstance().internal

    @After fun tearDown() {
        if (host != null) host!!.pause().stop().destroy()
        else if (::input.isInitialized) ReflectionHelpers.callInstanceMethod<Unit>(input, "onDetachedFromWindow")
        scope.cancel()
    }

    @Test fun dockedStartupCreatesNoChromeAndFloatingFooterPreservesStoredContentHeight() {
        create(floating = false)
        assertNull(ReflectionHelpers.getField<Any?>(input, "floatingChrome"))
        input.toggleFloatingMode()
        layout()
        assertEquals((input.resources.displayMetrics.heightPixels * .22f).toInt(), wm.view.height)
        assertEquals(input.context.dp(48), chrome.footer.height)
        assertTrue(chrome.footer.top >= wm.view.bottom)
        assertEquals(input.keyboardView.height, chrome.footer.bottom)
        assertTrue(chrome.dragHandle.width >= input.context.dp(48))
    }

    @Test fun resizeMovesCoalesceAndCommitBothAxesWithoutRefreshingTheToolbar() {
        create()
        val bar = ReflectionHelpers.getField<KawaiiBarComponent>(input, "kawaiiBar")
        val oldWidth = input.keyboardView.width
        val oldHeight = wm.view.height
        val x = input.keyboardView.translationX
        val y = input.keyboardView.translationY
        val bottom = y + input.keyboardView.height
        val right = x + oldWidth
        down(x + 2, y + 2)
        move(x + 22, y + 32)
        move(x + 42, y + 52)
        assertEquals(oldWidth, input.keyboardView.layoutParams.width)
        assertEquals(oldHeight, wm.view.layoutParams.height)
        assertTrue(ReflectionHelpers.getField(input, "sizeCommitScheduled"))
        flush()
        assertEquals(oldWidth - 40, input.keyboardView.layoutParams.width)
        assertEquals(oldHeight - 50, wm.view.layoutParams.height)
        assertEquals(x + 40, input.keyboardView.translationX)
        assertEquals(y + 50, input.keyboardView.translationY)
        assertFalse(bar.view.isLayoutRequested)
        layout()
        assertEquals(right, input.keyboardView.translationX + input.keyboardView.width)
        assertEquals(bottom, input.keyboardView.translationY + input.keyboardView.height)
        up(x + 42, y + 52)
        assertFalse(ReflectionHelpers.getField(input, "sizeCommitScheduled"))
        assertEquals((oldHeight - 50).toFloat() / input.resources.displayMetrics.heightPixels,
            prefs.floatingKeyboardHeightPortraitRatio.getValue())
    }

    @Test fun gripMovementOnlyChangesTranslationsAndUpFlushesFinalPosition() {
        create()
        val oldX = input.keyboardView.translationX
        val oldY = input.keyboardView.translationY
        val width = input.keyboardView.width
        val height = input.keyboardView.height
        val grip = chrome.dragHandle
        touch(grip, MotionEvent.ACTION_DOWN, 10f, 10f)
        touch(grip, MotionEvent.ACTION_MOVE, 60f, 70f)
        touch(grip, MotionEvent.ACTION_UP, 80f, 90f)
        assertEquals(oldX + 70, input.keyboardView.translationX)
        assertEquals(oldY + 80, input.keyboardView.translationY)
        assertEquals(width, input.keyboardView.width)
        assertEquals(height, input.keyboardView.height)
        assertFalse(input.isLayoutRequested)
        assertFalse(input.keyboardView.isLayoutRequested)
        assertFalse(wm.view.isLayoutRequested)
        assertFalse(ReflectionHelpers.getField(input, "floatingGestureActive"))
    }

    @Test fun delayedWindowFitDoesNotEndAnActiveGripDrag() {
        create()
        attachToWindow()
        val oldX = input.keyboardView.translationX
        val oldY = input.keyboardView.translationY
        val (x, y) = gripScreenPosition()
        // Schedule the same callback as window show / insets, then begin before it runs.
        input.onFloatingWindowShown()
        touchInput(MotionEvent.ACTION_DOWN, x, y)
        touchInput(MotionEvent.ACTION_MOVE, x + 40, y - 60)
        flush()
        assertEquals(oldX + 40, input.keyboardView.translationX)
        assertEquals(oldY - 60, input.keyboardView.translationY)
        assertTrue(ReflectionHelpers.getField(input, "floatingGestureActive"))

        runWindowFit()

        assertTrue("A queued window fit must not terminate the active drag",
            ReflectionHelpers.getField(input, "floatingGestureActive"))
        touchInput(MotionEvent.ACTION_MOVE, x + 80, y - 120)
        flush()
        assertEquals(oldX + 80, input.keyboardView.translationX)
        assertEquals(oldY - 120, input.keyboardView.translationY)
        touchInput(MotionEvent.ACTION_UP, x + 80, y - 120)
        assertFalse(ReflectionHelpers.getField(input, "floatingGestureActive"))
        assertTrue(ReflectionHelpers.getField(input, "floatingWindowFitScheduled"))
        runWindowFit()
        assertFalse(ReflectionHelpers.getField(input, "floatingWindowFitDeferred"))
        assertEquals(oldX + 80, input.keyboardView.translationX)
        assertEquals(oldY - 120, input.keyboardView.translationY)
    }

    @Test fun gripKeepsFollowingAcrossFramesAndCanReverseDirectionWithoutLifting() {
        create()
        attachToWindow()
        val oldX = input.keyboardView.translationX
        val oldY = input.keyboardView.translationY
        val width = input.keyboardView.width
        val height = input.keyboardView.height
        val (x, y) = gripScreenPosition()
        touchInput(MotionEvent.ACTION_DOWN, x, y)
        for ((dx, dy) in listOf(40 to -60, 80 to -120, 20 to -160, 0 to -80)) {
            touchInput(MotionEvent.ACTION_MOVE, x + dx, y + dy)
            flush()
            layout()
            assertEquals(oldX + dx, input.keyboardView.translationX)
            assertEquals(oldY + dy, input.keyboardView.translationY)
            assertEquals(width, input.keyboardView.width)
            assertEquals(height, input.keyboardView.height)
            assertTrue(ReflectionHelpers.getField(input, "floatingGestureActive"))
        }
        touchInput(MotionEvent.ACTION_UP, x, y - 80)
        assertFalse(ReflectionHelpers.getField(input, "floatingGestureActive"))
        assertEquals(oldX / input.resources.displayMetrics.widthPixels,
            prefs.floatingKeyboardXPortraitRatio.getValue(), .002f)
        assertEquals((oldY - 80) / input.resources.displayMetrics.heightPixels,
            prefs.floatingKeyboardYPortraitRatio.getValue(), .002f)
    }

    @Test fun delayedWindowFitWaitsForResizeCancelBeforeUsingTheFinalSize() {
        create()
        attachToWindow()
        val x = input.keyboardView.translationX
        val y = input.keyboardView.translationY
        val width = input.keyboardView.width
        val height = wm.view.height
        down(x + 2, y + 2)
        move(x + 32, y + 42)
        flush()
        runWindowFit()
        assertTrue(ReflectionHelpers.getField(input, "floatingGestureActive"))
        move(x + 52, y + 62)
        touch(chrome.frame, MotionEvent.ACTION_CANCEL, x + 52, y + 62)
        layout()
        assertFalse(ReflectionHelpers.getField(input, "floatingGestureActive"))
        assertTrue(ReflectionHelpers.getField(input, "floatingWindowFitScheduled"))
        runWindowFit()
        assertEquals(width - 50, input.keyboardView.layoutParams.width)
        assertEquals(height - 60, wm.view.layoutParams.height)
        assertEquals(x + 50, input.keyboardView.translationX)
        assertEquals(y + 60, input.keyboardView.translationY)
    }

    @Test fun hidingTheWindowDiscardsAFitDeferredDuringDragging() {
        create()
        attachToWindow()
        val (x, y) = gripScreenPosition()
        touchInput(MotionEvent.ACTION_DOWN, x, y)
        touchInput(MotionEvent.ACTION_MOVE, x + 40, y - 60)
        runWindowFit()
        assertTrue(ReflectionHelpers.getField(input, "floatingWindowFitDeferred"))
        input.onFloatingWindowHidden()
        assertFalse(ReflectionHelpers.getField(input, "floatingWindowFitDeferred"))
        assertFalse(ReflectionHelpers.getField(input, "floatingWindowFitScheduled"))
        assertFalse(ReflectionHelpers.getField(input, "floatingGestureActive"))
        assertFalse(ReflectionHelpers.getField(input, "sizeCommitScheduled"))
    }

    @Test fun resetKeepsTopLeftAndOnlyChangesCurrentOrientation() {
        create()
        val x = input.keyboardView.translationX
        val y = input.keyboardView.translationY
        prefs.floatingKeyboardWidthLandscapeRatio.setValue(.65f)
        prefs.floatingKeyboardHeightLandscapeRatio.setValue(.35f)
        chrome.resetButton.performClick()
        layout()
        assertEquals(x, input.keyboardView.translationX)
        assertEquals(y, input.keyboardView.translationY)
        assertEquals(.8f, prefs.floatingKeyboardWidthPortraitRatio.getValue(), .002f)
        assertEquals(.65f, prefs.floatingKeyboardWidthLandscapeRatio.getValue())
        assertEquals(.35f, prefs.floatingKeyboardHeightLandscapeRatio.getValue())
    }

    @Test fun resetAfterResizeAlignsAllCornersWithoutAnotherTouch() {
        create()
        val x = input.keyboardView.translationX
        val y = input.keyboardView.translationY
        down(x + 2, y + 2)
        move(x + 42, y + 52)
        up(x + 42, y + 52)
        layout()
        chrome.resetButton.performClick()
        layout()
        assertEquals(Rect(input.keyboardView.translationX.toInt(), input.keyboardView.translationY.toInt(),
            input.keyboardView.translationX.toInt() + input.keyboardView.width,
            input.keyboardView.translationY.toInt() + input.keyboardView.height),
            ReflectionHelpers.getField<Rect>(chrome.frame, "target"))
    }

    @Test @Config(qualifiers = "w851dp-h393dp-land-xhdpi")
    fun landscapeAutoFloatingDoesNotPersistManualFloatingPreference() {
        create(floating = false, autoFloating = true)
        assertTrue(input.isFloating)
        assertFalse(prefs.floatingModeEnabled.getValue())
    }

    @Test @Config(qualifiers = "w851dp-h393dp-land-xhdpi")
    fun disablingAutoFloatingInLandscapeExitsAutomaticFloating() {
        create(floating = false, autoFloating = true)
        attachToWindow()
        assertTrue(input.isFloating)
        prefs.autoFloatingLandscape.setValue(false)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(input.isFloating)
        assertFalse(prefs.floatingModeEnabled.getValue())
    }

    @Test @Config(qualifiers = "w851dp-h393dp-land-xhdpi")
    fun landscapeAutoFloatingYieldsToEnabledSplitKeyboard() {
        create(floating = false, autoFloating = true, split = true)
        assertFalse(input.isFloating)
        assertFalse(prefs.floatingModeEnabled.getValue())
        attachToWindow()
        shadowOf(Looper.getMainLooper()).idle()
        layout()
        val keyboard = (wm.getEssentialWindow(KeyboardWindow) as KeyboardWindow).currentKeyboard!!
        assertEquals(LayoutVariant.Split, ReflectionHelpers.getField(keyboard, "currentLayoutVariant"))
    }

    @Test @Config(qualifiers = "w851dp-h393dp-land-xhdpi")
    fun enabledSplitKeyboardExitsAutomaticLandscapeFloating() {
        create(floating = false, autoFloating = true)
        assertTrue(input.isFloating)
        AppPrefs.getInstance().keyboard.splitKeyboardEnabled.setValue(true)
        shadowOf(Looper.getMainLooper()).idle()
        layout()
        assertFalse(input.isFloating)
        assertFalse(prefs.floatingModeEnabled.getValue())
        val keyboard = (wm.getEssentialWindow(KeyboardWindow) as KeyboardWindow).currentKeyboard!!
        assertEquals(LayoutVariant.Split, ReflectionHelpers.getField(keyboard, "currentLayoutVariant"))
    }

    @Test @Config(qualifiers = "w851dp-h393dp-land-xhdpi")
    fun floatingKeyboardSuppressesSplitLayout() {
        // Floating landscape width is ~314dp; a 300dp threshold would otherwise split the card.
        AppPrefs.getInstance().keyboard.splitKeyboardThresholdLandscape.setValue(300)
        create(floating = true, split = true)
        attachToWindow()
        shadowOf(Looper.getMainLooper()).idle()
        layout()
        val keyboard = (wm.getEssentialWindow(KeyboardWindow) as KeyboardWindow).currentKeyboard!!
        assertEquals(LayoutVariant.Docked, ReflectionHelpers.getField(keyboard, "currentLayoutVariant"))
    }

    @Test @Config(qualifiers = "w851dp-h393dp-land-xhdpi")
    fun landscapeResetUsesTheSameCompactDefaultAsFirstEntry() {
        prefs.floatingKeyboardWidthLandscapeRatio.setValue(-1f)
        prefs.floatingKeyboardHeightLandscapeRatio.setValue(-1f)
        create()
        val metrics = input.resources.displayMetrics
        val initialWidth = input.keyboardView.width
        val initialHeight = input.keyboardView.height
        assertEquals((minOf(metrics.widthPixels, metrics.heightPixels) * .8f).toInt(), initialWidth)
        val x = input.keyboardView.translationX
        val y = input.keyboardView.translationY
        down(x + 2, y + 2)
        up(x + 32, y + 32)
        layout()
        assertNotEquals(initialWidth, input.keyboardView.width)
        chrome.resetButton.performClick()
        layout()
        assertEquals(initialWidth, input.keyboardView.width)
        assertEquals(initialHeight, input.keyboardView.height)
        assertEquals(.7f, prefs.floatingKeyboardWidthPortraitRatio.getValue())
        assertEquals(.22f, prefs.floatingKeyboardHeightPortraitRatio.getValue())
    }

    @Test fun fullWindowTouchRegionExistsOnlyDuringTheGesture() {
        create()
        val region = Region()
        input.getFloatingKeyboardRegion(region)
        assertFalse(region.contains(0, 0))
        val x = input.keyboardView.translationX
        val y = input.keyboardView.translationY
        down(x + 2, y + 2)
        input.getFloatingKeyboardRegion(region)
        assertTrue(region.contains(0, 0))
        up(x + 2, y + 2)
        chrome.frame.hide()
        input.getFloatingKeyboardRegion(region)
        assertFalse(region.contains(0, 0))
    }

    @Test fun dismissalGuideCloseRemainsInsideDockedAndFloatingTouchRegions() {
        for (floating in listOf(false, true)) {
            create(floating)
            attachToWindow()
            var closed = 0
            input.showHideKeyboardGuide { closed++ }
            layout()
            input.viewTreeObserver.dispatchOnPreDraw()
            val guide = ReflectionHelpers.getField<KeyboardDismissalGuideView>(input, "hideKeyboardGuide")
            assertTrue(guide.height >= input.context.dp(104))
            assertTrue(guide.y >= 0)
            assertTrue(guide.y + guide.height <= input.keyboardView.y)
            val location = IntArray(2)
            guide.closeButton.getLocationInWindow(location)
            val region = Region()
            if (floating) input.getFloatingKeyboardRegion(region) else input.getDockedKeyboardRegion(region)
            assertTrue(region.contains(location[0] + guide.closeButton.width / 2,
                location[1] + guide.closeButton.height / 2))
            guide.closeButton.performClick()
            assertEquals(1, closed)
            assertNull(ReflectionHelpers.getField<Any?>(input, "hideKeyboardGuide"))
            host!!.pause().stop().destroy()
            host = null
        }
    }

    @Test fun interruptedDismissalGuideCanReappearAndFollowsFloatingKeyboard() {
        create()
        attachToWindow()
        var closed = 0
        input.showHideKeyboardGuide { closed++ }
        layout()
        input.viewTreeObserver.dispatchOnPreDraw()
        val oldGuide = ReflectionHelpers.getField<KeyboardDismissalGuideView>(input, "hideKeyboardGuide")
        input.clearHideKeyboardGuide()
        oldGuide.closeButton.performClick()
        assertEquals(0, closed)
        input.showHideKeyboardGuide { closed++ }
        layout()
        input.keyboardView.translationX = input.context.dp(30).toFloat()
        input.keyboardView.translationY = 0f
        input.viewTreeObserver.dispatchOnPreDraw()
        val guide = ReflectionHelpers.getField<KeyboardDismissalGuideView>(input, "hideKeyboardGuide")
        assertEquals(input.keyboardView.translationX, guide.translationX)
        assertTrue(guide.y >= 0)
        assertTrue(guide.y + guide.height <= input.height)
        val region = Region()
        input.getFloatingKeyboardRegion(region)
        val location = IntArray(2)
        guide.closeButton.getLocationInWindow(location)
        assertTrue(region.contains(location[0] + guide.closeButton.width / 2,
            location[1] + guide.closeButton.height / 2))
        guide.closeButton.performClick()
        assertEquals(1, closed)
    }

    @Test fun pooledPreviewTouchRegionFollowsTranslationAndDisappearsWithoutRelayout() {
        create()
        val popup = ReflectionHelpers.getField<PopupComponent>(input, "popup")
        val region = Region()
        popup.listener.onPopupAction(PopupAction.PreviewAction(42, "a", Rect(80, 100, 130, 160)))
        layout()
        val bubble = popup.root.getChildAt(0)
        input.getFloatingKeyboardRegion(region)
        assertTrue(region.contains(105, 70))
        assertFalse(region.contains(175, 70))

        popup.listener.onPopupAction(PopupAction.PreviewAction(42, "b", Rect(200, 100, 250, 160)))
        input.getFloatingKeyboardRegion(region)
        assertFalse(region.contains(105, 70))
        assertTrue(region.contains(225, 70))
        assertFalse(region.contains(175, 70))
        assertFalse(popup.root.isLayoutRequested)
        assertFalse(input.isLayoutRequested)

        popup.dismissAll()
        input.getFloatingKeyboardRegion(region)
        assertFalse(region.contains(225, 70))
        assertSame(bubble, popup.root.getChildAt(0))
        assertFalse(popup.root.isLayoutRequested)
        assertFalse(input.isLayoutRequested)
    }

    @Test fun modeSwitchFlushesPendingResizeAndHidingEndsTheGesture() {
        create()
        var x = input.keyboardView.translationX
        var y = input.keyboardView.translationY
        val oldWidth = input.keyboardView.width
        down(x + 2, y + 2)
        move(x + 42, y + 52)
        input.toggleFloatingMode()
        assertFalse(input.isFloating)
        assertEquals((oldWidth - 40).toFloat() / input.resources.displayMetrics.widthPixels,
            prefs.floatingKeyboardWidthPortraitRatio.getValue())
        assertFalse(ReflectionHelpers.getField(input, "sizeCommitScheduled"))
        input.toggleFloatingMode()
        layout()
        x = input.keyboardView.translationX
        y = input.keyboardView.translationY
        down(x + 2, y + 2)
        move(x + 12, y + 12)
        input.onFloatingWindowHidden()
        assertFalse(ReflectionHelpers.getField(input, "sizeCommitScheduled"))
        assertFalse(ReflectionHelpers.getField(input, "floatingGestureActive"))
        assertEquals(0f, chrome.frame.alpha)
    }

    @Test fun detachingDiscardsPendingGeometryAndItsFrameCallback() {
        create()
        val x = input.keyboardView.translationX
        val y = input.keyboardView.translationY
        val oldWidth = input.keyboardView.layoutParams.width
        down(x + 2, y + 2)
        move(x + 32, y + 42)
        assertTrue(ReflectionHelpers.getField(input, "pendingFloatingGeometryCommit"))
        ReflectionHelpers.callInstanceMethod<Unit>(input, "onDetachedFromWindow")
        assertFalse(ReflectionHelpers.getField(input, "pendingFloatingGeometryCommit"))
        assertFalse(ReflectionHelpers.getField(input, "sizeCommitScheduled"))
        assertFalse(ReflectionHelpers.getField(input, "floatingWindowFitScheduled"))
        assertEquals(oldWidth, input.keyboardView.layoutParams.width)
    }

    @Test fun oneHandResizeCancelRestoresWidthAndOnlyCompletedDragPersists() {
        create(floating = false)
        prefs.oneHandKeyboardWidthPortraitRatio.setValue(.8f)
        input.toggleOneHandMode()
        layout()
        val handle = ReflectionHelpers.getField<View>(input, "oneHandHandle")
        val initial = ReflectionHelpers.callInstanceMethod<Int>(input, "resolveOneHandWidth")
        touch(handle, MotionEvent.ACTION_DOWN, 10f, 10f)
        touch(handle, MotionEvent.ACTION_MOVE, 90f, 10f)
        flush()
        assertNotEquals(initial, ReflectionHelpers.getField<Int>(input, "oneHandWidthPx"))
        touch(handle, MotionEvent.ACTION_CANCEL, 90f, 10f)
        assertEquals(initial, ReflectionHelpers.getField<Int>(input, "oneHandWidthPx"))
        assertEquals(.8f, prefs.oneHandKeyboardWidthPortraitRatio.getValue(), .0001f)

        touch(handle, MotionEvent.ACTION_DOWN, 10f, 10f)
        touch(handle, MotionEvent.ACTION_MOVE, 90f, 10f)
        touch(handle, MotionEvent.ACTION_POINTER_DOWN, 90f, 10f)
        touch(handle, MotionEvent.ACTION_UP, 90f, 10f)
        assertEquals(initial, ReflectionHelpers.getField<Int>(input, "oneHandWidthPx"))
        assertEquals(.8f, prefs.oneHandKeyboardWidthPortraitRatio.getValue(), .0001f)

        touch(handle, MotionEvent.ACTION_DOWN, 10f, 10f)
        touch(handle, MotionEvent.ACTION_MOVE, 90f, 10f)
        touch(handle, MotionEvent.ACTION_UP, 90f, 10f)
        val completed = ReflectionHelpers.getField<Int>(input, "oneHandWidthPx")
        assertEquals(completed.toFloat() / input.width,
            prefs.oneHandKeyboardWidthPortraitRatio.getValue(), .0001f)
        val side = ReflectionHelpers.getField<Boolean>(input, "oneHandOnRight")
        touch(handle, MotionEvent.ACTION_DOWN, 10f, 10f)
        touch(handle, MotionEvent.ACTION_UP, 10f, 10f)
        assertEquals(!side, ReflectionHelpers.getField<Boolean>(input, "oneHandOnRight"))
        assertTrue(handle.performLongClick())
        assertFalse(input.isOneHanded)
        assertFalse(prefs.oneHandModeEnabled.getValue())
    }

    @Test fun oneHandDockedHeightGapAndPreeditPaddingResetAfterLeavingOneHand() {
        create(floating = false)
        prefs.oneHandKeyboardWidthPortraitRatio.setValue(.8f)
        val containerWidth = input.width
        assertTrue(containerWidth > 0)
        val fullHeight = wm.view.layoutParams.height
        val preeditRoot = ReflectionHelpers.getField<PreeditComponent>(input, "preedit").ui.root

        input.toggleOneHandMode()
        layout()
        val oneHandWidth = ReflectionHelpers.callInstanceMethod<Int>(input, "resolveOneHandWidth")
        val keyboard = (wm.getEssentialWindow(KeyboardWindow) as KeyboardWindow).currentKeyboard!!
        assertEquals(
            OneHandGeometry.dockedHeight(fullHeight, oneHandWidth, containerWidth, oneHand = true),
            wm.view.layoutParams.height
        )
        assertTrue(wm.view.layoutParams.height < fullHeight)
        assertEquals(
            OneHandGeometry.dockedGapScale(oneHandWidth, containerWidth),
            ReflectionHelpers.getField<Float>(keyboard, "horizontalGapScale"),
            0.0001f
        )
        val remaining = containerWidth - oneHandWidth
        assertEquals(remaining, preeditRoot.paddingLeft + preeditRoot.paddingRight)
        assertEquals(0, preeditRoot.paddingTop)
        assertEquals(0, preeditRoot.paddingBottom)
        assertTrue(preeditRoot.paddingLeft == 0 || preeditRoot.paddingRight == 0)
        assertTrue(preeditRoot.paddingLeft == remaining || preeditRoot.paddingRight == remaining)

        input.toggleOneHandMode()
        layout()
        assertFalse(input.isOneHanded)
        assertEquals(fullHeight, wm.view.layoutParams.height)
        assertEquals(
            1f,
            ReflectionHelpers.getField<Float>(keyboard, "horizontalGapScale"),
            0.0001f
        )
        assertEquals(0, preeditRoot.paddingLeft)
        assertEquals(0, preeditRoot.paddingRight)
        val bar = ReflectionHelpers.getField<KawaiiBarComponent>(input, "kawaiiBar")
        assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, bar.view.layoutParams.width)
    }

    @Test fun oneHandFullWidthKeepsFullHeightAndGap() {
        create(floating = false)
        prefs.oneHandKeyboardWidthPortraitRatio.setValue(1f)
        val fullHeight = wm.view.layoutParams.height
        val containerWidth = input.width
        input.toggleOneHandMode()
        layout()
        val oneHandWidth = ReflectionHelpers.callInstanceMethod<Int>(input, "resolveOneHandWidth")
        assertEquals(containerWidth, oneHandWidth)
        assertEquals(fullHeight, wm.view.layoutParams.height)
        val keyboard = (wm.getEssentialWindow(KeyboardWindow) as KeyboardWindow).currentKeyboard!!
        assertEquals(
            1f,
            ReflectionHelpers.getField<Float>(keyboard, "horizontalGapScale"),
            0.0001f
        )
    }

    @Test fun oneHandWidthFollowsCurrentWindowWithoutOverwritingOrientationPreference() {
        create(floating = false)
        prefs.oneHandKeyboardWidthPortraitRatio.setValue(.8f)
        prefs.oneHandKeyboardWidthLandscapeRatio.setValue(.65f)
        input.toggleOneHandMode()
        layout()
        input.measure(View.MeasureSpec.makeMeasureSpec(500, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(input.height, View.MeasureSpec.EXACTLY))
        input.layout(0, 0, 500, input.measuredHeight)
        ReflectionHelpers.callInstanceMethod<Unit>(input, "updateKeyboardSize")
        assertEquals(400, ReflectionHelpers.callInstanceMethod<Int>(input, "resolveOneHandWidth"))
        assertEquals(.8f, prefs.oneHandKeyboardWidthPortraitRatio.getValue(), .0001f)
        assertEquals(.65f, prefs.oneHandKeyboardWidthLandscapeRatio.getValue(), .0001f)
    }

    private fun create(floating: Boolean = true, autoFloating: Boolean = false, split: Boolean = false) {
        SplitKeyboardStateManager.init(RuntimeEnvironment.getApplication())
        AppPrefs.getInstance().advanced.disableAnimation.setValue(true)
        AppPrefs.getInstance().advanced.keyboardHeightPercentBase.setValue(KeyboardHeightPercentBase.DisplayMetrics)
        prefs.floatingModeEnabled.setValue(floating)
        prefs.oneHandModeEnabled.setValue(false)
        prefs.autoFloatingLandscape.setValue(autoFloating)
        AppPrefs.getInstance().keyboard.splitKeyboardEnabled.setValue(split)
        prefs.floatingKeyboardWidthPortraitRatio.setValue(.7f)
        prefs.floatingKeyboardHeightPortraitRatio.setValue(.22f)
        prefs.floatingKeyboardXPortraitRatio.setValue(.1f)
        prefs.floatingKeyboardYPortraitRatio.setValue(.2f)
        val service = Robolectric.buildService(FcitxInputMethodService::class.java).get()
        ReflectionHelpers.setField(service, "fcitx", connection)
        input = InputView(service, connection, ThemePreset.PixelLight)
        service.inputView = input
        shadowOf(Looper.getMainLooper()).idle()
        ReflectionHelpers.callInstanceMethod<Unit>(input, "updateKeyboardSize")
        layout()
    }

    private fun layout() {
        repeat(2) {
            input.measure(View.MeasureSpec.makeMeasureSpec(input.resources.displayMetrics.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(input.resources.displayMetrics.heightPixels, View.MeasureSpec.EXACTLY))
            input.layout(0, 0, input.measuredWidth, input.measuredHeight)
        }
    }
    private fun attachToWindow() {
        host = Robolectric.buildActivity(Activity::class.java).setup().visible()
        host!!.get().setContentView(input)
        shadowOf(Looper.getMainLooper()).idle()
        layout()
        assertTrue(input.isAttachedToWindow)
    }
    private fun gripScreenPosition(): Pair<Float, Float> {
        val location = IntArray(2)
        chrome.dragHandle.getLocationOnScreen(location)
        return location[0] + chrome.dragHandle.width / 2f to location[1] + chrome.dragHandle.height / 2f
    }
    private fun runWindowFit() {
        val fit = ReflectionHelpers.getField<Runnable>(input, "floatingWindowFitRunnable")
        input.removeCallbacks(fit)
        fit.run()
    }
    private fun touchInput(action: Int, screenX: Float, screenY: Float) {
        val location = IntArray(2)
        input.getLocationOnScreen(location)
        val event = MotionEvent.obtain(100L, 150L, action, screenX, screenY, 0)
        event.offsetLocation(-location[0].toFloat(), -location[1].toFloat())
        try { assertTrue(input.dispatchTouchEvent(event)) } finally { event.recycle() }
    }
    private fun down(x: Float, y: Float) = touch(chrome.frame, MotionEvent.ACTION_DOWN, x, y)
    private fun move(x: Float, y: Float) = touch(chrome.frame, MotionEvent.ACTION_MOVE, x, y)
    private fun up(x: Float, y: Float) = touch(chrome.frame, MotionEvent.ACTION_UP, x, y)
    private fun flush() = ReflectionHelpers.callInstanceMethod<Unit>(input, "flushPendingSizeCommit")
    private fun touch(view: View, action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(100L, 150L, action, x, y, 0)
        try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
    }
    private fun defaultValue(type: Class<*>): Any? = when {
        type == java.lang.Boolean.TYPE -> false
        type == java.lang.Integer.TYPE -> 0
        type == java.lang.Long.TYPE -> 0L
        type == java.lang.Float.TYPE -> 0f
        type == java.lang.Double.TYPE -> 0.0
        type == java.lang.Void.TYPE -> null
        type.isArray -> Array.newInstance(type.componentType!!, 0)
        type == String::class.java -> ""
        else -> null
    }
}
