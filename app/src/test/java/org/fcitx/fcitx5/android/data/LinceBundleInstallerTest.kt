/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import android.app.Application
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.testing.FilesystemFixtures
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class LinceBundleInstallerTest {
    @get:Rule val temp = TemporaryFolder()
    private val json = Json { encodeDefaults = true }
    private fun put(root: File, path: String, content: String) = File(root, path).apply {
        parentFile!!.mkdirs(); writeText(content)
    }
    private fun metadata(user: File, meta: File) = File(meta, LinceBundleInstaller.digest(user.canonicalPath.toByteArray()))
    private fun bundle(user: File, meta: File, epoch: Int, data: Map<String, String>,
                       seeds: Set<String> = emptySet(), corrupt: String? = null, space: Long = Long.MAX_VALUE,
                       notice: String = "", version: String = "", progress: (DeploymentStage) -> Unit = {}): LinceBundleInstaller {
        val manifest = LinceBundleInstaller.Manifest(1, 1, epoch,
            LinceBundleInstaller.digest((epoch.toString() + data.toString() + notice).toByteArray()), "lince", listOf("lince"),
            data.map { (path, content) -> LinceBundleInstaller.Resource(path,
                LinceBundleInstaller.digest(content.toByteArray()), content.toByteArray().size.toLong(),
                if (path in seeds) "seed" else "managed") })
        return LinceBundleInstaller(user, meta, { space }, appVersion = version, progress = progress) { path ->
            (if (path == "manifest.json") json.encodeToString(manifest)
             else if (path == "data/$corrupt") "corrupt" else data.getValue(path.removePrefix("data/"))).byteInputStream()
        }
    }
    private fun install(installer: LinceBundleInstaller) = installer.activate(true, {}, {}, { _, _ -> })
    private fun state(user: File, meta: File) = File(metadata(user, meta), "installed.json").readText()

    @Test fun onlyResourceChangesReportDeploymentAndRollbackNeverReportsSuccess() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val steps = mutableListOf<DeploymentStage>()
        fun deploy(version: String, corrupt: String? = null) = DeploymentProgress.track {
            install(bundle(user, meta, 1, mapOf("default.yaml" to "schema"), version = version,
                corrupt = corrupt, progress = { steps.add(it); DeploymentProgress.report(it) }))
        }
        assertTrue(deploy("1"))
        steps.clear()
        assertFalse(deploy("1"))
        assertTrue(steps.isEmpty())
        assertTrue(deploy("2"))
        assertEquals(listOf(DeploymentStage.PREPARE, DeploymentStage.APPLY, DeploymentStage.COMPILE,
            DeploymentStage.VERIFY), steps)
        assertEquals(DeploymentStage.DONE, DeploymentProgress.stage.value)
        assertFalse(deploy("3", "default.yaml"))
        assertEquals(DeploymentStage.RESTORE, steps.last())
        assertEquals(DeploymentStage.FAILED, DeploymentProgress.stage.value)
    }

    @Test fun firstInstallIsCompleteBeforeStartAndRepeatedActivationDoesNotDeployAgain() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val installer = bundle(user, meta, 1, mapOf("default.yaml" to "schema", "lua/mod.lua" to "code"))
        assertTrue(installer.activate(true, { changed ->
            assertTrue(changed); assertEquals("code", File(user, "lua/mod.lua").readText())
            assertFalse(File(metadata(user, meta), "installed.json").exists())
        }, { fail("no stop") }, { _, first -> assertTrue(first) }))
        val old = state(user, meta)
        assertFalse(installer.activate(true, { assertFalse(it) }, { fail("no stop") }, { _, first -> assertFalse(first) }))
        assertEquals(old, state(user, meta))
    }

    @Test fun existingForeignAndIneligibleProfilesNeverReadTheBundle() {
        for (eligible in listOf(false, true)) {
            val user = temp.newFolder(); val meta = temp.newFolder()
            if (eligible) put(user, "foreign.schema.yaml", "personal")
            val installer = LinceBundleInstaller(user, meta) { error("must not open bundle") }
            var started = false
            assertFalse(installer.activate(eligible, { assertFalse(it); started = true }, {}, { _, _ -> fail() }))
            assertTrue(started); assertTrue(meta.list().isNullOrEmpty())
        }
    }

    @Test fun upgradesReplaceAllSchemesButPreservePersonalDataAndSeeds() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val old = mapOf("default.yaml" to "v1", "lua/mod.lua" to "old code", "gone.txt" to "old",
            "deleted.txt" to "old", "custom_phrase.txt" to "seed", "lua/cold_word_drop/drop_words.lua" to "state")
        val seeds = setOf("custom_phrase.txt", "lua/cold_word_drop/drop_words.lua")
        install(bundle(user, meta, 1, old, seeds))
        put(user, "lua/mod.lua", "my code"); File(user, "deleted.txt").delete()
        put(user, "custom_phrase.txt", "my phrases"); put(user, "lua/cold_word_drop/drop_words.lua", "my hidden words")
        val personal = mapOf("lince.userdb/data" to "learning", "custom.gram" to "model",
            "lua/stats.db" to "stats", "sync/device/lince.userdb.txt" to "sync", "lince_stats.txt" to "statistics snapshot")
        put(user, "default.custom.yaml", "obsolete patch")
        put(user, "foreign.schema.yaml", "obsolete scheme")
        personal.forEach { (p, c) -> put(user, p, c) }
        assertTrue(install(bundle(user, meta, 2, old.minus("gone.txt").mapValues { it.value + "new" } + ("added.txt" to "added"), seeds)))
        assertEquals("v1new", File(user, "default.yaml").readText())
        assertEquals("old codenew", File(user, "lua/mod.lua").readText())
        assertEquals("my phrases", File(user, "custom_phrase.txt").readText())
        assertEquals("my hidden words", File(user, "lua/cold_word_drop/drop_words.lua").readText())
        assertFalse(File(user, "gone.txt").exists()); assertTrue(File(user, "deleted.txt").exists())
        assertFalse(File(user, "default.custom.yaml").exists())
        assertFalse(File(user, "foreign.schema.yaml").exists())
        personal.forEach { (p, c) -> assertEquals(c, File(user, p).readText()) }
        assertTrue(state(user, meta).contains("lua/mod.lua"))
    }

    @Test fun noticeOnlyUpgradeRequiresNewEpochAndReplacesSchemeEdits() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val data = mapOf("default.yaml" to "same", "deleted.txt" to "optional")
        install(bundle(user, meta, 3, data, notice = "old credits"))
        File(user, "deleted.txt").delete()
        put(user, "default.yaml", "personal edit")
        put(user, "lince.userdb/data", "learning")
        val before = state(user, meta)
        assertTrue(runCatching { install(bundle(user, meta, 3, data, notice = "fixed credits")) }.isFailure)
        assertEquals(before, state(user, meta))
        assertTrue(install(bundle(user, meta, 4, data, notice = "fixed credits")))
        assertEquals("same", File(user, "default.yaml").readText())
        assertEquals("learning", File(user, "lince.userdb/data").readText())
        assertTrue(File(user, "deleted.txt").exists())
        assertNotEquals(before, state(user, meta))
    }

    @Test fun retiringSogouHotwordsRemovesEvenModifiedOldSchemeData() {
        val path = "cn_dicts/hotwords.dict.yaml"
        for (edited in listOf(false, true)) {
            val user = temp.newFolder(); val meta = temp.newFolder()
            install(bundle(user, meta, 6, mapOf("lince.dict.yaml" to "import_tables:\n  - cn_dicts/hotwords\n",
                path to "old bundled hotwords")))
            if (edited) put(user, path, "personal dictionary edits")
            put(user, "lince.userdb/data", "learning")
            val replacement = "import_tables:\n  - cn_dicts/base\n"
            assertTrue(install(bundle(user, meta, 7, mapOf("lince.dict.yaml" to replacement))))
            assertEquals(replacement, File(user, "lince.dict.yaml").readText())
            assertFalse(File(user, path).exists())
            assertEquals("learning", File(user, "lince.userdb/data").readText())
        }
    }

    @Test fun eachUpgradeRestoresTheCompleteLatestScheme() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        install(bundle(user, meta, 1, mapOf("keep.txt" to "a", "deleted.txt" to "x")))
        File(user, "deleted.txt").delete()
        install(bundle(user, meta, 2, mapOf("keep.txt" to "b")))
        install(bundle(user, meta, 3, mapOf("keep.txt" to "c", "deleted.txt" to "new")))
        assertEquals("new", File(user, "deleted.txt").readText())
    }

    @Test fun newerBaselineUpgradesSnapshotWithoutLosingLearningAndStillRejectsDowngrades() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        install(bundle(user, meta, 9000001, mapOf("default.yaml" to "snapshot")))
        put(user, "lince.userdb/CURRENT", "learning")
        put(user, "custom_phrase.txt", "personal phrases")
        val next = bundle(user, meta, 11000000, mapOf("default.yaml" to "new baseline"))
        assertTrue(install(next))
        assertFalse(install(next))
        val saved = state(user, meta)
        for (epoch in listOf(11, 9000001, 11000000)) {
            assertTrue(runCatching {
                install(bundle(user, meta, epoch, mapOf("default.yaml" to "different resources")))
            }.isFailure)
            assertEquals(saved, state(user, meta))
            assertEquals("new baseline", File(user, "default.yaml").readText())
            assertEquals("learning", File(user, "lince.userdb/CURRENT").readText())
            assertEquals("personal phrases", File(user, "custom_phrase.txt").readText())
        }
    }

    @Test fun legacyRegistrationMigratesEvenWithTheSameResourceDigest() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val installer = bundle(user, meta, 4, mapOf("default.yaml" to "current"))
        install(installer)
        val registration = File(metadata(user, meta), "installed.json")
        registration.writeText(registration.readText().replace("\"replacementVersion\":1", "\"replacementVersion\":0"))
        put(user, "default.yaml", "old edited scheme")
        put(user, "obsolete.custom.yaml", "conflicting patch")
        put(user, "lince.userdb/CURRENT", "learning")
        assertTrue(install(installer))
        assertEquals("current", File(user, "default.yaml").readText())
        assertFalse(File(user, "obsolete.custom.yaml").exists())
        assertEquals("learning", File(user, "lince.userdb/CURRENT").readText())
        assertFalse(install(installer))
    }

    @Test fun appVersionChangeReplacesOldSchemeEvenWhenResourceDigestIsIdentical() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val data = mapOf("default.yaml" to "latest")
        install(bundle(user, meta, 4, data, version = "162:old"))
        put(user, "default.yaml", "edited scheme")
        put(user, "obsolete.custom.yaml", "conflicting patch")
        put(user, "sync/device/old.schema.yaml", "old synchronized scheme")
        put(user, "sync/device/lince.userdb.txt", "learning snapshot")
        assertTrue(install(bundle(user, meta, 4, data, version = "163:new")))
        assertEquals("latest", File(user, "default.yaml").readText())
        assertFalse(File(user, "obsolete.custom.yaml").exists())
        assertFalse(File(user, "sync/device/old.schema.yaml").exists())
        assertEquals("learning snapshot", File(user, "sync/device/lince.userdb.txt").readText())
        assertFalse(install(bundle(user, meta, 4, data, version = "163:new")))
    }

    @Test fun replacementRetainsOnlyDictionaryCachesWithCurrentSources() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val sources = mapOf("default.yaml" to "old", "lince.dict.yaml" to "dictionary",
            "cn_dicts/base.dict.yaml" to "pack")
        install(bundle(user, meta, 1, sources, version = "old"))
        put(user, "build/lince.table.bin", "table")
        put(user, "build/lince.reverse.bin", "reverse")
        put(user, "build/base.reverse.bin", "pack reverse")
        put(user, "build/lince.prism.bin", "old prism")
        put(user, "build/lince.schema.yaml", "old compiled schema")
        put(user, "build/retired.table.bin", "retired dictionary")
        val upgraded = bundle(user, meta, 2, sources + ("default.yaml" to "new"), version = "new")
        assertTrue(upgraded.activate(true, { changed ->
            assertTrue(changed)
            assertEquals("table", File(user, "build/lince.table.bin").readText())
            assertEquals("reverse", File(user, "build/lince.reverse.bin").readText())
            assertEquals("pack reverse", File(user, "build/base.reverse.bin").readText())
            assertFalse(File(user, "build/lince.prism.bin").exists())
            assertFalse(File(user, "build/lince.schema.yaml").exists())
            assertFalse(File(user, "build/retired.table.bin").exists())
        }, { fail("no stop") }, { _, _ -> }))
        assertEquals("table", File(user, "build/lince.table.bin").readText())
        assertEquals("new", File(user, "default.yaml").readText())
    }

    @Test fun appUpgradeKeepsModelEnabledPerSchemaAndDiscardsUnrelatedCustomSettings() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val source = "translator: {enable_correction: true}\n"
        val data = LinceInputSettings.schemas.keys.associate { "$it.schema.yaml" to source }
        install(bundle(user, meta, 4, data, version = "old"))
        val enabledSchemas = setOf("lince", "double_pinyin_flypy")
        LinceInputSettings.schemas.keys.forEach { schema ->
            val document = LinceInputSettings.Document(schema, source, "patch: {menu/page_size: 9}\n")
            put(user, "$schema.custom.yaml", if (schema in enabledSchemas) document.model(true)
                else "patch: {menu/page_size: 9}\n")
        }
        put(user, LinceInputSettings.MODEL_FILE, "downloaded model")
        val upgrade = bundle(user, meta, 4, data, version = "new")
        assertTrue(upgrade.activate(true, { changed ->
            assertTrue(changed)
            LinceInputSettings.schemas.keys.forEach { schema ->
                val custom = File(user, "$schema.custom.yaml").takeIf { it.exists() }?.readText() ?: "patch: {}\n"
                assertEquals(schema, schema in enabledSchemas,
                    LinceInputSettings.Document(schema, File(user, "$schema.schema.yaml").readText(), custom).modelEnabled())
                assertFalse(custom.contains("page_size"))
            }
        }, { fail("no stop") }, { _, _ -> }))
        assertEquals("downloaded model", File(user, LinceInputSettings.MODEL_FILE).readText())
        assertFalse(install(upgrade))
    }

    @Test fun resourceUpgradeKeepsModelAndDisablingRestoresNewSchemaDefaults() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val oldSource = "grammar: {collocation_penalty: -7}\ntranslator: {max_homophones: 12}\n"
        install(bundle(user, meta, 1, mapOf("lince.schema.yaml" to oldSource)))
        val original = LinceInputSettings.Document("lince", oldSource,
            "patch: {grammar/language: obsolete-language, grammar/collocation_penalty: -3}\n")
        val staleBaseline = original.captureModelBaseline()
        put(user, "lince.custom.yaml", original.model(true))
        val newSource = "grammar: {collocation_penalty: -9}\ntranslator: {max_homophones: 16}\n"
        assertTrue(install(bundle(user, meta, 2, mapOf("lince.schema.yaml" to newSource))))
        val upgraded = LinceInputSettings.Document("lince", newSource, File(user, "lince.custom.yaml").readText())
        assertTrue(upgraded.modelEnabled())
        val disabled = upgraded.model(false, staleBaseline)
        val yaml = WanxiangYaml()
        val effective = yaml.literalView(yaml.document(newSource), yaml.document(disabled))
        assertNull(yaml.get(effective, "grammar/language"))
        assertEquals("-9", yaml.text(yaml.get(effective, "grammar/collocation_penalty")!!))
        assertEquals("16", yaml.text(yaml.get(effective, "translator/max_homophones")!!))
        assertNull(yaml.get(effective, "grammar/collocation_max_length"))
        assertNull(yaml.get(effective, "translator/contextual_suggestions"))
        put(user, "lince.custom.yaml", disabled)
        assertTrue(install(bundle(user, meta, 3, mapOf("lince.schema.yaml" to newSource))))
        assertFalse(File(user, "lince.custom.yaml").exists())
    }

    @Test fun interruptedModelUpgradeRestoresOriginalCustomBeforeRetry() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val source = "translator: {enable_correction: true}\n"
        val data = mapOf("lince.schema.yaml" to source)
        install(bundle(user, meta, 1, data))
        val original = LinceInputSettings.Document("lince", source, "patch: {menu/page_size: 9}\n").model(true)
        put(user, "lince.custom.yaml", original)
        put(user, "build/lince.schema.yaml", "old cache")
        val oldState = state(user, meta)
        val upgrade = bundle(user, meta, 2, data)
        assertTrue(runCatching {
            upgrade.activate(true, { error("start failed") }, { error("stop failed") }, { _, _ -> })
        }.isFailure)
        assertTrue(File(user, "lince.custom.yaml").isFile)
        assertFalse(File(user, "lince.custom.yaml").readText().contains("page_size"))
        repeat(2) { upgrade.recover() }
        assertEquals(original, File(user, "lince.custom.yaml").readText())
        assertEquals("old cache", File(user, "build/lince.schema.yaml").readText())
        assertEquals(oldState, state(user, meta))
        assertTrue(install(upgrade))
        assertTrue(LinceInputSettings.Document("lince", source,
            File(user, "lince.custom.yaml").readText()).modelEnabled())
    }

    @Test fun restoredPersonalDataCanReceiveFreshBundledSchemes() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        put(user, "lince.userdb/CURRENT", "restored learning")
        put(user, "custom_phrase.txt", "restored phrases")
        assertTrue(install(bundle(user, meta, 1, mapOf("default.yaml" to "fresh", "custom_phrase.txt" to "seed"),
            seeds = setOf("custom_phrase.txt"))))
        assertEquals("fresh", File(user, "default.yaml").readText())
        assertEquals("restored phrases", File(user, "custom_phrase.txt").readText())
        assertEquals("restored learning", File(user, "lince.userdb/CURRENT").readText())
    }

    @Test fun failedInitialDeploymentRestoresPristineDirectoryAndCanRetry() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val installer = bundle(user, meta, 1, mapOf("default.yaml" to "new", "lua/sub/mod.lua" to "code"))
        var stopped = false
        assertTrue(runCatching { installer.activate(true, {
            put(user, "build/lince.schema.yaml", "bad cache"); put(user, "user.yaml", "generated")
            put(user, "installation.yaml", "generated"); error("deploy failure")
        }, { stopped = true }, { _, _ -> }) }.isFailure)
        assertTrue(stopped); assertTrue(user.list().isNullOrEmpty())
        assertFalse(File(metadata(user, meta), "installed.json").exists())
        assertTrue(install(installer))
    }

    @Test fun upgradeFailureRestoresResourcesCacheSelectionAndVersionBeforeRestartingOldBundle() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        install(bundle(user, meta, 1, mapOf("default.yaml" to "old")))
        val oldState = state(user, meta)
        put(user, "build/lince.schema.yaml", "old cache"); put(user, "user.yaml", "double_pinyin_flypy")
        put(user, "lince.userdb/data", "learning")
        put(user, "default.custom.yaml", "original patch")
        put(user, "cn_dicts/old.dict.yaml", "original dictionary")
        var stops = 0; var fallback = false; var warning = false
        assertFalse(bundle(user, meta, 2, mapOf("default.yaml" to "new")).activate(true, { changed ->
            if (changed) {
                put(user, "build/lince.schema.yaml", "bad cache"); put(user, "user.yaml", "bad selection")
                error("deploy failure")
            }
            assertEquals(1, stops); assertEquals("old", File(user, "default.yaml").readText())
            assertEquals("old cache", File(user, "build/lince.schema.yaml").readText())
            assertEquals("double_pinyin_flypy", File(user, "user.yaml").readText()); fallback = true
        }, { stops++ }, { _, first -> assertFalse(first) }, { warning = true }))
        assertTrue(fallback && warning); assertEquals(oldState, state(user, meta))
        assertEquals("original patch", File(user, "default.custom.yaml").readText())
        assertEquals("original dictionary", File(user, "cn_dicts/old.dict.yaml").readText())
        assertEquals("learning", File(user, "lince.userdb/data").readText())
    }

    @Test fun stopFailureLeavesJournalAndNextProcessRecoversRepeatably() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        val installer = bundle(user, meta, 1, mapOf("default.yaml" to "new", "lua/mod.lua" to "code"))
        assertTrue(runCatching { installer.activate(true, { error("start failed") }, { error("stop failed") }, { _, _ -> }) }.isFailure)
        assertTrue(File(metadata(user, meta), "transaction/journal.json").isFile)
        assertEquals("new", File(user, "default.yaml").readText())
        repeat(2) { installer.recover() }
        assertTrue(user.list().isNullOrEmpty()); assertTrue(install(installer))
    }

    @Test fun cancellationRollsBackAndNeverStartsAFallback() {
        val user = temp.newFolder(); val meta = temp.newFolder()
        install(bundle(user, meta, 1, mapOf("default.yaml" to "old")))
        var starts = 0
        assertTrue(runCatching { bundle(user, meta, 2, mapOf("default.yaml" to "new")).activate(true, {
            starts++; throw java.util.concurrent.CancellationException()
        }, {}, { _, _ -> }) }.exceptionOrNull() is java.util.concurrent.CancellationException)
        assertEquals(1, starts); assertEquals("old", File(user, "default.yaml").readText())
    }

    @Test fun corruptionSpaceFailureDowngradeAndUnsafePathsDoNotPublishAVersion() {
        val cases = listOf<(File, File) -> LinceBundleInstaller>(
            { u, m -> bundle(u, m, 1, mapOf("default.yaml" to "good"), corrupt = "default.yaml") },
            { u, m -> bundle(u, m, 1, mapOf("default.yaml" to "good"), space = 0) },
            { u, m -> bundle(u, m, 1, mapOf("../escaped.txt" to "bad")) },
            { u, m -> bundle(u, m, 1, mapOf("user.yaml" to "bad")) },
            { u, m -> bundle(u, m, 1, mapOf("default.custom.yaml" to "bad")) },
        )
        cases.forEach { factory ->
            val user = temp.newFolder(); val meta = temp.newFolder()
            assertTrue(runCatching { install(factory(user, meta)) }.isFailure)
            assertTrue(user.list().isNullOrEmpty()); assertFalse(File(metadata(user, meta), "installed.json").exists())
        }
        val user = temp.newFolder(); val meta = temp.newFolder()
        install(bundle(user, meta, 3, mapOf("default.yaml" to "newer")))
        assertTrue(runCatching { install(bundle(user, meta, 2, mapOf("default.yaml" to "older"))) }.isFailure)
        assertEquals("newer", File(user, "default.yaml").readText())
    }

    @Test fun symbolicLinksInManagedDestinationsNeverChangeOutsideFiles() {
        val user = temp.newFolder(); val meta = temp.newFolder(); val outside = temp.newFolder()
        install(bundle(user, meta, 1, mapOf("default.yaml" to "v1")))
        put(outside, "mod.lua", "personal")
        FilesystemFixtures.symbolicLink(File(user, "lua").toPath(), outside.toPath())
        assertFalse(install(bundle(user, meta, 2, mapOf("default.yaml" to "v2", "lua/mod.lua" to "bad"))))
        assertEquals("personal", File(outside, "mod.lua").readText()); assertEquals("v1", File(user, "default.yaml").readText())
    }

    @Test fun recreatedOrForeignPathCannotInheritAnotherPathsState() {
        val first = temp.newFolder(); val second = temp.newFolder(); val meta = temp.newFolder()
        install(bundle(first, meta, 1, mapOf("default.yaml" to "first")))
        put(second, "default.yaml", "foreign")
        assertFalse(install(bundle(second, meta, 2, mapOf("default.yaml" to "second"))))
        assertEquals("foreign", File(second, "default.yaml").readText())
    }
}
