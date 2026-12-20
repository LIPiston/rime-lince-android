/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.ui.main.settings.behavior.manager.SubModeManager
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Explicit, disposable-device upgrade fixture. Seed on the historical epoch-4 APK, install -r,
 * then verify/repeat on the current APK. Historical evidence is not a current passing result.
 * Uses the production daemon's owner; no separate native handle or live database access. */
class LinceBundleUpgradeDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(context.getExternalFilesDir(null), "data/rime")
    private val evidence get() = File(context.filesDir, "lince-upgrade-review")
    private val retained = setOf("lince", "double_pinyin", "double_pinyin_mspy", "double_pinyin_flypy")
    private val retired = setOf("double_pinyin_abc", "double_pinyin_sogou", "double_pinyin_ziguang", "double_pinyin_jiajia")
    private val edited = "lua/usage_help.lua"
    private val replaced = setOf("default.custom.yaml", edited, "sync/upgrade-review/sentinel.txt")
    private fun hash(file: File) = MessageDigest.getInstance("SHA-256")
        .digest(file.readBytes()).joinToString("") { "%02x".format(it) }
    private fun manifest() = JSONObject(context.assets.open("bundled/rime-lince/manifest.json")
        .bufferedReader().use { it.readText() })
    private fun stateFile(): File {
        val key = MessageDigest.getInstance("SHA-256").digest(root.canonicalPath.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(context.getExternalFilesDir(null), "config/lince-bundles/$key/installed.json")
    }
    private suspend fun FcitxAPI.selectedSchema(): String {
        val actions = statusArea()
        return actions.first { it.name == "rime" }.menu!!
            .first { it.id == SubModeManager.resolveSelectedSchemaAction(actions) }.name
    }
    private suspend fun FcitxAPI.choose(schema: String) {
        val action = statusArea().first { it.name == "rime" }.menu!!.first { it.name == schema }
        assertTrue("Select $schema", activateSchemaActionIfCurrent(action.id, inputSession))
        assertEquals(schema, selectedSchema())
    }
    private suspend fun FcitxAPI.typeHello(schema: String, keys: String) {
        choose(schema)
        reset()
        setRimeOption("ascii_mode", false)
        keys.forEach { sendKey(it, KeyState.Virtual.state) }
        val candidates = getCandidates(0, 10)
        assertTrue("$schema / $keys: ${candidates.map { it.text }}", candidates.any { it.text == "你好" })
        assertTrue("Commit through Rime", select(candidates.indexOfFirst { it.text == "你好" }))
    }
    private fun checkHashes(values: JSONObject, personalOnly: Boolean = false) {
        values.keys().forEach { path ->
            if (!personalOnly || path !in replaced)
                assertEquals("Preserve $path", values.getString(path), hash(File(root, path)))
        }
    }
    private fun statisticsTotal(snapshot: String): Long = snapshot.lineSequence().drop(1)
        .filter { it.isNotBlank() }.sumOf { it.split('\t')[2].toLong() }

    @Test fun replacementInstallPreservesProfile(): Unit = runBlocking {
        val phase = InstrumentationRegistry.getArguments().getString("upgradePhase")
        require(phase in setOf("seed", "verify", "repeat")) { "Pass upgradePhase=seed|verify|repeat on a disposable emulator" }
        val bundle = manifest()
        val old = if (phase == "seed") null else JSONObject(File(evidence, "seed.json").readText())
        if (old != null) {
            checkHashes(old.getJSONObject("personal"), personalOnly = phase == "repeat")
            if (phase == "verify") checkHashes(old.getJSONObject("databases")) // Owner has not started yet.
        }
        val before = if (phase == "repeat") stateFile().readBytes() else null
        val beforeModified = if (phase == "repeat") stateFile().lastModified() else null
        val connection = FcitxDaemon.connect(javaClass.name)
        val report = JSONObject().put("phase", phase)
        var snapshot = ""
        try {
            connection.runOnReady {
                assertEquals("rime", getAddonSubConfig("rime", "profile-manager")["Current"].value)
                setCapFlags(CapabilityFlags.DefaultFlags)
                startInputSession(invalidateInputSession(), "lince.upgrade.test")
                val schemas = statusArea().first { it.name == "rime" }.menu!!
                    .map { it.name }.filter { it in retained + retired }.toSet()
                report.put("schemas", JSONArray(schemas.sorted())).put("initialSelection", selectedSchema())
                assertEquals(if (phase == "seed") retained + retired else retained, schemas)
                if (phase == "repeat") assertEquals("double_pinyin_flypy", selectedSchema())
                else if (phase == "verify") assertTrue("Removed schema falls back to an available schema", selectedSchema() in retained)
                snapshot = getAddonSubConfig("rime", "lince-statistics")["Snapshot"].value
                if (old != null) assertTrue("Legacy uvv remains readable", statisticsTotal(snapshot) >= old.getLong("statisticsTotal"))
                if (phase == "seed") {
                    assertEquals(4, bundle.getInt("resourceEpoch"))
                    typeHello("lince", "nihao")
                    snapshot = getAddonSubConfig("rime", "lince-statistics")["Snapshot"].value
                    assertTrue("Seed a real uvv record", statisticsTotal(snapshot) > 0)
                    choose("double_pinyin_abc")
                } else {
                    assertTrue("Current replacement bundle", bundle.getInt("resourceEpoch") >= 11)
                    typeHello("lince", "nihao")
                    typeHello("double_pinyin", "nihk")
                    typeHello("double_pinyin_mspy", "nihk")
                    typeHello("double_pinyin_flypy", "nihc")
                }
                report.put("finalSelection", selectedSchema()).put("statistics", snapshot)
            }
        } finally {
            FcitxDaemon.disconnect(javaClass.name)
            // Blocking owner shutdown before any database fingerprinting or fixture writes.
            FcitxDaemon.shutdownFcitx()
        }
        evidence.mkdirs()
        if (phase == "seed") {
            val personal = JSONObject()
            val fixtures = mapOf(
                "default.custom.yaml" to "# upgrade-review personal customization\npatch: {}\n",
                "models/upgrade-review-model.gram" to "upgrade-review model sentinel\n",
                "sync/upgrade-review/sentinel.txt" to "upgrade-review sync sentinel\n",
            )
            fixtures.forEach { (path, text) -> File(root, path).apply { parentFile!!.mkdirs(); writeText(text) } }
            File(root, "custom_phrase.txt").appendText("\n升级保留短语\tshengjibaoliu\t100\n")
            File(root, edited).appendText("\n-- upgrade-review personal Lua edit\n")
            (fixtures.keys + listOf("custom_phrase.txt", edited)).forEach { path -> personal.put(path, hash(File(root, path))) }
            val databases = JSONObject()
            root.walkTopDown().filter { it.isFile && it.relativeTo(root).invariantSeparatorsPath
                .split('/').any { part -> part.endsWith(".userdb") } }.forEach {
                databases.put(it.relativeTo(root).invariantSeparatorsPath, hash(it))
            }
            assertTrue("Real learning/statistics databases created", databases.length() > 0)
            report.put("personal", personal).put("databases", databases)
                .put("statisticsTotal", statisticsTotal(snapshot))
            File(evidence, "seed.json").writeText(report.toString(2))
        } else {
            checkHashes(old!!.getJSONObject("personal"), personalOnly = true)
            val state = JSONObject(stateFile().readText())
            assertEquals(bundle.getInt("resourceEpoch"), state.getInt("epoch"))
            assertEquals(bundle.getString("contentSha256"), state.getString("version"))
            assertEquals(1, state.getInt("replacementVersion"))
            assertTrue(state.getString("appVersion").isNotBlank())
            val files = bundle.getJSONArray("files")
            for (index in 0 until files.length()) {
                val file = files.getJSONObject(index)
                val path = file.getString("path")
                if (file.getString("install") == "managed")
                    assertEquals("Updated resource $path", file.getString("sha256"), hash(File(root, path)))
            }
            retired.forEach { assertFalse("Remove retired $it", File(root, "$it.schema.yaml").exists()) }
            assertFalse("Remove unchanged retired hotwords", File(root, "cn_dicts/hotwords.dict.yaml").exists())
            assertFalse(File(root, "lince.dict.yaml").readText().contains("cn_dicts/hotwords"))
            assertFalse("Remove old scheme customizations", File(root, "default.custom.yaml").exists())
            assertFalse("Remove nonpersonal sync remnants", File(root, "sync/upgrade-review/sentinel.txt").exists())
            assertEquals("Replacement creates no conflicts", 0, state.getJSONArray("conflicts").length())
            if (phase == "repeat") {
                assertArrayEquals("Identical resource version is a no-op", before, stateFile().readBytes())
                assertEquals("State not rewritten", beforeModified, stateFile().lastModified())
            }
            report.put("epoch", state.getInt("epoch")).put("version", state.getString("version"))
            File(evidence, "$phase.json").writeText(report.toString(2))
        }
    }
}
