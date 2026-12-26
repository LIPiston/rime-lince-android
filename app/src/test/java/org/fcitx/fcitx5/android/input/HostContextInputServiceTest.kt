/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import android.view.View
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.FcitxImmediateState
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import android.view.inputmethod.BaseInputConnection
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.HostContextSnapshot
import org.fcitx.fcitx5.android.core.HostContextPermission
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.cursor.CursorTracker
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class HostContextInputServiceTest {
    private class ReadingConnection(service: FcitxInputMethodService) :
        BaseInputConnection(View(service), true) {
        var reads = 0
        override fun getTextBeforeCursor(length: Int, flags: Int): CharSequence {
            reads++
            assertEquals(HOST_CONTEXT_READ_LIMIT, length)
            return "编辑器前文"
        }
    }

    private fun service(
        flags: CapabilityFlags = CapabilityFlags.DefaultFlags,
        contextCollectionEnabled: Boolean = true,
        permissionAllowed: Boolean = true,
    ): FcitxInputMethodService =
        Robolectric.buildService(FcitxInputMethodService::class.java).get().also { service ->
            val generation = FcitxDaemon.currentInputSession
            // No native engine is needed. Invalidation still queues against a cancelled
            // connection, just as it does after an editor connection has gone away.
            service.fcitx = object : FcitxConnection {
                override val lifecycleScope = CoroutineScope(Job().apply { cancel() })
                override fun <T> runImmediately(block: FcitxImmediateState.() -> T): T = block(
                    object : FcitxImmediateState {
                        override val eventFlow = kotlinx.coroutines.flow.MutableSharedFlow<org.fcitx.fcitx5.android.core.FcitxEvent<*>>()
                        override val isReady = true
                        override val inputMethodEntryCached = org.fcitx.fcitx5.android.core.InputMethodEntry("test")
                        override val statusAreaActionsCached = emptyArray<org.fcitx.fcitx5.android.core.Action>()
                        override val clientPreeditCached = org.fcitx.fcitx5.android.core.FormattedText.Empty
                        override val inputPanelCached = org.fcitx.fcitx5.android.core.FcitxEvent.InputPanelEvent.Data()
                        override val hostContextPermission = HostContextPermission(generation, 1L, permissionAllowed)
                    }
                )
                override suspend fun <T> runOnReady(block: suspend FcitxAPI.() -> T): T = error("No engine")
                override fun runIfReady(block: suspend FcitxAPI.() -> Unit) = error("No engine")
            }
            service.hostContextCollectionForTesting = contextCollectionEnabled
            ReflectionHelpers.setField(service, "capabilityFlags", flags.flags.toLong())
            ReflectionHelpers.getField<CursorTracker>(service, "selection").resetTo(12)
        }

    private fun attach(service: FcitxInputMethodService, connection: ReadingConnection) {
        ReflectionHelpers.setField(service, "mStartedInputConnection", connection)
    }

    private fun capture(service: FcitxInputMethodService): HostContextSnapshot? =
        FcitxInputMethodService::class.java.getDeclaredMethod("captureHostContextForInputKey")
            .apply { isAccessible = true }
            .invoke(service) as HostContextSnapshot?

    @Test fun disabledContextPreferencesDoNotReadEditorText() {
        val prefs = AppPrefs.getInstance().internal
        val options = listOf(prefs.contextPairRerankEnabled, prefs.personalContextPreferenceEnabled)
        val saved = options.map { it.getValue() }
        try {
            options.forEach { it.setValue(false) }
            val started = service(contextCollectionEnabled = false)
            val connection = ReadingConnection(started)
            attach(started, connection)

            assertNull(capture(started))
            assertEquals(0, connection.reads)
        } finally {
            options.zip(saved).forEach { (option, value) -> option.setValue(value) }
        }
    }

    @Test fun eitherContextPreferenceIndependentlyEnablesCollectionAndDisablingStopsIt() {
        val prefs = AppPrefs.getInstance().internal
        val options = listOf(prefs.contextPairRerankEnabled, prefs.personalContextPreferenceEnabled)
        val saved = options.map { it.getValue() }
        try {
            options.forEach { it.setValue(false) }
            options.forEach { option ->
                option.setValue(true)
                val started = service(contextCollectionEnabled = false)
                val connection = ReadingConnection(started)
                attach(started, connection)
                assertEquals(option.key, "编辑器前文", capture(started)?.text)
                assertEquals(1, connection.reads)

                option.setValue(false)
                val stopped = service(contextCollectionEnabled = false)
                val stoppedConnection = ReadingConnection(stopped)
                attach(stopped, stoppedConnection)
                assertNull(capture(stopped))
                assertEquals(0, stoppedConnection.reads)
            }
        } finally {
            options.zip(saved).forEach { (option, value) -> option.setValue(value) }
        }
    }

    @Test fun ordinaryEditorContextIsReadOncePerComposition() {
        val started = service()
        val connection = ReadingConnection(started)
        attach(started, connection)
        assertSame(connection, started.applicationInputConnection)

        assertEquals("编辑器前文", capture(started)?.text)
        assertNull(capture(started))
        assertEquals(1, connection.reads)
    }

    @Test fun nativePrivacyDenialNeverReadsEditorText() {
        val started = service(permissionAllowed = false)
        val connection = ReadingConnection(started)
        attach(started, connection)

        assertNull(capture(started))
        assertEquals(0, connection.reads)
        assertTrue(ReflectionHelpers.getField<org.fcitx.fcitx5.android.core.HostContextCollector>(
            started, "hostContextCollector").captured)
    }

    @Test fun activeCompositionKeepsItsInitialContextWithoutReadingAgain() {
        val started = service()
        val connection = ReadingConnection(started)
        attach(started, connection)
        val first = checkNotNull(capture(started))
        val collector = ReflectionHelpers.getField<org.fcitx.fcitx5.android.core.HostContextCollector>(
            started, "hostContextCollector")
        collector.onComposingStateChanged(true)
        ReflectionHelpers.setField(started, "backspaceGuardClientPreeditNotEmpty", true)

        assertNull(capture(started))
        assertEquals(1, connection.reads)
        assertEquals("Ending the composition must invalidate the original context",
            first.copy(composition = first.composition + 1, text = "", clearing = true),
            collector.onComposingStateChanged(false))
    }

    @Test fun changedConnectionDuringCompositionIsExcludedWithoutReadingIt() {
        val started = service()
        val original = ReadingConnection(started)
        attach(started, original)
        checkNotNull(capture(started))
        val collector = ReflectionHelpers.getField<org.fcitx.fcitx5.android.core.HostContextCollector>(
            started, "hostContextCollector")
        collector.onComposingStateChanged(true)
        ReflectionHelpers.setField(started, "backspaceGuardClientPreeditNotEmpty", true)
        val replacement = ReadingConnection(started)
        attach(started, replacement)

        assertNull(capture(started))
        assertEquals(1, original.reads)
        assertEquals(0, replacement.reads)
        assertNull(collector.onComposingStateChanged(false))
    }

    @Test fun alreadyActiveCompositionWithoutAnInitialCaptureIsExcluded() {
        val started = service()
        val connection = ReadingConnection(started)
        attach(started, connection)
        ReflectionHelpers.setField(started, "backspaceGuardClientPreeditNotEmpty", true)

        assertNull(capture(started))
        assertEquals(0, connection.reads)
        assertTrue(ReflectionHelpers.getField<org.fcitx.fcitx5.android.core.HostContextCollector>(
            started, "hostContextCollector").captured)
    }

    @Test fun protectedEditorAndInternalPanelNeverReadEditorContext() {
        val protectedService = service(CapabilityFlags(CapabilityFlag.Sensitive))
        val protectedConnection = ReadingConnection(protectedService)
        attach(protectedService, protectedConnection)
        val protected = protectedService
        assertNull(capture(protected))
        assertEquals(0, protectedConnection.reads)

        val panelService = service()
        val application = ReadingConnection(panelService)
        val panel = ReadingConnection(panelService)
        attach(panelService, application)
        val withPanel = panelService
        withPanel.panelInputConnection = panel
        assertNull(capture(withPanel))
        assertEquals(0, application.reads)
        assertEquals(0, panel.reads)
        assertTrue(ReflectionHelpers.getField<org.fcitx.fcitx5.android.core.HostContextCollector>(
            withPanel, "hostContextCollector").captured)
    }

    private companion object {
        const val HOST_CONTEXT_READ_LIMIT = 64
    }
}
