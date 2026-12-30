/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.clipboardsync.network

import android.app.Application
import android.content.Context
import kotlinx.coroutines.runBlocking
import okhttp3.Credentials
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.fcitx.fcitx5.android.clipboardsync.SyncServerPreferences
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class SyncClipboardProtocolTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun current(text: String) = """{"type":"Text","hash":"fixture","text":"$text","hasData":false,"dataName":null,"size":5,"syncedAt":"2026-12-30T00:00:00Z"}"""
    private fun request(server: MockWebServer) = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))

    @Test fun migratedCredentialsAuthenticateBothHistoryAndCurrentRequestsUnderTheConfiguredPath() = runBlocking {
        val prefs = context.getSharedPreferences("protocol-fixture", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("server_profile_type", "syncclipboard")
            .putString("username", "fixture-user").putString("password", "fixture-password").commit()
        SyncServerPreferences.migrate(prefs)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("[]"))
            server.enqueue(MockResponse().setBody(current("hello")))
            val result = SyncClient.fetchClipboard(context, server.url("/prefix/").toString(),
                SyncServerPreferences.username(prefs),
                SyncServerPreferences.password(prefs))
            assertEquals("hello", result.items.single().text)
            assertEquals("", result.items.single().dataName)
            val history = request(server)
            val current = request(server)
            assertEquals("POST", history.method)
            assertEquals("/prefix/api/history/query", history.path)
            assertEquals("page=1", history.body.readUtf8())
            assertEquals("/prefix/SyncClipboard.json", current.path)
            for (sent in listOf(history, current)) {
                assertEquals(Credentials.basic("fixture-user", "fixture-password"), sent.getHeader("Authorization"))
            }
        }
    }

    @Test fun webDavWithoutHistoryApiFallsBackToCurrentJsonAndHonorsNotModified() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(405))
            server.enqueue(MockResponse().setBody(current("first")).setHeader("ETag", "\"one\""))
            val address = server.url("/dav/SyncClipboard.json").toString()
            val first = SyncClient.fetchClipboard(context, address, "user", "pass")
            assertEquals("first", first.items.single().text)
            assertEquals("etag:\"one\"", first.revision)
            request(server); request(server)
            server.enqueue(MockResponse().setResponseCode(404))
            server.enqueue(MockResponse().setResponseCode(304))
            val second = SyncClient.fetchClipboard(context, address, "user", "pass",
                lastRevision = first.revision)
            assertTrue(second.items.isEmpty())
            assertEquals(first.revision, second.revision)
            request(server)
            assertEquals("\"one\"", request(server).getHeader("If-None-Match"))
        }
    }

    @Test fun unchangedHistoryStillReconcilesAnOlderItemSelectedAsCurrentClipboard() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""[{"hash":"fixture","text":"first","type":"Text","lastModified":"2026-12-30T00:00:00Z"}]"""))
            server.enqueue(MockResponse().setBody(current("first")))
            val address = server.url("/").toString()
            val first = SyncClient.fetchClipboard(context, address, "user", "pass")
            assertTrue(first.revision!!.startsWith("synchistory:"))
            server.enqueue(MockResponse().setBody("[]"))
            server.enqueue(MockResponse().setBody(current("older")))
            val next = SyncClient.fetchClipboard(context, address, "user", "pass",
                lastRevision = first.revision)
            assertEquals("older", next.items.single().text)
            assertEquals(first.revision, next.revision)
        }
    }
}
