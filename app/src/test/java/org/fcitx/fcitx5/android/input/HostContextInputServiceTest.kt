/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import android.view.View
import android.view.inputmethod.BaseInputConnection
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.core.CapabilityFlag
import org.fcitx.fcitx5.android.core.CapabilityFlags
import org.fcitx.fcitx5.android.core.HostContextSnapshot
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

    private fun service(flags: CapabilityFlags = CapabilityFlags.DefaultFlags): FcitxInputMethodService =
        Robolectric.buildService(FcitxInputMethodService::class.java).get().also { service ->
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

    @Test fun ordinaryEditorContextIsReadOncePerComposition() {
        val started = service()
        val connection = ReadingConnection(started)
        attach(started, connection)
        assertSame(connection, started.applicationInputConnection)

        assertEquals("编辑器前文", capture(started)?.text)
        assertNull(capture(started))
        assertEquals(1, connection.reads)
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
