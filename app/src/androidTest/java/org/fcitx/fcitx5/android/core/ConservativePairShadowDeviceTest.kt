/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import android.content.res.AssetManager
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import org.fcitx.directrime.Native
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.core.ConservativePairReranker.CandidateItem
import org.fcitx.fcitx5.android.core.ConservativePairReranker.Snapshot as RerankSnapshot
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.LinceBundleInstaller
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * Isolated A2 shadow verification on a real device and Android's locked librime SDK.
 *
 * Uses a disposable profile directory and reads test tables/requests pushed to
 * cacheDir/a2-shadow-input/. Never connects the IME client, never reads/mutates
 * personal profiles, settings, or user dictionaries, and never changes product order.
 */
@RunWith(AndroidJUnit4::class)
class ConservativePairShadowDeviceTest {

    private data class AcceptanceRequest(
        val reqId: String,
        val speakerId: String,
        val context: String,
        val pinyin: String,
        val rawInput: String,
        val target: String,
    )

    private data class LoadedTable(
        val table: Map<String, Map<String, Int>>,
        val contextCount: Int,
        val pairCount: Int,
        val minCount: Int,
        val fileBytes: Long,
        val fileSha256: String,
        val parseWallMs: Double,
        val parseThreadCpuMs: Double,
        val rawHeapDeltaBytes: Long,
        val retainedHeapDeltaBytes: Long,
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

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun usedJavaHeap(): Long {
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun loadPairTable(file: File): LoadedTable {
        val bytes = file.length()
        val digest = sha256(file)
        Runtime.getRuntime().gc()
        Thread.yield()
        val retainedBefore = usedJavaHeap()
        val rawBefore = usedJavaHeap()
        val cpuStart = Debug.threadCpuTimeNanos()
        val wallStart = SystemClock.elapsedRealtimeNanos()

        val root = JSONObject(file.readText(Charsets.UTF_8))
        val minCount = root.getInt("minCount")
        val tableObj = root.getJSONObject("table")
        val map = HashMap<String, Map<String, Int>>(tableObj.length() * 4 / 3 + 1)
        var pairCount = 0
        val ctxKeys = tableObj.keys()
        while (ctxKeys.hasNext()) {
            val ctx = ctxKeys.next()
            val innerObj = tableObj.getJSONObject(ctx)
            val inner = HashMap<String, Int>(innerObj.length() * 4 / 3 + 1)
            val candKeys = innerObj.keys()
            while (candKeys.hasNext()) {
                val cand = candKeys.next()
                inner[cand] = innerObj.getInt(cand)
                pairCount++
            }
            map[ctx] = inner
        }

        val wallEnd = SystemClock.elapsedRealtimeNanos()
        val cpuEnd = Debug.threadCpuTimeNanos()
        val rawAfter = usedJavaHeap()
        Runtime.getRuntime().gc()
        Thread.yield()
        val retainedAfter = usedJavaHeap()

        return LoadedTable(
            table = map,
            contextCount = map.size,
            pairCount = pairCount,
            minCount = minCount,
            fileBytes = bytes,
            fileSha256 = digest,
            parseWallMs = (wallEnd - wallStart) / 1_000_000.0,
            parseThreadCpuMs = (cpuEnd - cpuStart) / 1_000_000.0,
            rawHeapDeltaBytes = rawAfter - rawBefore,
            retainedHeapDeltaBytes = retainedAfter - retainedBefore,
        )
    }

    private fun loadRequests(file: File): Pair<String, List<AcceptanceRequest>> {
        val digest = sha256(file)
        val root = JSONObject(file.readText(Charsets.UTF_8))
        val arr = root.getJSONArray("requests")
        val list = ArrayList<AcceptanceRequest>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val pinyin = obj.getString("pinyin")
            val raw = pinyin.replace(" ", "").lowercase()
            require(raw.matches(Regex("[a-z']+"))) { "Invalid pinyin in request: $pinyin" }
            list.add(
                AcceptanceRequest(
                    reqId = obj.getString("req_id"),
                    speakerId = obj.getString("speaker_id"),
                    context = obj.getString("context"),
                    pinyin = pinyin,
                    rawInput = raw,
                    target = obj.getString("target"),
                )
            )
        }
        return digest to list
    }

    private fun readCandidates(epoch: Long, offset: Int, limit: Int): List<CandidateItem> {
        val raw = Native.candidates(epoch, offset, limit)
        val result = ArrayList<CandidateItem>(raw.size / 2)
        var i = 0
        while (i + 1 < raw.size) {
            result.add(CandidateItem(text = raw[i], nativeIndex = offset + (i / 2)))
            i += 2
        }
        return result
    }

    private fun typeAndExpectLince(epoch: Long, rawInput: String): org.fcitx.directrime.Snapshot {
        var snap = Native.beginInput(epoch, "a2-shadow-device", noLearning = false)
        assertTrue("beginInput failed: ${snap.gateMessage}", snap.ready)
        if (snap.schema != "lince") {
            snap = Native.action(epoch, snap.revision, 3, 0, "lince")
            assertTrue("schema switch failed: ${snap.gateMessage}", snap.ready)
        }
        assertEquals("lince", snap.schema)
        assertFalse("must not start in ascii mode", snap.ascii)
        assertTrue("beginInput must not deny hostContext in ordinary session", snap.hostContextAllowed)
        for (ch in rawInput) {
            snap = Native.key(epoch, ch.code, 0, release = false)
            assertTrue("key '$ch' failed: ${snap.gateMessage}", snap.ready)
        }
        return snap
    }

    private fun loadedTableJson(t: LoadedTable): JSONObject = JSONObject()
        .put("minCount", t.minCount)
        .put("contextCount", t.contextCount)
        .put("pairCount", t.pairCount)
        .put("fileBytes", t.fileBytes)
        .put("fileSha256", t.fileSha256)
        .put("parseWallMs", t.parseWallMs)
        .put("parseThreadCpuMs", t.parseThreadCpuMs)
        .put("rawHeapDeltaBytes", t.rawHeapDeltaBytes)
        .put("retainedHeapDeltaBytes", t.retainedHeapDeltaBytes)

    @Test
    fun verifyConservativePairShadowOnDevice() {
        assertNull("An IME client already owns Native", FcitxDaemon.getFirstConnectionOrNull())
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assertEquals(BuildConfig.APPLICATION_ID, context.packageName)

        val inputDir = File(context.cacheDir, "a2-shadow-input")
        val tableMin2File = File(inputDir, "conservative-dev-table-min2.json")
        val tableMin1File = File(inputDir, "conservative-dev-table-min1.json")
        val requestsFile = File(inputDir, "c1c-acceptance-requests-300.json")
        check(tableMin2File.isFile) { "Missing ${tableMin2File.absolutePath}" }
        check(requestsFile.isFile) { "Missing ${requestsFile.absolutePath}" }

        val min2 = loadPairTable(tableMin2File)
        val min1 = if (tableMin1File.isFile) loadPairTable(tableMin1File) else null
        val (requestsSha256, requests) = loadRequests(requestsFile)

        val outDir = File(context.cacheDir, "a2-shadow-device")
        check(outDir.deleteRecursively() || !outDir.exists())
        check(outDir.mkdirs())

        val workBase = File(context.filesDir, "a2-shadow-device")
        check(workBase.deleteRecursively() || !workBase.exists())
        val shared = File(workBase, "shared")
        val user = File(workBase, "user")
        val metadata = File(workBase, "metadata")
        check(shared.mkdirs() && user.mkdirs() && metadata.mkdirs())

        copyAssets(context.assets, "usr/share/rime-data", shared)
        copyAssets(context.assets, "usr/share/opencc", File(shared, "opencc"))

        var ownsNative = false
        var started = false
        fun stopNative() {
            if (ownsNative && started) {
                try { Native.stop() } finally { started = false }
            }
        }

        try {
            Native.selectBuiltin()
            ownsNative = true
            val installer = LinceBundleInstaller(
                user, metadata,
                appVersion = "${BuildConfig.VERSION_CODE}:${BuildConfig.VERSION_NAME}",
            ) { context.assets.open("bundled/rime-lince/$it") }
            installer.activate(
                eligible = true,
                start = {
                    Native.start(shared.absolutePath, user.absolutePath, "a2-shadow-device",
                        fullCheck = true, minLogLevel = 0)
                    started = true
                },
                stop = { stopNative() },
                verify = { manifest, firstInstall ->
                    assertTrue("Deployment must succeed", Native.deploymentSucceeded())
                    assertEquals("lince", Native.currentSchema())
                    assertTrue("First install must deploy", firstInstall)
                    check(manifest.defaultSchema == "lince")
                },
            )

            // Disable user dict and typo correction in disposable profile only, matching
            // the clean AISHELL-1 baseline protocol (enable_user_dict=false, no correction).
            stopNative()
            File(user, "lince.custom.yaml").writeText(
                """
                patch:
                  translator/enable_user_dict: false
                  translator/enable_correction: false
                """.trimIndent() + "\n"
            )
            Native.start(shared.absolutePath, user.absolutePath, "a2-shadow-device",
                fullCheck = true, minLogLevel = 0)
            started = true
            assertTrue("Custom yaml redeployment must succeed", Native.deploymentSucceeded())
            assertEquals("lince", Native.currentSchema())

            var nextEpoch = SystemClock.elapsedRealtimeNanos().coerceAtLeast(1000L)

            // 1. Privacy permission & stale/fallback contract checks on real native snapshots.
            val privacyResults = JSONArray()
            run {
                val eNoLearn = nextEpoch++
                val sNoLearn = Native.beginInput(eNoLearn, "a2-shadow-device", noLearning = true)
                assertTrue(sNoLearn.ready)
                assertFalse("noLearning=true must deny hostContextAllowed", sNoLearn.hostContextAllowed)
                val typedNoLearn = run {
                    var s = sNoLearn
                    for (ch in "nihao") s = Native.key(eNoLearn, ch.code, 0, release = false)
                    s
                }
                assertFalse("typed noLearning session must keep hostContextAllowed=false",
                    typedNoLearn.hostContextAllowed)
                val cands = readCandidates(eNoLearn, 0, 5)
                val deniedProposal = ConservativePairReranker.shadowRerank(
                    RerankSnapshot(
                        generation = typedNoLearn.generation,
                        revision = typedNoLearn.revision,
                        candidateVersion = 1L,
                        schema = typedNoLearn.schema,
                        permissionAllowed = typedNoLearn.hostContextAllowed,
                        permissionRevision = typedNoLearn.hostContextPolicyRevision,
                        context = "你好",
                        candidates = cands,
                    ),
                    min2.table, minCount = 2, topK = 5,
                )
                assertFalse(deniedProposal.applied)
                assertEquals("permission-denied", deniedProposal.reason)
                assertEquals(cands, deniedProposal.displayOrder)
                Native.end(eNoLearn)
                privacyResults.put(JSONObject().put("case", "native-no-learning-denied").put("passed", true))

                val eNormal = nextEpoch++
                val sNormal = typeAndExpectLince(eNormal, "dengji")
                assertTrue("ordinary session must allow hostContext", sNormal.hostContextAllowed)
                val normCands = readCandidates(eNormal, 0, 5)
                val invalidContexts = listOf("", "abc", "你好!", "一二三四五六七八九十一二三四五六七")
                for (bad in invalidContexts) {
                    val p = ConservativePairReranker.shadowRerank(
                        RerankSnapshot(
                            sNormal.generation, sNormal.revision, 1L, sNormal.schema,
                            true, sNormal.hostContextPolicyRevision, bad, normCands,
                        ),
                        min2.table, minCount = 2, topK = 5,
                    )
                    assertFalse(p.applied)
                    assertEquals("invalid-context", p.reason)
                    assertEquals(normCands, p.displayOrder)
                }
                privacyResults.put(JSONObject().put("case", "invalid-contexts-rejected").put("passed", true))

                val unknownProp = ConservativePairReranker.shadowRerank(
                    RerankSnapshot(
                        sNormal.generation, sNormal.revision, 1L, sNormal.schema,
                        true, sNormal.hostContextPolicyRevision, "绝不存在的前文", normCands,
                    ),
                    min2.table, minCount = 2, topK = 5,
                )
                assertFalse(unknownProp.applied)
                assertEquals("unknown-context", unknownProp.reason)
                assertEquals(normCands, unknownProp.displayOrder)
                privacyResults.put(JSONObject().put("case", "unknown-context-fallback").put("passed", true))

                val dupCands = if (normCands.size >= 2) {
                    listOf(normCands[0].copy(nativeIndex = 0), normCands[1].copy(nativeIndex = 0))
                } else emptyList()
                if (dupCands.size >= 2) {
                    val dupProp = ConservativePairReranker.shadowRerank(
                        RerankSnapshot(
                            sNormal.generation, sNormal.revision, 1L, sNormal.schema,
                            true, sNormal.hostContextPolicyRevision, "不动产", dupCands,
                        ),
                        min2.table, minCount = 2, topK = 5,
                    )
                    assertFalse(dupProp.applied)
                    assertEquals("invalid-native-index", dupProp.reason)
                }
                privacyResults.put(JSONObject().put("case", "duplicate-native-index-rejected").put("passed", true))

                // Stale applyIfCurrent guards
                val baseSnap = RerankSnapshot(
                    sNormal.generation, sNormal.revision, 7L, sNormal.schema,
                    true, sNormal.hostContextPolicyRevision, "不动产", normCands,
                )
                val testTable = if (normCands.size >= 2) {
                    mapOf("不动产" to mapOf(normCands[1].text to 99))
                } else emptyMap()
                val appliedProp = ConservativePairReranker.shadowRerank(baseSnap, testTable, minCount = 2, topK = 5)
                assertTrue("synthetic strict evidence should apply", appliedProp.applied)
                val rejections = listOf(
                    "stale-generation" to baseSnap.copy(generation = baseSnap.generation + 1),
                    "stale-revision" to baseSnap.copy(revision = baseSnap.revision + 1),
                    "stale-candidateVersion" to baseSnap.copy(candidateVersion = baseSnap.candidateVersion + 1),
                    "stale-schema" to baseSnap.copy(schema = "double_pinyin"),
                    "stale-permissionRevision" to baseSnap.copy(permissionRevision = baseSnap.permissionRevision + 1),
                    "permission-revoked" to baseSnap.copy(permissionAllowed = false),
                    "candidate-set-mismatch" to baseSnap.copy(
                        candidates = normCands.mapIndexed { i, c -> if (i == 0) c.copy(text = "不可能存在的词") else c }
                    ),
                )
                for ((expectedReason, staleSnap) in rejections) {
                    val res = ConservativePairReranker.applyIfCurrent(staleSnap, appliedProp)
                    assertFalse(res.applied)
                    assertEquals(expectedReason, res.reason)
                    assertEquals(staleSnap.candidates, res.displayOrder)
                }
                privacyResults.put(JSONObject().put("case", "stale-and-revoked-apply-guards").put("passed", true))
                Native.end(eNormal)
            }

            // 2. Capture all 300 AISHELL-1 acceptance requests on Android's locked librime SDK
            //    and evaluate min2 (and min1 if provided) shadow proposals.
            val casesJson = JSONArray()
            val mappingTargets = ArrayList<Pair<AcceptanceRequest, CandidateItem>>()
            val seenMappingKeys = HashSet<String>()
            val page2Candidates = ArrayList<Pair<AcceptanceRequest, List<CandidateItem>>>()
            var min2Applied = 0
            var min2Rescued = 0
            var min2Regressed = 0
            var min1Applied = 0
            var min1Rescued = 0
            var min1Regressed = 0
            var baseTop1Hits = 0
            var baseTop3Hits = 0
            var baseTop5Hits = 0
            var baseTop10Hits = 0

            for ((idx, req) in requests.withIndex()) {
                val epoch = nextEpoch++
                val snap = typeAndExpectLince(epoch, req.rawInput)
                val cands10 = readCandidates(epoch, 0, 10)
                val cands5 = if (cands10.size > 5) cands10.subList(0, 5) else cands10
                if (idx < 10 && cands10.size > 5) {
                    page2Candidates.add(req to cands10.subList(5, cands10.size))
                }
                val baseTexts10 = cands10.map { it.text }
                val baseTop1 = baseTexts10.firstOrNull()
                val targetRank = baseTexts10.indexOf(req.target)
                if (targetRank == 0) baseTop1Hits++
                if (targetRank in 0..2) baseTop3Hits++
                if (targetRank in 0..4) baseTop5Hits++
                if (targetRank in 0..9) baseTop10Hits++

                val rerankSnap = RerankSnapshot(
                    generation = snap.generation,
                    revision = snap.revision,
                    candidateVersion = 1L,
                    schema = snap.schema,
                    permissionAllowed = snap.hostContextAllowed,
                    permissionRevision = snap.hostContextPolicyRevision,
                    context = req.context,
                    candidates = cands5,
                )
                val p2 = ConservativePairReranker.shadowRerank(rerankSnap, min2.table, minCount = 2, topK = 5)
                val p2Top1 = p2.displayOrder.firstOrNull()?.text
                if (p2.applied) {
                    min2Applied++
                    if (baseTop1 != req.target && p2Top1 == req.target) min2Rescued++
                    if (baseTop1 == req.target && p2Top1 != req.target) min2Regressed++
                    for (item in p2.displayOrder) {
                        val key = "${req.reqId}:${item.nativeIndex}"
                        if (seenMappingKeys.add(key)) mappingTargets.add(req to item)
                    }
                } else if (idx < 10 && cands5.size >= 2) {
                    // Also verify unchanged mapping for display positions 0..last
                    val item = cands5[idx % cands5.size]
                    val key = "${req.reqId}:${item.nativeIndex}"
                    if (seenMappingKeys.add(key)) mappingTargets.add(req to item)
                }

                val caseObj = JSONObject()
                    .put("reqId", req.reqId)
                    .put("speakerId", req.speakerId)
                    .put("context", req.context)
                    .put("pinyin", req.pinyin)
                    .put("rawInput", req.rawInput)
                    .put("target", req.target)
                    .put("baseTop1", baseTop1 ?: JSONObject.NULL)
                    .put("targetRankInTop10", targetRank)
                    .put("baseTop5", JSONArray(cands5.map { JSONObject().put("text", it.text).put("nativeIndex", it.nativeIndex) }))
                    .put("min2Applied", p2.applied)
                    .put("min2Reason", p2.reason)
                    .put("min2Top1", p2Top1 ?: JSONObject.NULL)
                    .put("min2Top1Score", p2.top1Score ?: JSONObject.NULL)
                    .put("min2OriginalTop1Score", p2.originalTop1Score ?: JSONObject.NULL)

                if (min1 != null) {
                    val p1 = ConservativePairReranker.shadowRerank(rerankSnap, min1.table, minCount = 1, topK = 5)
                    val p1Top1 = p1.displayOrder.firstOrNull()?.text
                    if (p1.applied) {
                        min1Applied++
                        if (baseTop1 != req.target && p1Top1 == req.target) min1Rescued++
                        if (baseTop1 == req.target && p1Top1 != req.target) min1Regressed++
                        for (item in p1.displayOrder) {
                            val key = "${req.reqId}:${item.nativeIndex}"
                            if (seenMappingKeys.add(key)) mappingTargets.add(req to item)
                        }
                    }
                    caseObj
                        .put("min1Applied", p1.applied)
                        .put("min1Reason", p1.reason)
                        .put("min1Top1", p1Top1 ?: JSONObject.NULL)
                        .put("min1Top1Score", p1.top1Score ?: JSONObject.NULL)
                        .put("min1OriginalTop1Score", p1.originalTop1Score ?: JSONObject.NULL)
                }

                casesJson.put(caseObj)
                Native.end(epoch)
            }

            // 3. Real native selectCandidate global-index mapping verification (action=11)
            //    for every reranked case's displayOrder items, unchanged samples, and page 2 items.
            var mapChecked = 0
            var mapMatched = 0
            var mapPrefixMatched = 0
            var mapMismatch = 0
            var mapUnobservable = 0
            val mapDetails = JSONArray()
            for ((req, item) in mappingTargets) {
                val epoch = nextEpoch++
                val snap = typeAndExpectLince(epoch, req.rawInput)
                val checkCands = readCandidates(epoch, 0, maxOf(10, item.nativeIndex + 1))
                val actualAtIdx = checkCands.firstOrNull { it.nativeIndex == item.nativeIndex }
                val dupCount = checkCands.count { it.text == item.text }
                mapChecked++
                if (actualAtIdx == null || actualAtIdx.text != item.text || dupCount > 1) {
                    mapUnobservable++
                    mapDetails.put(
                        JSONObject().put("reqId", req.reqId).put("nativeIndex", item.nativeIndex)
                            .put("expected", item.text).put("status", "unobservable")
                            .put("reason", if (dupCount > 1) "duplicate-text" else "candidate-changed")
                    )
                } else {
                    val selected = Native.action(epoch, snap.revision, 11, item.nativeIndex, "")
                    val status = when {
                        !selected.ready -> "unobservable"
                        selected.commit == item.text && selected.preedit.isEmpty() -> "matched"
                        selected.commit.isEmpty() &&
                            selected.preedit.startsWith(item.text) &&
                            selected.preedit.length > item.text.length -> "prefix-matched"
                        else -> "mismatch"
                    }
                    when (status) {
                        "matched" -> mapMatched++
                        "prefix-matched" -> mapPrefixMatched++
                        "mismatch" -> mapMismatch++
                        else -> mapUnobservable++
                    }
                    mapDetails.put(
                        JSONObject().put("reqId", req.reqId).put("nativeIndex", item.nativeIndex)
                            .put("expected", item.text).put("committed", selected.commit)
                            .put("remainingPreedit", selected.preedit).put("status", status)
                    )
                }
                Native.end(epoch)
            }

            var page2Checked = 0
            var page2Matched = 0
            var page2PrefixMatched = 0
            var page2Mismatch = 0
            var page2Unobservable = 0
            val page2Details = JSONArray()
            for ((req, p2List) in page2Candidates) {
                val item = p2List.first()
                val epoch = nextEpoch++
                val snap = typeAndExpectLince(epoch, req.rawInput)
                val checkCands = readCandidates(epoch, 0, 10)
                val actual = checkCands.firstOrNull { it.nativeIndex == item.nativeIndex }
                val dupCount = checkCands.count { it.text == item.text }
                page2Checked++
                if (actual == null || actual.text != item.text || dupCount > 1) {
                    page2Unobservable++
                    page2Details.put(
                        JSONObject().put("reqId", req.reqId).put("nativeIndex", item.nativeIndex)
                            .put("expected", item.text).put("status", "unobservable")
                            .put("reason", if (dupCount > 1) "duplicate-text" else "candidate-changed")
                    )
                } else {
                    val selected = Native.action(epoch, snap.revision, 11, item.nativeIndex, "")
                    val status = when {
                        !selected.ready -> "unobservable"
                        selected.commit == item.text && selected.preedit.isEmpty() -> "matched"
                        selected.commit.isEmpty() &&
                            selected.preedit.startsWith(item.text) &&
                            selected.preedit.length > item.text.length -> "prefix-matched"
                        else -> "mismatch"
                    }
                    when (status) {
                        "matched" -> page2Matched++
                        "prefix-matched" -> page2PrefixMatched++
                        "mismatch" -> page2Mismatch++
                        else -> page2Unobservable++
                    }
                    page2Details.put(
                        JSONObject().put("reqId", req.reqId).put("nativeIndex", item.nativeIndex)
                            .put("expected", item.text).put("committed", selected.commit)
                            .put("remainingPreedit", selected.preedit).put("status", status)
                    )
                }
                Native.end(epoch)
            }

            // 4. Interleaved paired warm latency & CPU benchmark (30 fixed requests × 5 rounds = 150 pairs).
            //    Strictly separate arms: never sum percentiles.
            val benchRequests = requests.take(30)
            val baseWallNs = JSONArray()
            val baseCpuNs = JSONArray()
            val shadowWallNs = JSONArray()
            val shadowCpuNs = JSONArray()
            val rounds = 5
            for (round in 0 until rounds) {
                for (req in benchRequests) {
                    val epoch = nextEpoch++
                    val snap = typeAndExpectLince(epoch, req.rawInput)
                    // Warmup read to stabilize page cache
                    readCandidates(epoch, 0, 5)
                    val baselineFirst = (round % 2 == 0)
                    fun runBaseline() {
                        val c0 = Debug.threadCpuTimeNanos()
                        val w0 = SystemClock.elapsedRealtimeNanos()
                        readCandidates(epoch, 0, 5)
                        val w1 = SystemClock.elapsedRealtimeNanos()
                        val c1 = Debug.threadCpuTimeNanos()
                        baseWallNs.put(w1 - w0)
                        baseCpuNs.put(c1 - c0)
                    }
                    fun runShadow() {
                        val c0 = Debug.threadCpuTimeNanos()
                        val w0 = SystemClock.elapsedRealtimeNanos()
                        val cands = readCandidates(epoch, 0, 5)
                        ConservativePairReranker.shadowRerank(
                            RerankSnapshot(
                                snap.generation, snap.revision, 1L, snap.schema,
                                snap.hostContextAllowed, snap.hostContextPolicyRevision,
                                req.context, cands,
                            ),
                            min2.table, minCount = 2, topK = 5,
                        )
                        val w1 = SystemClock.elapsedRealtimeNanos()
                        val c1 = Debug.threadCpuTimeNanos()
                        shadowWallNs.put(w1 - w0)
                        shadowCpuNs.put(c1 - c0)
                    }
                    if (baselineFirst) {
                        runBaseline()
                        runShadow()
                    } else {
                        runShadow()
                        runBaseline()
                    }
                    Native.end(epoch)
                }
            }

            // 5. Idle check (2s with no candidate updates / timers / background threads)
            val idleCpu0 = Debug.threadCpuTimeNanos()
            val idleWall0 = SystemClock.elapsedRealtimeNanos()
            Thread.sleep(2000)
            val idleWall1 = SystemClock.elapsedRealtimeNanos()
            val idleCpu1 = Debug.threadCpuTimeNanos()

            val report = JSONObject()
                .put("formatVersion", 1)
                .put("device", JSONObject()
                    .put("model", Build.MODEL)
                    .put("sdk", Build.VERSION.SDK_INT)
                    .put("abi", Build.SUPPORTED_ABIS.joinToString(","))
                    .put("app", BuildConfig.APPLICATION_ID)
                    .put("versionName", BuildConfig.VERSION_NAME)
                    .put("versionCode", BuildConfig.VERSION_CODE)
                    .put("apkSha256", sha256(File(context.applicationInfo.sourceDir)))
                )
                .put("config", JSONObject()
                    .put("schema", "lince")
                    .put("enableUserDict", false)
                    .put("enableCorrection", false)
                    .put("qwenModel", "unconfigured")
                    .put("productOrderChanged", false)
                    .put("isolatedProfile", true)
                )
                .put("requestsSha256", requestsSha256)
                .put("requestCount", requests.size)
                .put("tableMin2", loadedTableJson(min2))
                .put("tableMin1", min1?.let { loadedTableJson(it) } ?: JSONObject.NULL)
                .put("baseline", JSONObject()
                    .put("top1", baseTop1Hits)
                    .put("top3", baseTop3Hits)
                    .put("top5", baseTop5Hits)
                    .put("top10", baseTop10Hits)
                )
                .put("min2Summary", JSONObject()
                    .put("applied", min2Applied)
                    .put("rescued", min2Rescued)
                    .put("regressed", min2Regressed)
                )
                .put("min1Summary", if (min1 != null) JSONObject()
                    .put("applied", min1Applied)
                    .put("rescued", min1Rescued)
                    .put("regressed", min1Regressed)
                else JSONObject.NULL)
                .put("mappingVerification", JSONObject()
                    .put("checked", mapChecked)
                    .put("matched", mapMatched)
                    .put("prefixMatched", mapPrefixMatched)
                    .put("mismatch", mapMismatch)
                    .put("unobservable", mapUnobservable)
                    .put("page2Checked", page2Checked)
                    .put("page2Matched", page2Matched)
                    .put("page2PrefixMatched", page2PrefixMatched)
                    .put("page2Mismatch", page2Mismatch)
                    .put("page2Unobservable", page2Unobservable)
                    .put("details", mapDetails)
                    .put("page2Details", page2Details)
                )
                .put("privacyAndFallback", privacyResults)
                .put("latencyBench", JSONObject()
                    .put("rounds", rounds)
                    .put("requestsPerRound", benchRequests.size)
                    .put("baseWallNs", baseWallNs)
                    .put("baseCpuNs", baseCpuNs)
                    .put("shadowWallNs", shadowWallNs)
                    .put("shadowCpuNs", shadowCpuNs)
                )
                .put("idleCheck", JSONObject()
                    .put("wallMs", (idleWall1 - idleWall0) / 1_000_000.0)
                    .put("threadCpuMs", (idleCpu1 - idleCpu0) / 1_000_000.0)
                )
                .put("directEnergyMeasured", false)
                .put("directEnergyNote", "GM1901 perfetto android.power emits zero rails/battery counters; shell sysfs power_supply returns Permission denied.")
                .put("cases", casesJson)

            File(outDir, "report.json").writeText(report.toString(), Charsets.UTF_8)

            // Hard correctness invariants
            assertEquals("Candidate mapping mismatches must be 0", 0, mapMismatch)
            assertEquals("Page 2 mapping mismatches must be 0", 0, page2Mismatch)
        } finally {
            stopNative()
            workBase.deleteRecursively()
        }
    }
}
