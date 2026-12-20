/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings

import kotlinx.coroutines.*
import org.fcitx.fcitx5.android.data.RimeAssistantFiles
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RimeSettingsFilesTest {
    @get:Rule val temp = TemporaryFolder()
    private fun target() = RimeAssistantFiles.Target("rime", temp.newFolder().canonicalPath)

    @Test fun concurrentPagesShareCaptureAndChangesInvalidateTheSingleEntry() = runBlocking {
        val target = target()
        val file = File(target.path, "lince.schema.yaml").apply { writeText("schema: lince\n") }
        var captures = 0
        val cache = RimeSettingsFiles(capture = { captures++; RimeAssistantFiles.capture(it) })
        val values = coroutineScope { List(8) { async { cache.snapshot(target) } }.awaitAll() }
        assertEquals(1, captures)
        assertSame(values.first(), cache.peek())
        values.forEach { assertSame(values.first(), it) }
        cache.invalidate()
        assertNull(cache.peek())
        assertNotSame(values.first(), cache.snapshot(target))
        assertEquals(2, captures)
        file.appendText("name: changed\n")
        assertTrue(cache.snapshot(target).files.getValue(file.name).content.contains("changed"))
        assertEquals(3, captures)
        val other = target()
        cache.snapshot(other)
        cache.snapshot(target)
        assertEquals(5, captures) // Only one bounded workspace is retained.
    }

    @Test fun maintenanceInvalidatesImmediatelyButWaitsForCompletionBeforeReading() = runBlocking {
        val cache = RimeSettingsFiles()
        val target = target()
        cache.snapshot(target)
        cache.invalidate(false)
        assertNull(cache.peek())
        assertFalse(cache.invalidations.value.available)
        assertTrue(runCatching { cache.snapshot(target) }.isFailure)
        cache.invalidate(true)
        assertTrue(cache.invalidations.value.available)
        assertNotNull(cache.snapshot(target))
    }

    @Test fun invalidationDuringCaptureCannotPublishAnOldWorkspace() = runBlocking {
        val target = target()
        lateinit var cache: RimeSettingsFiles
        cache = RimeSettingsFiles(capture = {
            RimeAssistantFiles.capture(it).also { cache.invalidate() }
        })
        val result = runCatching { cache.snapshot(target) }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
    }

    @Test fun metadataCacheNeverBypassesFullContentConflictCheckBeforeSaving() = runBlocking {
        val target = target()
        val file = File(target.path, "lince.custom.yaml").apply { writeText("value: old\n") }
        val cache = RimeSettingsFiles()
        val captured = cache.snapshot(target)
        val modified = file.lastModified()
        file.writeText("value: new\n")
        assertTrue(file.setLastModified(modified))
        assertSame(captured, cache.snapshot(target)) // Metadata is only a display hint.
        assertTrue(runCatching { RimeAssistantFiles.verify(File(target.path), captured.expected) }.isFailure)
    }
}
