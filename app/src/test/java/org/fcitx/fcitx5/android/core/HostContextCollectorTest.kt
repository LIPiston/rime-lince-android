/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostContextCollectorTest {
    private val connection = Any()

    private fun capture(
        collector: HostContextCollector,
        before: String? = "你好，世界",
        protectedEditor: Boolean = false,
        start: Int = 8,
        end: Int = start,
        inputSession: Long = 7,
        editorSession: Int = 3,
        connection: Any = this.connection,
    ): HostContextSnapshot? = collector.capture(
        inputSession = inputSession,
        editorSession = editorSession,
        connection = connection,
        cursorStart = start,
        cursorEnd = end,
        protectedEditor = protectedEditor,
        directBoot = false,
    ) { before }

    @Test fun `keeps the final sixteen Han code points and stops at punctuation or Latin`() {
        val long = "甲乙丙丁戊己庚辛壬癸甲乙丙丁戊己庚辛壬癸"
        assertEquals("戊己庚辛壬癸甲乙丙丁戊己庚辛壬癸",
            HostContextCollector.trailingHanContext(long))
        assertEquals("世界", HostContextCollector.trailingHanContext("你好,abc世界"))
        assertEquals("", HostContextCollector.trailingHanContext("你好 "))
        assertEquals("", HostContextCollector.trailingHanContext("你好。"))
    }

    @Test fun `reads once and resets when the composition ends`() {
        val collector = HostContextCollector()
        var reads = 0
        val first = collector.capture(7, 3, connection, 8, 8, false, false) {
            reads++
            "你好世界"
        }
        assertEquals("你好世界", first?.text)
        assertNull(collector.capture(7, 3, connection, 8, 8, false, false) {
            reads++
            "错误"
        })
        assertEquals(1, reads)
        collector.onComposingStateChanged(true)
        collector.onComposingStateChanged(false)
        assertEquals("错误", collector.capture(7, 3, connection, 8, 8, false, false) {
            reads++
            "错误"
        }?.text)
        assertEquals(2, reads)
    }

    @Test fun `connection cursor and editor changes invalidate the snapshot`() {
        val collector = HostContextCollector()
        val otherConnection = Any()
        assertEquals("甲", capture(collector, "甲")?.text)
        assertEquals("乙", capture(collector, "乙", start = 9)?.text)
        assertEquals("", capture(collector, "选区", start = 9, end = 10)?.text)
        assertEquals("丙", capture(collector, "丙", connection = otherConnection)?.text)
        assertEquals("丁", capture(collector, "丁", editorSession = 4)?.text)
        assertEquals("戊", capture(collector, "戊", inputSession = 8)?.text)
    }

    @Test fun `privacy and failed reads never call the editor or retain text`() {
        val collector = HostContextCollector()
        var reads = 0
        val protected = collector.capture(7, 3, connection, 8, 8, true, false) {
            reads++
            "秘密"
        }
        assertEquals("", protected?.text)
        collector.resetComposition()
        val directBoot = collector.capture(7, 3, connection, 8, 8, false, true) {
            reads++
            "秘密"
        }
        assertEquals("", directBoot?.text)
        collector.resetComposition()
        val failed = collector.capture(7, 3, connection, 8, 8, false, false) {
            reads++
            throw IllegalStateException("editor unavailable")
        }
        assertEquals("", failed?.text)
        assertEquals(1, reads)
        assertTrue(collector.captured)
    }

    @Test fun `selection is excluded without reading`() {
        val collector = HostContextCollector()
        var reads = 0
        val selected = collector.capture(7, 3, connection, 8, 9, false, false) {
            reads++
            "不应读取"
        }
        assertEquals("", selected?.text)
        assertEquals(0, reads)
    }

    @Test fun `excluding a captured composition returns an invalidation and blocks recapture`() {
        val collector = HostContextCollector()
        assertEquals("前文", capture(collector, "前文")?.text)
        val invalidated = collector.excludeCurrentComposition()
        assertEquals("", invalidated?.text)
        var reads = 0
        assertNull(collector.capture(7, 3, connection, 8, 8, false, false) {
            reads++
            "不应读取"
        })
        assertEquals(0, reads)
    }

    @Test fun `privacy permission revision invalidates an active composition`() {
        val collector = HostContextCollector()
        val first = collector.capture(7, 3, connection, 8, 8, false, false, 10) { "前文" }
        assertEquals("前文", first?.text)
        assertFalse(collector.matchesEditor(7, 3, connection, 11))
        val changed = collector.excludeCurrentComposition()
        assertEquals("", changed?.text)
        assertNull(collector.capture(7, 3, connection, 8, 8, false, false, 11) { "不应读取" })
    }

    @Test fun `negative selection cursor returns null without throwing or reading editor`() {
        val collector = HostContextCollector()
        var reads = 0
        assertNull(collector.capture(7, 3, connection, -1, 0, false, false) {
            reads++
            "不应读取"
        })
        assertNull(collector.capture(7, 3, connection, 0, -1, false, false) {
            reads++
            "不应读取"
        })
        assertNull(collector.capture(7, 3, connection, -1, -1, false, false) {
            reads++
            "不应读取"
        })
        assertEquals(0, reads)
        assertFalse(collector.captured)
        // A later valid cursor still captures normally.
        assertEquals("有效", capture(collector, "有效", start = 2, end = 2)?.text)
    }
}
