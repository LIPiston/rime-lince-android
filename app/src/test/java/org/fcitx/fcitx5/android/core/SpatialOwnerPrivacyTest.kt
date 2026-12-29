/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.fcitx.directrime.Snapshot
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class SpatialOwnerPrivacyTest {
    private val backends = mutableListOf<DirectRimeBackend>()

    @After fun close() = runBlocking {
        backends.forEach { backend ->
            ReflectionHelpers.setField(backend, "started", false)
            ReflectionHelpers.getField<CoroutineScope>(backend, "engineScope").cancel()
            ReflectionHelpers.getField<InputEventQueue>(backend, "events")
                .let { ReflectionHelpers.getField<Channel<Unit>>(it, "available").cancel() }
            ReflectionHelpers.getField<kotlinx.coroutines.ExecutorCoroutineDispatcher>(backend, "owner").close()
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
