/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

class RimeUserDictionarySnapshotTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun snapshot(name: String = "lince.userdb", rows: String = "ni hao \t你好\tc=12 d=3.5 t=42\n") =
        "# Rime user dictionary\n#@/db_name\t$name\n#@/db_type\tuserdb\n#@/tick\t42\n$rows"
    private fun prepare(text: String) = RimeUserDictionarySnapshot.prepare(text.byteInputStream(), temporary.root)
    private fun rejected(text: String) {
        assertThrows(IllegalArgumentException::class.java) { prepare(text) }
        assertEquals(0, File(temporary.root, RimeUserDictionarySnapshot.DIRECTORY).listFiles()!!.size)
    }

    @Test fun readsDictionaryFromMetadataAndKeepsSnapshotBytes() {
        val text = snapshot(rows = "ni hao \t你好\tc=12 d=3.5 t=42\n# no comment\n# hao \t#号\tc=-1 d=0 t=41\n")
        val prepared = prepare(text)
        assertEquals(RimeUserDictionarySnapshot.Info("lince", 2), prepared.info)
        assertEquals(text, prepared.file.readText())
        assertEquals(prepared.file.canonicalFile,
            RimeUserDictionarySnapshot.cachedFile(temporary.root, prepared.file.absolutePath))
    }

    @Test fun acceptsCrLfAndAnUnterminatedLastLine() {
        val prepared = prepare(snapshot(name = "lince_stats.userdb.txt").trimEnd().replace("\n", "\r\n"))
        assertEquals("lince_stats", prepared.info.dictionary)
        assertEquals(1, prepared.info.entries)
    }

    @Test fun rejectsPathsAndReservedTemporaryDatabase() {
        for (name in listOf("../outside.userdb", "/tmp/outside.userdb", "a/b.userdb", "a\\b.userdb", ".temp.userdb", "C:db.userdb", ".userdb", " lince.userdb", "lince.userdb\u00a0")) {
            rejected(snapshot(name))
        }
    }

    @Test fun rejectsWrongFormatsEmptyDataDuplicateMetadataAndInvalidRows() {
        for (text in listOf("", "词条\tci tiao\t10\n", snapshot(rows = ""),
            snapshot().replace("\tuserdb", "\ttabledb"),
            snapshot() + "#@/db_name\tother.userdb\n", snapshot(rows = "invalid\n"),
            snapshot(rows = "ni\t你\tc=oops\n"), snapshot(rows = "ni\t你\td=NaN\n"),
            snapshot().replace("# Rime user dictionary", "# Rime user dictionary export"),
            snapshot(rows = "n".repeat(65537) + "\t你\tc=1\n"))) rejected(text)
    }

    @Test fun cleansUpOnBadUtf8AndCancelledCopy() {
        assertThrows(java.nio.charset.CharacterCodingException::class.java) {
            RimeUserDictionarySnapshot.prepare(ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28)), temporary.root)
        }
        assertThrows(InterruptedException::class.java) {
            RimeUserDictionarySnapshot.prepare(snapshot().byteInputStream(), temporary.root) { throw InterruptedException() }
        }
        assertEquals(0, File(temporary.root, RimeUserDictionarySnapshot.DIRECTORY).listFiles()!!.size)
    }

    @Test fun rejectsOversizedInputAndFilesOutsidePrivateStaging() {
        val input = object : InputStream() {
            override fun read() = 65
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                buffer.fill(65, offset, offset + length)
                return length
            }
        }
        assertThrows(IllegalArgumentException::class.java) { RimeUserDictionarySnapshot.prepare(input, temporary.root) }
        assertEquals(0, File(temporary.root, RimeUserDictionarySnapshot.DIRECTORY).listFiles()!!.size)
        val outside = temporary.newFile("outside.userdb.txt").apply { writeText(snapshot()) }
        assertThrows(IllegalArgumentException::class.java) {
            RimeUserDictionarySnapshot.cachedFile(temporary.root, outside.absolutePath)
        }
    }
}
