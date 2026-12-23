/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.ui.main.settings.behavior.manager.SubModeManager
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** Run explicitly on a disposable emulator after each `adb install -r`.
 * Use distinct Debug version names to exercise replacement, then repeat the same APK to check
 * the no-op path. Never edits installation metadata to force a deployment. */
class LinceDeploymentDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = File(context.getExternalFilesDir(null), "data/rime")
    private val evidence get() = File(context.filesDir, "lince-deployment-review")
    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    private fun stateFile(): File {
        val key = MessageDigest.getInstance("SHA-256").digest(root.canonicalPath.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(context.getExternalFilesDir(null), "config/lince-bundles/$key/installed.json")
    }
    private fun assertHashes(values: JSONObject) {
        values.keys().forEach { path ->
            assertEquals("Preserve $path before opening the owner", values.getString(path), hash(File(root, path)))
        }
    }
    private fun installedResource(path: String): File = File(root, path).takeIf { it.isFile }
        ?: File(root, "trash/$path")

    @Test fun deploymentAndPersonalDataSurviveReplacement(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Explicit disposable-emulator test only", args.getString("deploymentReview") == "true")
        val runId = requireNotNull(args.getString("deploymentRun"))
        require(runId.matches(Regex("[a-zA-Z0-9_-]+")))
        val repeat = args.getString("deploymentRepeat") == "true"
        val manifest = JSONObject(context.assets.open("bundled/rime-lince/manifest.json")
            .bufferedReader().use { it.readText() })
        val previous = File(evidence, "previous.json").takeIf { it.exists() }?.let { JSONObject(it.readText()) }
        previous?.let {
            assertHashes(it.getJSONObject("personal"))
            assertHashes(it.getJSONObject("databases"))
        }
        val before = stateFile().takeIf { it.exists() }?.readBytes()
        val beforeTime = stateFile().lastModified()
        val installedApp = context.packageManager.getPackageInfo(context.packageName, 0)
        val identity = "${installedApp.longVersionCode}:${installedApp.versionName}"
        if (before != null) {
            val oldIdentity = JSONObject(String(before)).getString("appVersion")
            if (repeat) assertEquals(identity, oldIdentity) else assertNotEquals(identity, oldIdentity)
        }
        val report = JSONObject().put("run", runId).put("appVersion", identity).put("repeat", repeat)
            .put("resourceHash", manifest.getString("contentSha256"))
        val start = SystemClock.elapsedRealtimeNanos()
        val connection = FcitxDaemon.connect(javaClass.name)
        try {
            withTimeout(600_000) {
                connection.runOnReady {
                    report.put("readyMs", (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0)
                    assertEquals("rime", getAddonSubConfig("rime", "profile-manager")["Current"].value)
                    setCapFlags(CapabilityFlags.DefaultFlags)
                    startInputSession(invalidateInputSession(), "lince.deployment.review")
                    val cases = linkedMapOf("lince" to "nihao", "double_pinyin" to "nihk",
                        "double_pinyin_mspy" to "nihk", "double_pinyin_flypy" to "nihc",
                        "lince_14" to "BUGAO", "lince_9" to "64426",
                        "double_pinyin_14" to "BUGJ", "double_pinyin_flypy_14" to "BUGC")
                    val available = statusArea().first { it.name == "rime" }.menu!!.map { it.name }.toSet()
                    assertTrue("All eight schemas deployed: $available", available.containsAll(cases.keys))
                    for ((schema, keys) in cases) {
                        reset()
                        val actions = statusArea()
                        val action = actions.first { it.name == "rime" }.menu!!.first { it.name == schema }
                        assertTrue("Select $schema", activateSchemaActionIfCurrent(action.id, inputSession))
                        assertEquals(schema, statusArea().first { it.name == "rime" }.menu!!
                            .first { it.id == SubModeManager.resolveSelectedSchemaAction(statusArea()) }.name)
                        setRimeOption("ascii_mode", false)
                        setRimeOption("prediction", false)
                        keys.forEach { sendKey(it, KeyState.Virtual.state) }
                        val candidates = getCandidates(0, 10)
                        val index = candidates.indexOfFirst { it.text == "你好" }
                        assertTrue("$schema / $keys: ${candidates.map { it.text }}", index >= 0)
                        if (schema == "lince") assertTrue("Commit $schema through Rime", select(index))
                    }
                    report.put("schemas", JSONArray(cases.keys.toList()))
                }
            }
        } finally {
            FcitxDaemon.disconnect(javaClass.name)
            FcitxDaemon.shutdownFcitx()
        }
        val state = JSONObject(stateFile().readText())
        assertEquals(identity, state.getString("appVersion"))
        assertEquals(manifest.getString("contentSha256"), state.getString("version"))
        if (repeat) {
            assertArrayEquals("Same APK does not deploy again", before, stateFile().readBytes())
            assertEquals(beforeTime, stateFile().lastModified())
        }
        val files = manifest.getJSONArray("files")
        for (i in 0 until files.length()) {
            val file = files.getJSONObject(i)
            if (file.getString("install") == "managed") {
                val path = file.getString("path")
                assertEquals(path, file.getString("sha256"), hash(installedResource(path)))
            }
        }
        assertFalse("No pending transaction", File(stateFile().parentFile, "transaction").exists())
        val fixtures = mapOf("models/deployment-review.gram" to "deployment review model sentinel\n",
            "custom_phrase_deployment_review.txt" to "部署保留短语\tbushubaoliu\t100\n")
        fixtures.forEach { (path, value) ->
            val file = File(root, path)
            if (previous == null) { file.parentFile!!.mkdirs(); file.writeText(value) }
            assertEquals(value, file.readText())
        }
        val personal = JSONObject()
        fixtures.keys.forEach { personal.put(it, hash(File(root, it))) }
        val databases = JSONObject()
        root.walkTopDown().filter { file -> file.isFile && file.relativeTo(root).invariantSeparatorsPath
            .split('/').any { it.endsWith(".userdb") } }.forEach {
            databases.put(it.relativeTo(root).invariantSeparatorsPath, hash(it))
        }
        assertTrue("Real learning databases exist", databases.length() > 0)
        report.put("personal", personal).put("databases", databases)
        evidence.mkdirs()
        File(evidence, "$runId.json").writeText(report.toString(2))
        File(evidence, "previous.json").writeText(report.toString(2))
        println("DEPLOYMENT_REVIEW $report")
    }
}
