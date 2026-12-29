/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import android.content.res.AssetManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.fcitx.directrime.Native
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.LinceBundleInstaller
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * Run alone in a fresh instrumentation invocation. Uses a disposable cache profile,
 * a temporary private probe session and an independent native oracle session only.
 * It never connects the IME client, mutates app settings, selects a real candidate or
 * records candidate usage. Raw lines are left in cache for the host evidence script.
 */
@RunWith(AndroidJUnit4::class)
class CandidateCoverageAuditDeviceTest {
    private data class Scenario(
        val id: String, val input: String, val kind: String, val split: String, val schema: String
    )

    private fun copyAssets(assets: AssetManager, path: String, target: File) {
        val children = assets.list(path).orEmpty()
        if (children.isEmpty()) {
            target.parentFile?.mkdirs()
            assets.open(path).use { input -> target.outputStream().use { input.copyTo(it) } }
        } else {
            check(target.isDirectory || target.mkdirs())
            children.forEach { copyAssets(assets, "$path/$it", File(target, it)) }
        }
    }
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private fun parseHeaders(lines: List<String>): Map<String, String> = lines
        .asSequence().drop(1).takeWhile { !it.startsWith("R\t") }.map { line ->
            val index = line.indexOf('=')
            check(index > 0) { "Malformed audit header: $line" }
            line.substring(0, index) to line.substring(index + 1)
        }.toMap()

    @Test fun auditedCorrectionCoverageSeedPreservesTheRealSession() {
        val className = javaClass.name
        val methodName = "auditedCorrectionCoverageSeedPreservesTheRealSession"
        val selector = InstrumentationRegistry.getArguments().getString("class")
        assertTrue("Run this method alone in a fresh instrumentation invocation",
            selector == className || selector == "$className#$methodName")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val seedBytes = instrumentation.context.assets.open("correction-coverage/seed-v1.json")
            .use { it.readBytes() }
        val seed = Json.parseToJsonElement(seedBytes.decodeToString()).jsonObject
        val datasetId = seed.getValue("datasetId").jsonPrimitive.content
        val cases = seed.getValue("cases").jsonArray
        val scenarios = cases.map { element ->
            val item = element.jsonObject
            Scenario(
                item.getValue("id").jsonPrimitive.content,
                item.getValue("input").jsonPrimitive.content,
                item.getValue("kind").jsonPrimitive.content,
                item.getValue("split").jsonPrimitive.content,
                "lince",
            )
        } + listOf(
            Scenario("scenario-lince-multisyllable", "wojintianqulebeijing",
                "scenario-multisyllable", "synthetic-development", "lince"),
            Scenario("scenario-lince-trailing", "nihaoz",
                "scenario-trailing", "synthetic-development", "lince"),
            Scenario("scenario-lince-english", "hello",
                "scenario-english", "synthetic-development", "lince"),
            Scenario("scenario-lince-raw-echo", "zzzz",
                "scenario-raw-echo", "synthetic-development", "lince"),
            Scenario("scenario-double-pinyin-ordinary", "niwo",
                "scenario-ordinary", "synthetic-development", "double_pinyin"),
            Scenario("scenario-double-pinyin-multisyllable", "niwode",
                "scenario-multisyllable", "synthetic-development", "double_pinyin"),
            Scenario("scenario-double-pinyin-trailing", "niz",
                "scenario-trailing", "synthetic-development", "double_pinyin"),
            Scenario("scenario-double-pinyin-english", "hello",
                "scenario-english", "synthetic-development", "double_pinyin"),
            Scenario("scenario-double-pinyin-raw-echo", "zzzz",
                "scenario-raw-echo", "synthetic-development", "double_pinyin"),
            Scenario("scenario-double-pinyin-flypy-ordinary", "niwo",
                "scenario-ordinary", "synthetic-development", "double_pinyin_flypy"),
            Scenario("scenario-double-pinyin-flypy-multisyllable", "niwode",
                "scenario-multisyllable", "synthetic-development", "double_pinyin_flypy"),
            Scenario("scenario-double-pinyin-flypy-trailing", "niz",
                "scenario-trailing", "synthetic-development", "double_pinyin_flypy"),
            Scenario("scenario-double-pinyin-flypy-english", "hello",
                "scenario-english", "synthetic-development", "double_pinyin_flypy"),
            Scenario("scenario-double-pinyin-flypy-raw-echo", "zzzz",
                "scenario-raw-echo", "synthetic-development", "double_pinyin_flypy"),
        )
        runIsolatedCoverageAudit(
            datasetId = datasetId,
            datasetSha256 = digest(seedBytes),
            casesCount = cases.size,
            scenarios = scenarios,
            schemasLabel = "lince,double_pinyin,double_pinyin_flypy",
            extraIdentity = emptyMap(),
        )
    }

