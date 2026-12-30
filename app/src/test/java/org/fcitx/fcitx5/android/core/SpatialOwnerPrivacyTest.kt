/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.fcitx.directrime.RawInputState
import org.fcitx.directrime.Snapshot
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.keyboard.spatial.KeyHitGeometry
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialDecisionSource
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialKeyId
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialLayoutVariant
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialOneHandMode
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialOrientation
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialProfileKey
import org.fcitx.fcitx5.android.input.keyboard.spatial.TouchOrigin
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import android.os.SystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class, NativeTestShadow::class])
class SpatialOwnerPrivacyTest {
    private val backends = mutableListOf<DirectRimeBackend>()

    @After fun close() {
        runBlocking {
            backends.forEach { backend ->
                ReflectionHelpers.setField(backend, "started", false)
                ReflectionHelpers.getField<CoroutineScope>(backend, "engineScope").cancel()
                ReflectionHelpers.getField<InputEventQueue>(backend, "events")
                    .let { ReflectionHelpers.getField<Channel<Unit>>(it, "available").cancel() }
                ReflectionHelpers.getField<kotlinx.coroutines.ExecutorCoroutineDispatcher>(backend, "owner").close()
            }
        }
        File(FcitxApplication.getInstance().noBackupFilesDir, "keyboard-spatial").deleteRecursively()
    }

    private class CommitNative : NativeTestDelegate {
        var generation = 0L
        var injectComments: Array<String>? = null
        private var revision = 0L
        private var raw = ""
        private var preedit = ""
        private var commit = ""
        private var comments = emptyArray<String>()
        private var current: Snapshot? = null

        private fun build(handled: Boolean = true): Snapshot {
            val next = Snapshot(
                generation, ++revision, 0, handled, 0, commit, preedit, "lince", false, 0, true,
                raw.length, arrayOf("你"), comments, emptyArray(), "猞猁拼音", 0, preedit, arrayOf("1"),
                hostContextAllowed = true, hostContextPolicyRevision = 7,
            )
            current = next
            commit = ""
            comments = emptyArray()
            return next
        }

        fun readySnapshot(): Snapshot = build(handled = false)

        override fun options(): Array<String> = emptyArray()

        override fun key(value: Long, sym: Int, mask: Int, release: Boolean): Snapshot {
            assertEquals(generation, value)
            if (release) {
                return Snapshot.reusePresentation(checkNotNull(current), ++revision).also { current = it }
            }
            when {
                sym in 'a'.code..'z'.code -> {
                    raw += sym.toChar()
                    preedit = raw
                    commit = ""
                    comments = injectComments ?: emptyArray()
                    injectComments = null
                }
                sym == 0xff08 -> {
                    raw = raw.dropLast(1)
                    preedit = raw
                    commit = ""
                    comments = emptyArray()
                }
                sym == ' '.code -> {
                    raw = ""
                    preedit = ""
                    commit = "啊"
                    comments = emptyArray()
                }
                else -> {
                    commit = ""
                    comments = emptyArray()
                }
            }
            return build()
        }

        override fun rawInput(value: Long, previous: Long): RawInputState {
            assertEquals(generation, value)
            assertEquals(revision, previous)
            return RawInputState(raw, raw.length)
        }
    }

    private fun snapshot(generation: Long, allowed: Boolean) = Snapshot(
        generation, 1, 0, false, 0, "", "a", "lince", false, 0, true, 1,
        arrayOf("a"), arrayOf(""), emptyArray(), "猞猁拼音", 0, "a", arrayOf("1"),
        hostContextAllowed = allowed, hostContextPolicyRevision = 7,
    )

    private fun assertDenied(
        directBoot: Boolean = false,
        flags: CapabilityFlags = CapabilityFlags.DefaultFlags,
        panel: Boolean = false,
        nativeAllowed: Boolean = true,
        settingEnabled: Boolean = true,
    ) {
        val app = FcitxApplication.getInstance()
        ReflectionHelpers.setField(app, "isDirectBootMode", directBoot)
        val backend = DirectRimeBackend(RuntimeEnvironment.getApplication())
        backends += backend
        AppPrefs.getInstance().internal.spatialTouchEnabled.setValue(settingEnabled)
        ReflectionHelpers.setField(backend, "started", true)
        ReflectionHelpers.setField(backend, "appliedNoLearning", false)
        val generation = backend.invalidateInputSession()
        backend.prepareInputSession(generation, "editor", flags, true)
        ReflectionHelpers.setField(backend, "internalPanelActive", panel)
        val state = snapshot(generation, nativeAllowed)
        ReflectionHelpers.setField(backend, "snapshot", state)
        ReflectionHelpers.callInstanceMethod<Unit>(backend, "syncSpatialLearning",
            ReflectionHelpers.ClassParameter.from(Snapshot::class.java, state))
        assertEquals(SpatialLearningPermit.DENIED, backend.spatialLearningPermit.value)
        val directory = File(app.noBackupFilesDir, "keyboard-spatial")
        assertFalse("denied permission must not create/open the model directory", directory.exists())
    }

