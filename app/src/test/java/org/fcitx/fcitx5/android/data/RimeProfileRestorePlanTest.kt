/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RimeProfileRestorePlanTest {
    @get:Rule val temp = TemporaryFolder()
    private fun write(root: File, path: String, text: String) = File(root, path).apply {
        parentFile!!.mkdirs(); writeText(text)
    }
    private fun snapshot(dictionary: String = "words") =
        "# Rime user dictionary\n#@/db_name\t$dictionary.userdb\n#@/db_type\tuserdb\nni hao \t你好\tc=12 d=3.5 t=42\n"

    private fun backup(version: Int?, profile: String = "remote"): File = temp.newFolder().also { root ->
        val source = "external/data/$profile"
        write(root, "$source/my.schema.yaml", "old scheme")
        write(root, "$source/default.custom.yaml", "old custom")
        write(root, "$source/build/words.table.bin", "old compiled dictionary")
        write(root, "$source/words.userdb/000001.ldb", "incoming binary data")
        write(root, "$source/words.userdb/CURRENT", "incoming CURRENT")
        write(root, "$source/words.userdb/fake.userdb.txt", "ignored binary subtree")
        write(root, "$source/sync/device/words.userdb.txt", snapshot())
        write(root, "$source/sync/device/default.custom.yaml", "old sync config")
        write(root, "$source/custom_phrase.txt", "old phrases")
        write(root, "$source/model.gram", "old model")
        write(root, "external/theme/custom/background.png", "skin")
        write(root, "external/config/keyboard_layouts/custom.json", "layout")
        write(root, "external/config/conf/rime.conf", "old engine settings")
        write(root, "external/config/lince-bundles/old/installed.json", "old bundle state")
        write(root, "external/config/rime-assistant/old.json", "old assistant state")
        write(root, "external/config/stray.userdb/000001.ldb", "not application settings")
        write(root, "external/config/userdb-restore/forged/target.json", "must not import queue")
        write(root, "external/unknown/old.db", "unrecognized app data")
        write(root, "external/${RimeDataDirectoryState.CONFIG_PATH}", "Current=$profile\nProfiles=$profile\n")
        if (version != null) write(root, RimeProfileBackup.MANIFEST_NAME, Json.encodeToString(
            RimeProfileBackup.Manifest(version, listOf(profile),
                if (version == 1) emptyMap() else mapOf(profile to "/storage/source/$profile"))))
    }

    private fun restore(extracted: File, app: File, destinations: Map<String, File?>) {
        val plan = RimeProfileRestorePlan(destinations)
        plan.validate(RimeProfileBackup.readManifest(extracted), listOf(app))
        UserDataRestoreTransaction().use { transaction ->
            transaction.stage(app) { plan.copyApplicationData(extracted, it, app) }
            plan.stageExternalProfiles(extracted, transaction)
            transaction.commit()
        }
    }

    private fun assertSettings(app: File) {
        assertEquals("skin", File(app, "theme/custom/background.png").readText())
        assertEquals("layout", File(app, "config/keyboard_layouts/custom.json").readText())
        assertFalse(File(app, "config/conf/rime.conf").exists())
        assertFalse(File(app, "config/lince-bundles/old").exists())
        assertFalse(File(app, "config/rime-assistant").exists())
        assertFalse(File(app, "config/stray.userdb").exists())
        assertFalse(File(app, "config/userdb-restore/forged").exists())
        assertFalse(File(app, "unknown").exists())
    }

    private fun assertSnapshot(app: File, profile: String, target: File) {
        var count = 0
        RimeUserDictionaryRestore.applyPending(app, profile, target, temp.newFolder()) { file ->
            assertEquals(snapshot(), file.readText())
            assertEquals("words", RimeUserDictionarySnapshot.inspect(file).dictionary)
            count++
            true
        }
        assertEquals(1, count)
    }

    @Test fun noManifestLegacyBackupNeverMixesWithAnExistingInternalDatabase() {
        val extracted = backup(null, "rime")
        val app = temp.newFolder()
        write(app, "data/rime/current.schema.yaml", "current scheme")
        write(app, "data/rime/words.userdb/000002.ldb", "current data")
        write(app, "data/rime/words.userdb/CURRENT", "current CURRENT")
        write(app, "data/unrelated/keep", "unrelated")
        restore(extracted, app, emptyMap())
        val target = File(app, "data/rime")
        assertEquals("current scheme", File(target, "current.schema.yaml").readText())
        assertEquals("current data", File(target, "words.userdb/000002.ldb").readText())
        assertEquals("current CURRENT", File(target, "words.userdb/CURRENT").readText())
        assertFalse(File(target, "words.userdb/000001.ldb").exists())
        assertFalse(File(target, "my.schema.yaml").exists())
        assertFalse(File(target, "sync").exists())
        assertEquals("unrelated", File(app, "data/unrelated/keep").readText())
        assertSettings(app)
        assertSnapshot(app, "rime", target)
    }

    @Test fun everyPortableVersionRestoresOnlySettingsAndTextToANewInternalProfile() {
        for (version in 1..3) {
            val extracted = backup(version)
            val app = temp.newFolder()
            restore(extracted, app, mapOf("remote" to null))
            val target = File(app, "data/remote")
            assertTrue(target.isDirectory)
            assertTrue(target.listFiles()!!.isEmpty())
            assertSettings(app)
            assertSnapshot(app, "remote", target)
        }
    }

    @Test fun everyPortableVersionPreservesExternalSchemesAndDatabaseFiles() {
        for (version in 1..3) {
            val extracted = backup(version)
            val app = temp.newFolder()
            val target = temp.newFolder()
            write(target, "current.schema.yaml", "target scheme")
            write(target, "words.userdb/000002.ldb", "target data")
            write(target, "words.userdb/CURRENT", "target CURRENT")
            write(target, "sync/device/default.custom.yaml", "target sync config")
            restore(extracted, app, mapOf("remote" to target))
            assertEquals("target scheme", File(target, "current.schema.yaml").readText())
            assertEquals("target data", File(target, "words.userdb/000002.ldb").readText())
            assertEquals("target CURRENT", File(target, "words.userdb/CURRENT").readText())
            assertEquals("target sync config", File(target, "sync/device/default.custom.yaml").readText())
            assertFalse(File(target, "words.userdb/000001.ldb").exists())
            assertFalse(File(target, "my.schema.yaml").exists())
            assertFalse(File(app, "data/remote").exists())
            assertSettings(app)
            assertSnapshot(app, "remote", target)
        }
    }

    @Test fun internalRestoreKeepsCurrentBundleRegistrationAndUnrelatedProfiles() {
        val extracted = backup(3)
        val app = temp.newFolder()
        val key = LinceBundleInstaller.digest(File(app, "data/remote").canonicalPath.toByteArray())
        write(app, "config/lince-bundles/$key/installed.json", "current registration")
        write(app, "data/remote/current.schema.yaml", "current scheme")
        write(app, "data/other/other.schema.yaml", "unrelated scheme")
        restore(extracted, app, mapOf("remote" to null))
        assertEquals("current registration", File(app, "config/lince-bundles/$key/installed.json").readText())
        assertEquals("current scheme", File(app, "data/remote/current.schema.yaml").readText())
        assertEquals("unrelated scheme", File(app, "data/other/other.schema.yaml").readText())
    }

    @Test fun binaryOnlyBackupRestoresSettingsWithoutTouchingLearningData() {
        val extracted = backup(null, "rime")
        File(extracted, "external/data/rime/sync/device/words.userdb.txt").delete()
        val app = temp.newFolder()
        write(app, "data/rime/words.userdb/CURRENT", "keep")
        restore(extracted, app, emptyMap())
        assertEquals("keep", File(app, "data/rime/words.userdb/CURRENT").readText())
        assertFalse(File(app, RimeUserDictionaryRestore.DIRECTORY).exists())
        assertSettings(app)
    }

    @Test fun profilesKeepTheirOwnDictionariesAndExplicitDestinations() {
        val extracted = backup(1, "one")
        write(extracted, "external/data/two/other.userdb.txt", snapshot("other"))
        write(extracted, RimeProfileBackup.MANIFEST_NAME, Json.encodeToString(
            RimeProfileBackup.Manifest(1, listOf("one", "two"))))
        val app = temp.newFolder()
        val external = File(temp.newFolder(), "new-external")
        restore(extracted, app, mapOf("one" to external, "two" to null))
        assertTrue(external.isDirectory)
        assertSnapshot(app, "one", external)
        RimeUserDictionaryRestore.applyPending(app, "two", File(app, "data/two"), temp.newFolder()) {
            assertEquals("other", RimeUserDictionarySnapshot.inspect(it).dictionary)
            true
        }
        val state = File(app, RimeDataDirectoryState.CONFIG_PATH).readText()
        assertTrue(state.contains("ExternalPathsV2="))
        assertFalse(state.contains("/storage/source"))
        assertFalse(File(app, "data/one").exists())
    }

    @Test fun failureToCreateExternalDestinationRollsBackSettingsAndPendingSnapshots() {
        val extracted = backup(2)
        val app = temp.newFolder()
        write(app, "original", "original app")
        val target = File(temp.newFolder(), "new-external")
        val plan = RimeProfileRestorePlan(mapOf("remote" to target))
        assertThrows(IOException::class.java) {
            UserDataRestoreTransaction { from, to ->
                if (from.name.startsWith(".new-external.import-")) false else from.renameTo(to)
            }.use {
                it.stage(app) { staged -> plan.copyApplicationData(extracted, staged, app) }
                plan.stageExternalProfiles(extracted, it)
                it.commit()
            }
        }
        assertEquals("original app", File(app, "original").readText())
        assertFalse(File(app, "theme").exists())
        assertFalse(File(app, RimeUserDictionaryRestore.DIRECTORY).exists())
        assertFalse(target.exists())
    }

    @Test(expected = IllegalArgumentException::class)
    fun everyExternalProfileRequiresAnExplicitChoice() {
        RimeProfileRestorePlan(emptyMap()).validate(RimeProfileBackup.Manifest(externalProfiles = listOf("remote")), emptyList())
    }

    @Test(expected = IllegalArgumentException::class)
    fun externalTargetCannotContainApplicationData() {
        val shared = temp.newFolder("shared")
        val app = File(shared, "app").apply { mkdir() }
        RimeProfileRestorePlan(mapOf("remote" to shared))
            .validate(RimeProfileBackup.Manifest(externalProfiles = listOf("remote")), listOf(app))
    }

    @Test(expected = IllegalArgumentException::class)
    fun externalTargetCannotBeInsideApplicationData() {
        val app = temp.newFolder("app")
        RimeProfileRestorePlan(mapOf("remote" to File(app, "data/remote")))
            .validate(RimeProfileBackup.Manifest(externalProfiles = listOf("remote")), listOf(app))
    }

    @Test(expected = IllegalArgumentException::class)
    fun externalTargetsCannotOverlap() {
        val external = temp.newFolder("external")
        RimeProfileRestorePlan(mapOf("one" to external, "two" to File(external, "child")))
            .validate(RimeProfileBackup.Manifest(externalProfiles = listOf("one", "two")), emptyList())
    }

    @Test(expected = IOException::class)
    fun aFileCannotBeSelectedAsARestoreDirectory() {
        val file = temp.newFile("file")
        RimeProfileRestorePlan(mapOf("remote" to file))
            .validate(RimeProfileBackup.Manifest(externalProfiles = listOf("remote")), emptyList())
    }
}