    @Test fun auditedInjectedRequestsCoveragePreservesTheRealSession() {
        val args = InstrumentationRegistry.getArguments()
        val className = javaClass.name
        val methodName = "auditedInjectedRequestsCoveragePreservesTheRealSession"
        val selector = args.getString("class")
        assertTrue("Run this method alone in a fresh instrumentation invocation",
            selector == className || selector == "$className#$methodName")
        val datasetId = requireNotNull(args.getString("coverageDatasetId")) {
            "Missing coverageDatasetId instrumentation argument"
        }.trim()
        val datasetSha256 = requireNotNull(args.getString("coverageDatasetSha256")) {
            "Missing coverageDatasetSha256 instrumentation argument"
        }.trim()
        val spec = requireNotNull(args.getString("coverageCasesSpec")) {
            "Missing coverageCasesSpec instrumentation argument"
        }.trim()
        check(datasetId.isNotEmpty()) { "Empty coverageDatasetId" }
        check(datasetSha256.matches(Regex("[0-9a-f]{64}"))) { "Invalid coverageDatasetSha256" }
        val scenarios = spec.split(';').filter { it.isNotEmpty() }.map { entry ->
            val parts = entry.split(',')
            check(parts.size == 4) { "Invalid injected coverage case entry: $entry" }
            val (id, input, kind, split) = parts
            check(id.matches(Regex("[A-Za-z0-9_-]+"))) { "Invalid case id: $id" }
            check(input.matches(Regex("[a-z';]{2,24}"))) { "Invalid input: $input" }
            Scenario(id = id, input = input, kind = kind, split = split, schema = "lince")
        }
        check(scenarios.isNotEmpty()) { "Injected coverage spec must contain at least one case" }
        val extra = linkedMapOf<String, String>()
        args.getString("coverageSourceId")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            extra["sourceId"] = it
        }
        args.getString("coverageGeneratorSha256")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            extra["generatorSha256"] = it
        }
        runIsolatedCoverageAudit(
            datasetId = datasetId,
            datasetSha256 = datasetSha256,
            casesCount = scenarios.size,
            scenarios = scenarios,
            schemasLabel = "lince",
            extraIdentity = extra,
        )
    }

    private fun runIsolatedCoverageAudit(
        datasetId: String,
        datasetSha256: String,
        casesCount: Int,
        scenarios: List<Scenario>,
        schemasLabel: String,
        extraIdentity: Map<String, String>,
    ) {
        assertNull("An IME client already owns Native", FcitxDaemon.getFirstConnectionOrNull())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals(BuildConfig.APPLICATION_ID, context.packageName)
        val base = File(context.filesDir, "correction-coverage-c1-a")
        check(base.deleteRecursively() || !base.exists())
        check(base.mkdirs())
        val work = File(base, "work")
        check(work.mkdirs())
        val shared = File(work, "shared")
        val user = File(work, "user")
        val metadata = File(work, "metadata")
        check(shared.mkdirs() && user.mkdirs() && metadata.mkdirs())
        val output = File(base, "lines.tsv")
        val identity = File(base, "identity.txt")
        val extraLines = extraIdentity.entries.joinToString("\n") { "${it.key}=${it.value}" }
        identity.writeText("""
            device=${Build.MODEL}
            sdk=${Build.VERSION.SDK_INT}
            abi=${Build.SUPPORTED_ABIS.joinToString(",")}
            app=${BuildConfig.APPLICATION_ID}
            apkSha256=${digest(File(context.applicationInfo.sourceDir).readBytes())}
            datasetId=$datasetId
            datasetSha256=$datasetSha256
            cases=$casesCount
            scenarios=${scenarios.size}
            schemas=$schemasLabel
            unsupportedSchema=lince_14
            autoCorrection=off
            qwenModel=unconfigured
        """.trimIndent() + "\n" + if (extraLines.isNotEmpty()) "$extraLines\n" else "")
        output.writeText("C1A\tformat=1\tdatasetId=$datasetId\tdatasetSha256=$datasetSha256\n")

        // Copy only the shared Rime data; the disposable user profile is installed
        // directly from the app's bundled rime-lince assets by the real installer.
        copyAssets(context.assets, "usr/share/rime-data", shared)
        copyAssets(context.assets, "usr/share/opencc", File(shared, "opencc"))
        var ownsNative = false
        var started = false
        fun stopOwned() {
            if (ownsNative && started) {
                try { Native.stop() } finally { started = false }
            }
        }
        val summary = mutableMapOf<String, Int>()
        fun count(key: String) { summary[key] = (summary[key] ?: 0) + 1 }
        var caseCount = 0
        var rowCount = 0
        try {
            Native.selectBuiltin()
            ownsNative = true
            val installer = LinceBundleInstaller(user, metadata,
                appVersion = "${BuildConfig.VERSION_CODE}:${BuildConfig.VERSION_NAME}") {
                context.assets.open("bundled/rime-lince/$it")
            }
            installer.activate(
                eligible = true,
                start = {
                    Native.start(shared.absolutePath, user.absolutePath, "c1-a-coverage-audit",
                        fullCheck = true, minLogLevel = 0)
                    started = true
                },
                stop = { if (ownsNative && started) Native.stop(); started = false },
                verify = { manifest, firstInstall ->
                    assertTrue("Deployment must succeed", Native.deploymentSucceeded())
                    assertTrue("Lince deployment must include lince",
                        Native.schemaEntries().toList().chunked(2).map { it[0] }.contains("lince"))
                    assertEquals("lince", Native.currentSchema())
                    assertTrue("First install must be a real deployment", firstInstall)
                    check(manifest.defaultSchema == "lince")
                },
            )
            assertTrue("Native must be started", started)
            val baseEpoch = System.nanoTime().coerceAtLeast(2)
            // Diagnostic gate: an ordinary call while disabled is refused before any
            // session, input or revision is touched; the refusal is recorded first.
            Native.setCoverageAuditEnabled(false)
            var gateSnapshot = Native.beginInput(baseEpoch - 1, "candidate-coverage-audit", noLearning = false)
            assertTrue("gate beginInput: ${gateSnapshot.gateMessage}", gateSnapshot.ready)
            if (gateSnapshot.schema != "lince") {
                gateSnapshot = Native.action(baseEpoch - 1, gateSnapshot.revision, 3, 0, "lince")
                assertTrue("gate schema switch: ${gateSnapshot.gateMessage}", gateSnapshot.ready)
            }
            "nihao".forEach { char ->
                gateSnapshot = Native.key(baseEpoch - 1, char.code, 0, release = false)
                assertTrue("gate key $char: ${gateSnapshot.gateMessage}", gateSnapshot.ready)
            }
            val gateAudit = Native.auditCorrectionCoverage(baseEpoch - 1, gateSnapshot.revision, 1000)
            assertTrue("gate audit result", gateAudit.isNotEmpty() && gateAudit[0] == "COV1")
            val gateHeaders = parseHeaders(gateAudit.toList())
            output.appendText("#GATE\tdisabled\n")
            gateAudit.forEach { output.appendText(it + "\n") }
            assertEquals("gate status", "unavailable", gateHeaders["status"])
            assertEquals("gate reason", "diagnostic-disabled", gateHeaders["reason"])
            assertEquals("gate rows", "0", gateHeaders["realRows"])
            assertEquals("gate session unchanged", "1", gateHeaders["sessionUnchanged"])
            assertEquals("gate commit conserved", "1", gateHeaders["commitConserved"])
            assertEquals("gate commit basis", "structural-read-only", gateHeaders["commitConservedBasis"])
            val gateEnd = Native.end(baseEpoch - 1)
            assertTrue("gate end must not commit", gateEnd.commit.isEmpty())
            // Explicit test/diagnostic enable for the bounded audit only; no production
            // path enables it, so ordinary input still performs no probe or reordering.
            Native.setCoverageAuditEnabled(true)
            for ((index, item) in scenarios.withIndex()) {
                val id = item.id
                val input = item.input
                val epoch = baseEpoch + index
                var began = false
                try {
                    var snapshot = Native.beginInput(epoch, "candidate-coverage-audit", noLearning = false)
                    began = true
                    assertTrue("$id beginInput: ${snapshot.gateMessage}", snapshot.ready)
                    if (snapshot.schema != item.schema) {
                        snapshot = Native.action(epoch, snapshot.revision, 3, 0, item.schema)
                        assertTrue("$id schema switch: ${snapshot.gateMessage}", snapshot.ready)
                        assertTrue("$id schema switch must not commit", snapshot.commit.isEmpty())
                    }
                    assertEquals("$id schema", item.schema, snapshot.schema)
                    assertTrue("$id must not start in ASCII mode", !snapshot.ascii)
                    assertTrue("$id must not commit on begin", snapshot.commit.isEmpty())
                    input.forEach { char ->
                        snapshot = Native.key(epoch, char.code, 0, release = false)
                        assertTrue("$id key $char: ${snapshot.gateMessage}", snapshot.ready)
                    }
                    assertTrue("$id must not commit while typing", snapshot.commit.isEmpty())
                    val revision = snapshot.revision
                    val rawBefore = Native.rawInput(epoch, revision)
                    assertNotNull("$id raw input", rawBefore)
                    assertEquals("$id raw input text", input, rawBefore!!.text)
                    val menuBefore = Native.candidates(epoch, 0, 32)
                    val audit = Native.auditCorrectionCoverage(epoch, revision, 1000)
                    assertTrue("$id audit result", audit.isNotEmpty() && audit[0] == "COV1")
                    val rawAfter = Native.rawInput(epoch, revision)
                    assertNotNull("$id raw input after audit", rawAfter)
                    assertEquals("$id raw text changed", rawBefore!!.text, rawAfter!!.text)
                    assertEquals("$id caret bytes changed", rawBefore.caretBytes, rawAfter.caretBytes)
                    assertArrayEquals("$id menu changed", menuBefore, Native.candidates(epoch, 0, 32))
                    val headers = parseHeaders(audit.toList())
                    val rows = audit.filter { it.startsWith("R\t") }
                    // Raw diagnostics are recorded before any assertion so a failure
                    // leaves the exact refusal fields on the device for review.
                    output.appendText("#CASE\t$id\t$input\t${item.kind}\t${item.split}\t${item.schema}\n")
                    audit.forEach { output.appendText(it + "\n") }
                    assertEquals("$id audit status", "ok", headers["status"])
                    assertEquals("$id session unchanged", "1", headers["sessionUnchanged"])
                    assertEquals("$id commit conserved", "1", headers["commitConserved"])
                    assertEquals("$id commit basis", "structural-read-only", headers["commitConservedBasis"])
                    assertEquals("$id probe correspondence", "1", headers["probeCorrespondence"])
                    assertEquals("$id oracle correspondence", "1", headers["oracleCorrespondence"])
                    assertEquals("$id probe menu diff", "0", headers["realVsProbeMenuDiff"])
                    assertEquals("$id oracle menu diff", "0", headers["realVsOracleMenuDiff"])
                    val realScanned = headers.getValue("realScanned").toInt()
                    assertEquals("$id bounded row count", minOf(realScanned, 32), rows.size)
                    if (realScanned > 32) assertEquals("$id real truncation", "1", headers["realTruncated"])
                    assertEquals("$id probe option parity", "1", headers["probeOptionParity"])
                    assertEquals("$id oracle option parity", "1", headers["oracleOptionParity"])
                    assertEquals("$id oracle filter off", "1", headers["oracleFilterOff"])
                    count("cases")
                    count("schema:${item.schema}")
                    for ((rowIndex, line) in rows.withIndex()) {
                        val fields = line.split('\t')
                        assertEquals("$id row $rowIndex fields", 14, fields.size)
                        assertEquals("$id row $rowIndex native index", rowIndex.toString(), fields[1])
                        assertTrue("$id row $rowIndex kind ${fields[2]}",
                            fields[2] !in setOf("stale", "timeout", "unsupported", "error"))
                        count("kind:${fields[2]}")
                        count("oracle:${fields[10]}")
                        rowCount++
                    }
                    caseCount++
                    val ended = Native.end(epoch)
                    began = false
                    assertTrue("$id end must not commit", ended.commit.isEmpty())
                } finally {
                    if (began) {
                        val ended = Native.end(epoch)
                        assertEquals("$id end must not commit", "", ended.commit)
                    }
                }
                assertNull("An IME client connected during the audit", FcitxDaemon.getFirstConnectionOrNull())
            }
            assertEquals("All scenarios audited", scenarios.size, caseCount)

            // A schema outside the audited matrix must be rejected without probing it.
            val unsupportedEpoch = baseEpoch + scenarios.size
            var began = false
            try {
                var snapshot = Native.beginInput(unsupportedEpoch, "candidate-coverage-audit", noLearning = false)
                began = true
                assertTrue("unsupported beginInput: ${snapshot.gateMessage}", snapshot.ready)
                if (snapshot.schema != "lince_14") {
                    snapshot = Native.action(unsupportedEpoch, snapshot.revision, 3, 0, "lince_14")
                    assertTrue("unsupported schema switch: ${snapshot.gateMessage}", snapshot.ready)
                }
                assertEquals("unsupported schema", "lince_14", snapshot.schema)
                "ni".forEach { char ->
                    snapshot = Native.key(unsupportedEpoch, char.code, 0, release = false)
                    assertTrue("unsupported key $char: ${snapshot.gateMessage}", snapshot.ready)
                }
                val unsupportedRaw = Native.rawInput(unsupportedEpoch, snapshot.revision)
                assertNotNull("unsupported raw input", unsupportedRaw)
                assertEquals("unsupported raw input text", "ni", unsupportedRaw!!.text)
                val audit = Native.auditCorrectionCoverage(unsupportedEpoch, snapshot.revision, 1000)
                assertTrue("unsupported audit result", audit.isNotEmpty() && audit[0] == "COV1")
                val headers = parseHeaders(audit.toList())
                output.appendText("#UNSUPPORTED\tschema=lince_14\tinput=ni\n")
                audit.forEach { output.appendText(it + "\n") }
                assertEquals("unsupported status", "unsupported", headers["status"])
                assertEquals("unsupported reason", "schema", headers["reason"])
                assertEquals("unsupported rows header", "0", headers["realRows"])
                assertTrue("unsupported must not scan rows", audit.none { it.startsWith("R\t") })
                count("unsupported-schema-cases")
                val ended = Native.end(unsupportedEpoch)
                began = false
                assertTrue("unsupported end must not commit", ended.commit.isEmpty())
            } finally {
                if (began) {
                    val ended = Native.end(unsupportedEpoch)
                    assertEquals("unsupported end must not commit", "", ended.commit)
                }
            }
            assertTrue("Audit rows were recorded", rowCount > 0)
            output.appendText("SUMMARY\tcases=$caseCount\trows=$rowCount\t" +
                summary.entries.sortedBy { it.key }.joinToString("\t") { "${it.key}=${it.value}" } + "\n")
        } finally {
            if (ownsNative) runCatching { Native.setCoverageAuditEnabled(false) }
            try { stopOwned() } finally {
                started = false
                runCatching { work.deleteRecursively() }
                if (ownsNative) runCatching { Native.stop() }
            }
        }
    }
}