    @Test fun cleanCommitLearnsWeakSampleAndBackspaceCorrectionRevocationClearLedger() = runBlocking {
        val app = FcitxApplication.getInstance()
        val originalDirectBoot = app.isDirectBootMode
        val autoCorrection = AppPrefs.getInstance().keyboard.autoCorrection
        val spatialOption = AppPrefs.getInstance().internal.spatialTouchEnabled
        val originalAuto = autoCorrection.getValue()
        val originalSpatial = spatialOption.getValue()
        autoCorrection.setValue(false)
        spatialOption.setValue(true)
        val backend = DirectRimeBackend(RuntimeEnvironment.getApplication())
        backends += backend
        val native = CommitNative()
        try {
            ReflectionHelpers.setField(app, "isDirectBootMode", false)
            ReflectionHelpers.setField(backend, "started", true)
            ReflectionHelpers.setField(backend, "appliedNoLearning", false)
            ReflectionHelpers.setField(backend, "schemas", listOf("lince" to "猞猁拼音"))
            val generation = backend.invalidateInputSession()
            native.generation = generation
            NativeTestShadow.delegate = native
            backend.prepareInputSession(generation, "editor", CapabilityFlags.DefaultFlags, true)
            val initial = native.readySnapshot()
            ReflectionHelpers.setField(backend, "snapshot", initial)
            ReflectionHelpers.callInstanceMethod<Unit>(backend, "syncSpatialLearning",
                ReflectionHelpers.ClassParameter.from(Snapshot::class.java, initial))
            val permit = backend.spatialLearningPermit.value
            assertTrue(permit.allowed)
            val learning = ReflectionHelpers.getField<DirectRimeSpatialLearning>(backend, "spatialLearning")
            withTimeout(2_000) {
                while (ReflectionHelpers.getField<SpatialLearningPermit?>(learning, "loadedFor") != permit) delay(5)
            }
            val profile = SpatialProfileKey(SpatialOrientation.PORTRAIT, SpatialLayoutVariant.DOCKED,
                SpatialOneHandMode.OFF, false, "0123456789abcdef")
            val a = SpatialKeyId(0, 0)
            val b = SpatialKeyId(0, 1)
            suspend fun tapA(comments: Array<String>? = null) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(10))
                val now = SystemClock.uptimeMillis()
                native.injectComments = comments
                val origin = TouchOrigin(now, 0, now, 60f, 50f, 7, a, 'a', 'a', 0,
                    SpatialDecisionSource.BASELINE)
                backend.recordSpatialTouch(origin, profile, listOf(b), 100f, 100f, 50f, 50f, permit)
                backend.sendKey('a', 0u, 0, false, 0)
                assertEquals(1, learning.pendingTouchCount)
            }
            tapA()
            backend.sendKey(' ', 0u, 0, false, 0)
            assertEquals(0, learning.pendingTouchCount)
            assertEquals(1L, learning.model.value.state(profile, a).count)
            assertEquals(0.1f, learning.model.value.state(profile, a).dx, 1e-4f)

            // Backspace history rejects the clean commit and leaves the aggregate unchanged.
            tapA()
            ShadowSystemClock.advanceBy(Duration.ofMillis(10))
            backend.sendKey(0xff08, 0u, 0, false, 0)
            tapA()
            backend.sendKey(' ', 0u, 0, false, 0)
            assertEquals(0, learning.pendingTouchCount)
            assertEquals(1L, learning.model.value.state(profile, a).count)

            // A correction overlay on the mixed snapshot rejects clean commit learning.
            tapA(arrayOf("纠错 · nimenhao"))
            backend.sendKey(' ', 0u, 0, false, 0)
            assertEquals(0, learning.pendingTouchCount)
            assertEquals(1L, learning.model.value.state(profile, a).count)

            // Revocation clears the ledger and aggregate; the following commit learns nothing.
            tapA()
            spatialOption.setValue(false)
            backend.sendKey(' ', 0u, 0, false, 0)
            assertEquals(0, learning.pendingTouchCount)
            assertFalse(backend.spatialLearningPermit.value.allowed)
            assertEquals(0, learning.model.value.records().size)
        } finally {
            ReflectionHelpers.setField(backend, "started", false)
            spatialOption.setValue(originalSpatial)
            autoCorrection.setValue(originalAuto)
            ReflectionHelpers.setField(app, "isDirectBootMode", originalDirectBoot)
        }
    }

    @Test fun passwordPinNoPersonalizedLearningDirectBootPrivateNoLearningAndInternalPanelStayDenied() {
        val app = FcitxApplication.getInstance()
        val originalDirectBoot = app.isDirectBootMode
        val option = AppPrefs.getInstance().internal.spatialTouchEnabled
        val originalSetting = option.getValue()
        try {
            assertDenied(flags = CapabilityFlags(CapabilityFlag.Password))
            assertDenied(flags = CapabilityFlags(CapabilityFlag.Sensitive))
            assertDenied(flags = CapabilityFlags(CapabilityFlag.PasswordOrSensitive))
            assertDenied(directBoot = true)
            assertDenied(nativeAllowed = false) // Native hostContextAllowed rejects private_mode/_no_learning.
            assertDenied(panel = true)
            assertDenied(settingEnabled = false)
        } finally {
            ReflectionHelpers.setField(app, "isDirectBootMode", originalDirectBoot)
            option.setValue(originalSetting)
        }
    }
}
