/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.usage

import android.app.Application
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ShortSessionCaptureTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun exportJson(
        store: ShortSessionCaptureStore,
        sessionId: Long? = null,
        nowWallMs: Long = 1_000_000L,
        activeSessionId: Long? = null,
        dropped: Long = 0L,
    ): JSONObject = ByteArrayOutputStream().also {
        store.export(it, "test", sessionId, nowWallMs, activeSessionId, dropped)
    }.toString("UTF-8").let(::JSONObject)

    @Test
    fun recordsOnlyAllowedFieldsWithMonotonicSequenceAndExportsPerSession() {
        val dir = temporary.newFolder()
        val store = ShortSessionCaptureStore(dir)
        try {
            val s1 = store.startSession(1_000L)
            assertTrue(store.record(s1, 1_100L, "lince", "nihao", "你好", "space", 0))
            assertTrue(store.record(s1, 1_200L, "lince", "shijie", "世界", "candidate", 1))
            store.endSession(s1, 1_300L, 0)

            val s2 = store.startSession(2_000L)
            assertTrue(store.record(s2, 2_100L, "double_pinyin", "niho", "niho", "enter", -1))
            store.endSession(s2, 2_200L, 2)

            val all = exportJson(store, nowWallMs = 3_000L)
            assertEquals("lince-short-session-capture-v1", all.getString("format"))
            assertEquals(2, all.getJSONArray("sessions").length())

            val onlyS1 = exportJson(store, sessionId = s1, nowWallMs = 3_000L)
            assertEquals(1, onlyS1.getJSONArray("sessions").length())
            val s1Entries = onlyS1.getJSONArray("sessions").getJSONObject(0).getJSONArray("entries")
            assertEquals(2, s1Entries.length())
            val first = s1Entries.getJSONObject(0)
            val second = s1Entries.getJSONObject(1)
            assertEquals(1L, first.getLong("seq"))
            assertEquals(2L, second.getLong("seq"))
            assertEquals(
                setOf("seq", "timestampMs", "schema", "rawPinyin", "chosenText", "selectionMethod", "candidateIndex"),
                first.keys().asSequence().toSet(),
            )

            val onlyS2 = exportJson(store, sessionId = s2, nowWallMs = 3_000L)
            val s2Entry = onlyS2.getJSONArray("sessions").getJSONObject(0).getJSONArray("entries").getJSONObject(0)
            assertEquals(3L, s2Entry.getLong("seq"))
            assertEquals(-1, s2Entry.getInt("candidateIndex"))
            assertEquals("enter", s2Entry.getString("selectionMethod"))
        } finally {
            store.close()
        }
    }

    @Test
    fun rejectsInvalidFieldsAndNeverCreatesDbBeforeStart() {
        val dir = temporary.newFolder("unused")
        val store = ShortSessionCaptureStore(dir)
        assertTrue(store.listSessions(1_000L, null).isEmpty())
        assertNull(store.readSession(1L, 1_000L, null))
        assertFalse(File(dir, ShortSessionCaptureStore.DB_FILE_NAME).exists())

        val sessionId = store.startSession(1_000L)
        assertFalse(store.record(sessionId, 1_100L, "", "nihao", "你好", "space", 0))
        assertFalse(store.record(sessionId, 1_100L, "lince", "NIHAO", "你好", "space", 0))
        assertFalse(store.record(sessionId, 1_100L, "lince", "nihao", "", "space", 0))
        assertFalse(store.record(sessionId, 1_100L, "lince", "nihao", "你好", "swipe", 0))
        assertFalse(store.record(sessionId, 1_100L, "lince", "nihao", "你好", "space", -2))
        assertEquals(0, store.readSession(sessionId, 1_200L, sessionId)!!.entries.size)
        store.close()
    }

    @Test
    fun enforcesRetentionEntryAndByteLimits() {
        val dir = temporary.newFolder()
        val config = ShortSessionCaptureStore.Config(
            retentionMs = 1_000L,
            maxEntries = 3,
            maxBytes = 256L,
            maxDbFileBytes = 1024 * 1024L,
        )
        val store = ShortSessionCaptureStore(dir, config)
        try {
            val old = store.startSession(100L)
            assertTrue(store.record(old, 200L, "lince", "a", "甲", "space", 0))
            store.endSession(old, 300L, 0)

            // Past retention window: old session is pruned.
            val current = store.startSession(2_000L)
            assertNull(store.readSession(old, 2_000L, current))

            assertTrue(store.record(current, 2_100L, "lince", "aa", "乙", "space", 0))
            assertTrue(store.record(current, 2_200L, "lince", "bb", "丙", "space", 0))
            assertTrue(store.record(current, 2_300L, "lince", "cc", "丁", "space", 0))
            assertTrue(store.record(current, 2_400L, "lince", "dd", "戊", "space", 0))

            val detail = store.readSession(current, 2_500L, current)!!
            assertTrue(detail.entries.size <= 3)
            assertEquals("戊", detail.entries.last().chosenText)

            val stats = exportJson(store, nowWallMs = 2_500L, activeSessionId = current)
            assertTrue(stats.getLong("expiredSessions") >= 1L)
            assertTrue(stats.getLong("evictedEntries") >= 2L)
        } finally {
            store.close()
        }
    }

    @Test
    fun deleteSessionAndClearAllRemoveDatabaseFiles() {
        val dir = temporary.newFolder()
        val store = ShortSessionCaptureStore(dir)
        val s1 = store.startSession(1_000L)
        assertTrue(store.record(s1, 1_100L, "lince", "nihao", "你好", "space", 0))
        val s2 = store.startSession(2_000L)
        assertTrue(store.record(s2, 2_100L, "lince", "xiexie", "谢谢", "space", 0))

        store.deleteSession(s1)
        assertNull(store.readSession(s1, 3_000L, null))
        assertNotNull(store.readSession(s2, 3_000L, null))

        store.clearAll()
        assertFalse(File(dir, ShortSessionCaptureStore.DB_FILE_NAME).exists())
        assertFalse(File(dir, "${ShortSessionCaptureStore.DB_FILE_NAME}-wal").exists())
        assertFalse(File(dir, "${ShortSessionCaptureStore.DB_FILE_NAME}-shm").exists())
        assertTrue(store.listSessions(3_000L, null).isEmpty())
    }

    @Test
    fun recorderStartsOffStaysOnUntilStoppedAndIgnoresStaleTokens() = runBlocking {
        val dir = temporary.newFolder()
        val wall = AtomicLong(100_000L)
        val recorder = ShortSessionCaptureRecorder(
            context = RuntimeEnvironment.getApplication(),
            directory = dir,
            wallClock = { wall.get() },
        )
        try {
            // Default off and no DB created until explicitly started.
            while (!recorder.state.value.loaded) delay(10L)
            assertFalse(recorder.state.value.active)
            assertNull(recorder.activeTokenOrNull())
            assertFalse(File(dir, ShortSessionCaptureStore.DB_FILE_NAME).exists())

            val started = recorder.start()
            assertTrue(started.active)

            // Stale token is ignored.
            recorder.offer(
                ShortSessionCaptureRecorder.Observation(started.token + 99, "lince", "bad", "错", "space", 0)
            )
            recorder.offer(
                ShortSessionCaptureRecorder.Observation(started.token, "lince", "nihao", "你好", "space", 0)
            )
            // Does not auto-stop over time.
            wall.addAndGet(10 * 60 * 1000L)
            delay(50L)
            assertTrue(recorder.state.value.active)
            assertEquals(started.token, recorder.activeTokenOrNull())

            // Stop manually.
            recorder.stop()
            assertFalse(recorder.state.value.active)
            assertNull(recorder.activeTokenOrNull())

            // Late offer after manual stop is rejected.
            recorder.offer(
                ShortSessionCaptureRecorder.Observation(started.token, "lince", "late", "迟", "space", 0)
            )
            val sessions = recorder.listSessions()
            assertEquals(1, sessions.size)
            val detail = recorder.readSession(sessions.first().id)!!
            assertFalse(detail.summary.active)
            assertEquals(listOf("你好"), detail.entries.map { it.chosenText })
        } finally {
            recorder.shutdownForTest()
        }
    }

    @Test
    fun recorderPersistsManualToggleOnlyInNoBackupDirUntilTurnedOff() = runBlocking {
        val dir = temporary.newFolder()
        val first = ShortSessionCaptureRecorder(
            context = RuntimeEnvironment.getApplication(),
            directory = dir,
            wallClock = { 10_000L },
        )
        first.start()
        first.shutdownForTest()

        // Manual toggle remains active on reopen until explicitly stopped or cleared.
        val reopened = ShortSessionCaptureRecorder(
            context = RuntimeEnvironment.getApplication(),
            directory = dir,
            wallClock = { 20_000L },
        )
        try {
            while (!reopened.state.value.loaded) delay(10L)
            assertTrue(reopened.state.value.active)
            reopened.clearAll()
            assertFalse(reopened.state.value.active)
        } finally {
            reopened.shutdownForTest()
        }

        val afterClear = ShortSessionCaptureRecorder(
            context = RuntimeEnvironment.getApplication(),
            directory = dir,
            wallClock = { 30_000L },
        )
        try {
            while (!afterClear.state.value.loaded) delay(10L)
            assertFalse(afterClear.state.value.active)
            assertNull(afterClear.activeTokenOrNull())
        } finally {
            afterClear.shutdownForTest()
        }
    }
}
