/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.fcitx.fcitx5.android.testing.FilesystemFixtures
import java.io.File

class RimeUserDictionaryRestoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun write(root: File, path: String, text: String) = File(root, path).apply {
        parentFile!!.mkdirs(); writeText(text)
    }
    private fun snapshot(name: String = "words", entries: Boolean = true) =
        "# Rime user dictionary\n#@/db_name\t$name.userdb\n#@/db_type\tuserdb\n" +
            if (entries) "ni hao \t你好\tc=12 d=3.5 t=42\n" else ""

    private fun stage(root: File, app: File) =
        RimeUserDictionaryRestore.stage(root, app, app, emptyMap())

    @Test fun invalidSnapshotFailsBeforeAnyLiveDataIsReplaced() {
        val root = temporary.newFolder()
        write(root, "external/data/rime/bad.userdb.txt", snapshot("../outside"))
        val app = temporary.newFolder()
        write(app, "data/rime/words.userdb/CURRENT", "current")
        assertThrows(IllegalArgumentException::class.java) { RimeUserDictionaryRestore.validateBackup(root) }
        assertThrows(IllegalArgumentException::class.java) {
            UserDataRestoreTransaction().use { transaction ->
                transaction.stage(app) { RimeUserDictionaryRestore.stage(root, it, app, emptyMap()) }
                transaction.commit()
            }
        }
        assertEquals("current", File(app, "data/rime/words.userdb/CURRENT").readText())
        assertFalse(File(app, RimeUserDictionaryRestore.DIRECTORY).exists())
    }

    @Test fun validatesAllPendingSnapshotsBeforeCallingNative() {
        val root = temporary.newFolder()
        write(root, "external/data/rime/a.userdb.txt", snapshot())
        write(root, "external/data/rime/b.userdb.txt", snapshot("other"))
        val app = temporary.newFolder()
        stage(root, app)
        File(app, RimeUserDictionaryRestore.DIRECTORY).walkTopDown().single { it.name == "1.userdb.txt" }.writeText("invalid")
        assertThrows(IllegalArgumentException::class.java) {
            RimeUserDictionaryRestore.applyPending(app, "rime", File(app, "data/rime"), temporary.newFolder()) {
                fail("No snapshot should be merged before the whole batch is checked"); false
            }
        }
    }

    @Test fun consumesOnlySuccessfulMergesAndCleansPrivateCopiesEvenOnFailure() {
        val root = temporary.newFolder()
        write(root, "external/data/rime/sync/one/words.userdb.txt", snapshot())
        write(root, "external/data/rime/sync/two/words.userdb.txt", snapshot())
        val app = temporary.newFolder()
        val cache = temporary.newFolder()
        val target = File(app, "data/rime")
        stage(root, app)
        var count = 0
        assertThrows(IllegalStateException::class.java) {
            RimeUserDictionaryRestore.applyPending(app, "rime", target, cache) { file ->
                assertEquals(file.canonicalFile, RimeUserDictionarySnapshot.cachedFile(cache, file.path))
                assertEquals(snapshot(), file.readText())
                ++count == 1
            }
        }
        assertEquals(2, count)
        assertTrue(File(cache, RimeUserDictionarySnapshot.DIRECTORY).listFiles()!!.isEmpty())
        count = 0
        RimeUserDictionaryRestore.applyPending(app, "rime", target, cache) { count++; true }
        assertEquals(1, count)
        RimeUserDictionaryRestore.applyPending(app, "rime", target, cache) { fail("Already consumed"); false }
        assertTrue(File(cache, RimeUserDictionarySnapshot.DIRECTORY).listFiles()!!.isEmpty())
    }

    @Test fun changedProfileOrRealPathCannotReceiveAnotherProfilesSnapshots() {
        val root = temporary.newFolder()
        write(root, "external/data/rime/words.userdb.txt", snapshot())
        val app = temporary.newFolder()
        val target = File(app, "data/rime")
        stage(root, app)
        assertThrows(IllegalArgumentException::class.java) {
            RimeUserDictionaryRestore.applyPending(app, "other", target, temporary.newFolder()) { fail("Wrong profile"); false }
        }
        RimeUserDictionaryRestore.applyPending(app, "rime", temporary.newFolder(), temporary.newFolder()) {
            fail("Wrong path"); false
        }
        var merged = false
        RimeUserDictionaryRestore.applyPending(app, "rime", target, temporary.newFolder()) { merged = true; true }
        assertTrue(merged)
    }

    @Test fun emptySyncSnapshotIsAValidNoOpAndDoesNotOpenNative() {
        val root = temporary.newFolder()
        write(root, "external/data/rime/empty.userdb.txt", snapshot(entries = false))
        RimeUserDictionaryRestore.validateBackup(root)
        val app = temporary.newFolder()
        stage(root, app)
        RimeUserDictionaryRestore.applyPending(app, "rime", File(app, "data/rime"), temporary.newFolder()) {
            fail("Empty snapshot does not need native merge"); false
        }
        assertTrue(File(app, RimeUserDictionaryRestore.DIRECTORY).listFiles()!!.isEmpty())
    }

    @Test fun binaryDatabaseAndBuildSubtreesCannotSupplySnapshots() {
        val root = temporary.newFolder()
        write(root, "external/data/rime/words.userdb/invalid.userdb.txt", "binary subtree")
        write(root, "external/data/rime/build/invalid.userdb.txt", "compiled subtree")
        RimeUserDictionaryRestore.validateBackup(root)
        val app = temporary.newFolder()
        stage(root, app)
        assertFalse(File(app, RimeUserDictionaryRestore.DIRECTORY).exists())
        assertTrue(File(app, "data/rime").listFiles()!!.isEmpty())
    }

    @Test fun trustedExtractionParentMayUseAPlatformAlias() {
        val root = temporary.newFolder()
        write(root, "external/data/rime/words.userdb.txt", snapshot())
        val alias = File(temporary.root, "cache-alias")
        FilesystemFixtures.symbolicLink(alias.toPath(), root.toPath())
        RimeUserDictionaryRestore.validateBackup(alias)
        val app = temporary.newFolder()
        stage(alias, app)
        var calls = 0
        RimeUserDictionaryRestore.applyPending(app, "rime", File(app, "data/rime"), temporary.newFolder()) {
            calls++; true
        }
        assertEquals(1, calls)
    }

    @Test fun archiveDataRootCannotRedirectOutsideTheExtractionDirectory() {
        val root = temporary.newFolder()
        val outside = temporary.newFolder()
        write(outside, "rime/words.userdb.txt", snapshot())
        File(root, "external").mkdir()
        FilesystemFixtures.symbolicLink(File(root, "external/data").toPath(), outside.toPath())
        assertThrows(IllegalArgumentException::class.java) { RimeUserDictionaryRestore.validateBackup(root) }
        assertEquals(snapshot(), File(outside, "rime/words.userdb.txt").readText())
    }
}
