/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant
import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8

internal class SseLineReader(private val source: BufferedSource, private val capture: okio.Buffer? = null) {
        companion object {
            private const val RESPONSE_BYTES = 2 * 1024 * 1024
            private val SSE_LINE_ENDINGS = "\r\n".encodeUtf8()
        }
        private fun record(count: Long) {
            val output = capture ?: return
            require(output.size + count <= RESPONSE_BYTES) { "Response is too large" }
            source.buffer.copyTo(output, 0L, count)
        }

        private var firstLine = true
        private var skipLf = false

        fun readLine(): String? {
            if (firstLine) {
                firstLine = false
                // Read only as much of the BOM prefix as matches. In particular, a stream
                // beginning with CR must not wait for three bytes before handling that line.
                if (source.request(1L) && source.buffer[0L] == 0xef.toByte() &&
                    source.request(2L) && source.buffer[1L] == 0xbb.toByte() &&
                    source.request(3L) && source.buffer[2L] == 0xbf.toByte()) {
                    record(3L)
                    source.skip(3L)
                }
            }
            if (skipLf) {
                skipLf = false
                if (source.request(1L) && source.buffer[0L] == '\n'.code.toByte()) {
                    record(1L)
                    source.skip(1L)
                }
            }
            val limit = RESPONSE_BYTES.toLong()
            var searchedBytes = 0L
            while (true) {
                val newline = source.buffer.indexOfElement(SSE_LINE_ENDINGS, searchedBytes)
                if (newline >= 0L) {
                    require(newline <= limit) { "Stream line is too long" }
                    record(newline + 1L)
                    val line = source.readUtf8(newline)
                    // Return a CR-terminated line immediately; consume its optional LF on
                    // the next read, even when the pair spans response buffers.
                    skipLf = source.readByte() == '\r'.code.toByte()
                    if (skipLf && source.buffer.size > 0 && source.buffer[0L] == '\n'.code.toByte()) {
                        record(1L)
                        source.skip(1L)
                        skipLf = false
                    }
                    return line
                }
                val bufferedBytes = source.buffer.size
                require(bufferedBytes + (capture?.size ?: 0L) <= limit) { "Stream line is too long" }
                if (!source.request(bufferedBytes + 1L)) {
                    record(bufferedBytes)
                    return if (bufferedBytes == 0L) null else source.readUtf8()
                }
                // request() fills a segment at a time. Do not rescan the previous segments
                // or wait for an entire size budget before looking for a newly received CR.
                searchedBytes = bufferedBytes
            }
        }
    }

