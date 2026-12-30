/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.core.view.allViews
import androidx.lifecycle.setViewTreeLifecycleOwner
import java.time.Duration
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.CorrectionKeyLayout
import org.fcitx.fcitx5.android.core.InputMethodEntry
import org.fcitx.fcitx5.android.core.InputMethodSubMode
import org.fcitx.fcitx5.android.core.SpatialLearningPermit
import org.fcitx.fcitx5.android.core.StrokeActionContext
import org.fcitx.fcitx5.android.core.StrokeFilterState
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.SplitKeyboardStateManager
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialDecisionSource
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialKeyId
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialModel
import org.fcitx.fcitx5.android.input.keyboard.spatial.TouchOrigin
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import splitties.dimensions.dp

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class SpatialBaselineDispatchTest {
    private val contextId = StrokeActionContext(21, 5)
    private val qwertyRows: List<List<KeyDef>> = listOf(
        "qwertyuiop".map { AlphabetKey(it.toString(), it.toString()) },
        "asdfghjkl".map { AlphabetKey(it.toString(), it.toString()) },
        "zxcvbnm".map { AlphabetKey(it.toString(), it.toString()) },
    )

    private fun withKeyboard(
        strokeEnabled: Boolean,
        strokeAvailable: Boolean,
        vivo: Boolean = false,
        block: (BaseKeyboard, MutableList<Pair<KeyAction, TouchOrigin?>>, SpatialLearningPermit) -> Unit,
    ) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val prefs = AppPrefs.getInstance()
        val split = prefs.keyboard.splitKeyboardEnabled
        val stroke = prefs.keyboard.strokeGestureEnabled
        val vivoPref = prefs.advanced.vivoKeypressWorkaround
        val popup = prefs.keyboard.popupOnKeyPress
        val spatial = prefs.internal.spatialTouchEnabled
        val oldSplit = split.getValue()
        val oldStroke = stroke.getValue()
        val oldVivo = vivoPref.getValue()
        val oldPopup = popup.getValue()
        val oldSpatial = spatial.getValue()
        val oldManager = ReflectionHelpers.getStaticField<SplitKeyboardStateManager?>(
            SplitKeyboardStateManager::class.java, "instance"
        )
        try {
            ReflectionHelpers.setStaticField(SplitKeyboardStateManager::class.java, "instance", null)
            SplitKeyboardStateManager.init(RuntimeEnvironment.getApplication())
            split.setValue(false)
            stroke.setValue(strokeEnabled)
            vivoPref.setValue(vivo)
            popup.setValue(false)
            spatial.setValue(true)
            val permit = SpatialLearningPermit(true, 11, 22, 33, 44)
            val keyboard = object : BaseKeyboard(activity.get(), ThemePreset.PixelLight, { qwertyRows }) {
                override val supportsStrokeGesture: Boolean get() = true
                override val spatialLayoutEligible: Boolean get() = true
                override fun currentLayoutSignature() = "spatial-baseline-dispatch-test"
            }
            val events = mutableListOf<Pair<KeyAction, TouchOrigin?>>()
            keyboard.keyActionListener = object : KeyActionListener {
                override fun onKeyAction(action: KeyAction, source: KeyActionListener.Source) {
                    events += action to null
                }

                override fun onKeyAction(
                    action: KeyAction,
                    source: KeyActionListener.Source,
                    touchOrigin: TouchOrigin?,
                ) {
                    events += action to touchOrigin
                }
            }
            try {
                activity.get().setContentView(keyboard)
                keyboard.setViewTreeLifecycleOwner(activity.get())
                keyboard.onAttach()
                keyboard.updateStrokeFilter(StrokeFilterState(available = strokeAvailable, context = contextId), strokeAvailable)
                layout(keyboard)
                keyboard.spatialRuntime.permit = permit
                block(keyboard, events, permit)
            } finally {
                keyboard.onDetach()
            }
        } finally {
            activity.get().finish()
            activity.pause().stop().destroy()
            split.setValue(oldSplit)
            stroke.setValue(oldStroke)
            vivoPref.setValue(oldVivo)
            popup.setValue(oldPopup)
            spatial.setValue(oldSpatial)
            ReflectionHelpers.setStaticField(SplitKeyboardStateManager::class.java, "instance", oldManager)
        }
    }

    private fun layout(keyboard: BaseKeyboard) {
        val width = keyboard.dp(640)
        val height = keyboard.dp(320)
        repeat(3) {
            keyboard.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            )
            keyboard.layout(0, 0, width, height)
        }
        ReflectionHelpers.callInstanceMethod<Unit>(keyboard, "rebuildSpatialGeometry")
    }

    private fun letterKey(keyboard: BaseKeyboard, letter: Char) =
        keyboard.allViews.filterIsInstance<KeyView>().single { it.spatialLetter == letter }

    private fun rectOf(keyboard: BaseKeyboard, key: KeyView) = Rect(0, 0, key.width, key.height).also {
        keyboard.offsetDescendantRectToMyCoords(key, it)
        assertFalse("key bounds must be non-empty", it.isEmpty)
    }

    private fun tapAt(keyboard: BaseKeyboard, x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0).let { ev ->
            try { assertTrue(keyboard.dispatchTouchEvent(ev)) } finally { ev.recycle() }
        }
        MotionEvent.obtain(down, down + 20, MotionEvent.ACTION_UP, x, y, 0).let { ev ->
            try { assertTrue(keyboard.dispatchTouchEvent(ev)) } finally { ev.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(120))
    }

    private fun strokeDownAt(keyboard: BaseKeyboard, x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0).let { ev ->
            try { assertTrue(keyboard.dispatchTouchEvent(ev)) } finally { ev.recycle() }
        }
        MotionEvent.obtain(down, down + 20, MotionEvent.ACTION_MOVE, x, y + keyboard.dp(90), 0).let { ev ->
            try { assertTrue(keyboard.dispatchTouchEvent(ev)) } finally { ev.recycle() }
        }
        MotionEvent.obtain(down, down + 40, MotionEvent.ACTION_UP, x, y + keyboard.dp(90), 0).let { ev ->
            try { assertTrue(keyboard.dispatchTouchEvent(ev)) } finally { ev.recycle() }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(120))
    }

    private fun trainedModelShiftingAToB(keyboard: BaseKeyboard): SpatialModel {
        val profile = checkNotNull(keyboard.spatialRuntime.profile)
        val a = SpatialKeyId(1, 0)
        val s = SpatialKeyId(1, 1)
        return SpatialModel().also { model ->
            check(model.replaceRecords(listOf(
                SpatialModel.Record(profile, a, SpatialModel.KeyState(-0.20f, 0f, 40)),
                SpatialModel.Record(profile, s, SpatialModel.KeyState(-0.20f, 0f, 40)),
            )))
        }
    }

    @Test fun baselineTapWithStrokeSupportEnabledStillDeliversBaselineOrigin() {
        withKeyboard(strokeEnabled = true, strokeAvailable = true) { keyboard, events, _ ->
            val a = letterKey(keyboard, 'a')
            val rect = rectOf(keyboard, a)
            tapAt(keyboard, rect.exactCenterX(), rect.exactCenterY())
            val tap = events.single { it.first is KeyAction.FcitxKeyAction }
            val origin = assertNotNull("baseline tap must carry TouchOrigin", tap.second)
            assertEquals('a', tap.second!!.baselineChar)
            assertEquals('a', tap.second!!.resolvedChar)
            assertEquals(SpatialDecisionSource.BASELINE, tap.second!!.decisionSource)
            assertNotNull(origin)
        }
    }

    @Test fun boundaryTapRedirectsWhenStrokeGestureDisabled() {
        withKeyboard(strokeEnabled = false, strokeAvailable = true) { keyboard, events, _ ->
            keyboard.spatialRuntime.model = trainedModelShiftingAToB(keyboard)
            val a = letterKey(keyboard, 'a')
            val rect = rectOf(keyboard, a)
            // Press near the right edge of 'a' where the trained negative dx shifts ownership to 's'.
            tapAt(keyboard, rect.right - 2f, rect.exactCenterY())
            val tap = events.single { it.first is KeyAction.FcitxKeyAction }
            val keyAction = tap.first as KeyAction.FcitxKeyAction
            assertEquals("s", keyAction.act)
            val origin = tap.second
            assertNotNull("retargeted tap must carry TouchOrigin", origin)
            assertEquals('a', origin!!.baselineChar)
            assertEquals('s', origin.resolvedChar)
            assertEquals(SpatialDecisionSource.SPATIAL, origin.decisionSource)
        }
    }

    @Test fun boundaryTapPreservesStrokeStartKeyAndStrokeCaptureEmitsNoOrigin() {
        withKeyboard(strokeEnabled = true, strokeAvailable = true) { keyboard, events, _ ->
            keyboard.spatialRuntime.model = trainedModelShiftingAToB(keyboard)
            val a = letterKey(keyboard, 'a')
            val rect = rectOf(keyboard, a)
            tapAt(keyboard, rect.right - 2f, rect.exactCenterY())
            val tap = events.single { it.first is KeyAction.FcitxKeyAction }
            assertEquals("a", (tap.first as KeyAction.FcitxKeyAction).act)
            assertEquals(SpatialDecisionSource.BASELINE, tap.second?.decisionSource)

            events.clear()
            strokeDownAt(keyboard, rect.exactCenterX(), rect.exactCenterY())
            assertTrue("stroke gesture must dispatch StrokeFilter", events.any { it.first is KeyAction.StrokeFilter })
            assertTrue("stroke gesture must not emit TouchOrigin", events.all { it.second == null })
        }
    }

    @Test fun spatialRuntimePublishesCorrectionLayoutAfterRebuildAndClearsOnInvalidate() {
        withKeyboard(strokeEnabled = false, strokeAvailable = false) { keyboard, _, _ ->
            assertNotNull(keyboard.spatialRuntime.correctionLayout())
            var published: CorrectionKeyLayout? = null
            var changes = 0
            keyboard.spatialRuntime.onCorrectionLayoutChanged = { published = it; changes++ }
            layout(keyboard)
            assertEquals(2, changes)
            assertNotNull(published)
            assertEquals(keyboard.spatialRuntime.geometryEpoch, published!!.geometryEpoch)
            keyboard.spatialRuntime.invalidateGeometry()
            assertEquals(3, changes)
            assertNull(published)
            assertNull(keyboard.spatialRuntime.correctionLayout())
        }
    }

    @Test fun textKeyboardAllows26KeyDoublePinyinAndRejectsCompactLayouts() {
        val context = RuntimeEnvironment.getApplication()
        SplitKeyboardStateManager.init(context)
        val cases = listOf(
            "lince" to true,
            "double_pinyin" to true,
            "double_pinyin_flypy" to true,
            "double_pinyin_shoudao" to true,
            "lince_14" to false,
            "double_pinyin_14" to false,
            "double_pinyin_flypy_14" to false,
            "lince_9" to false,
            "ascii" to false,
        )
        for ((schema, expected) in cases) {
            val ime = InputMethodEntry(
                "rime", schema, "fcitx-rime", "", "中", "zh", "rime", false,
                InputMethodSubMode(schema, schema, "fcitx-rime:$schema")
            )
            val keyboard = TextKeyboard(context, ThemePreset.PixelLight, initialIme = ime, isPreview = false)
            try {
                val eligible = ReflectionHelpers.callInstanceMethod<Boolean>(keyboard, "getSpatialLayoutEligible")
                assertEquals("schema=$schema", expected, eligible)
            } finally {
                keyboard.onDetach()
            }
        }
    }
}
