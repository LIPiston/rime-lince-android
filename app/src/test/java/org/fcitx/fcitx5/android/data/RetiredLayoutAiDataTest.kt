/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import android.app.Application
import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class RetiredLayoutAiDataTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun removesRetiredConnectionsHistoryAndProposalsWithoutTouchingOtherData() {
        val settings = context.getSharedPreferences("js_voice_plugins", Context.MODE_PRIVATE)
        settings.edit().putString("s:configuration-assistants:apiKey", "old-key")
            .putString("v:configuration-assistants:profiles", "old-profile")
            .putString("s:other-owner:credential", "keep").commit()
        val history = context.getSharedPreferences("configuration_assistant_history", Context.MODE_PRIVATE)
        history.edit().putString("history:layout", "old conversation").commit()
        val pending = File(context.noBackupFilesDir, "assistant_pending").apply { mkdirs() }
        val old = File(pending, "layout.json.bak").apply { writeText("old proposal") }
        val unknown = File(pending, "unrelated.txt").apply { writeText("keep") }
        RetiredLayoutAiData.clear(context)
        RetiredLayoutAiData.clear(context)
        assertEquals(mapOf("s:other-owner:credential" to "keep"), settings.all)
        assertTrue(history.all.isEmpty())
        assertFalse(old.exists())
        assertEquals("keep", unknown.readText())
    }

    @Test fun doesNotFollowLinkedPendingDirectory() {
        val outside = Files.createTempDirectory("retired-ai-outside").toFile()
        try {
            val preserved = File(outside, "layout.json").apply { writeText("keep") }
            val link = File(context.noBackupFilesDir, "assistant_pending")
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            RetiredLayoutAiData.clear(context)
            assertEquals("keep", preserved.readText())
            Files.delete(link.toPath())
        } finally { outside.deleteRecursively() }
    }

    @Test fun skipsDeviceProtectedStorage() {
        val protected = context.createDeviceProtectedStorageContext()
        val history = protected.getSharedPreferences("configuration_assistant_history", Context.MODE_PRIVATE)
        history.edit().putString("history:layout", "keep while locked").commit()
        RetiredLayoutAiData.clear(protected)
        assertEquals("keep while locked", history.getString("history:layout", null))
    }
}
