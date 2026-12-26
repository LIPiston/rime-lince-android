/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import android.os.Debug
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.core.engine.RimeEngineSelection
import org.fcitx.fcitx5.android.core.engine.RimeEngineStore
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * End-to-end real-device verification for the opt-in LCP1 binary pair table and
 * DirectRimeBackend's default-OFF context reranking interactive paths:
 * toggle OFF baseline, click (selectionTarget), Space, digit keys 1/2,
 * expanded/paged getCandidates(offset, limit), cancel/retype, and privacy fallback.
 *
 * Uses a disposable profile and restores previous profile & toggle state in @After.
 */
@RunWith(AndroidJUnit4::class)
class ContextPairRerankDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val connection by lazy { FcitxDaemon.connect(javaClass.name) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val commits = Channel<String>(Channel.UNLIMITED)
    private val profile = "a2-ui-test-${System.currentTimeMillis()}"
    private var previousProfile = "rime"
    private var previousToggle = false
    private var previousPersonalToggle = false
    private var previousNeuralToggle = false
    private var previousCorrection = false
    private var profileCreated = false
    private var profileSelected = false
    private var daemonConnected = false
    private var prefsCaptured = false

    private fun copyBundledRimeData(directory: File) {
        fun copy(path: String, target: File) {
            val children = context.assets.list(path).orEmpty()
            if (children.isEmpty()) {
                context.assets.open(path).use { input -> target.outputStream().use { input.copyTo(it) } }
            } else {
                check(target.isDirectory || target.mkdirs())
                children.forEach { copy("$path/$it", File(target, it)) }
            }
        }
        copy("bundled/rime-lince/data", directory)
    }

    private fun usedJavaHeap(): Long {
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    @Before
    fun prepare(): Unit = runBlocking {
        assertEquals(BuildConfig.APPLICATION_ID, context.packageName)
        require(RimeEngineStore.repository(context).state().active == RimeEngineSelection.Builtin) {
            "Requires built-in engine"
        }
        previousToggle = AppPrefs.getInstance().internal.contextPairRerankEnabled.getValue()
        previousPersonalToggle = AppPrefs.getInstance().internal.personalContextPreferenceEnabled.getValue()
        previousNeuralToggle = AppPrefs.getInstance().internal.neuralRerankEnabled.getValue()
        previousCorrection = AppPrefs.getInstance().keyboard.autoCorrection.getValue()
        prefsCaptured = true
        AppPrefs.getInstance().internal.contextPairRerankEnabled.setValue(false)
        AppPrefs.getInstance().internal.personalContextPreferenceEnabled.setValue(false)
        AppPrefs.getInstance().internal.neuralRerankEnabled.setValue(false)
        AppPrefs.getInstance().keyboard.autoCorrection.setValue(false)

        connection
        daemonConnected = true
        connection.runOnReady {
            previousProfile = getAddonSubConfig("rime", "profile-manager")["Current"].value
            setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(RawConfig("Action", "create"), RawConfig("Name", profile))))
            profileCreated = true
        }
        val dir = File(context.getExternalFilesDir(null), "data/$profile")
        copyBundledRimeData(dir)
        File(dir, "lince.custom.yaml").writeText(
            """
            patch:
              translator/enable_user_dict: false
              translator/enable_correction: false
            """.trimIndent() + "\n"
        )
        connection.runOnReady {
            setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(RawConfig("Action", "switch"), RawConfig("Name", profile))))
            profileSelected = true
            setImConfig("rime", RawConfig(arrayOf(RawConfig("PreeditMode", "No"))))
            setCapFlags(CapabilityFlags.DefaultFlags)
        }
        val flow = connection.runImmediately { eventFlow }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            flow.collect { ev ->
                if (FcitxDaemon.isCurrentInputSession(ev.inputSession) && ev is FcitxEvent.CommitStringEvent) {
                    commits.send(ev.data.text)
                }
            }
        }
    }

    @After
    fun cleanup(): Unit = runBlocking {
        scope.cancel()
        if (prefsCaptured) {
            AppPrefs.getInstance().internal.contextPairRerankEnabled.setValue(previousToggle)
            AppPrefs.getInstance().internal.personalContextPreferenceEnabled.setValue(previousPersonalToggle)
            AppPrefs.getInstance().internal.neuralRerankEnabled.setValue(previousNeuralToggle)
            AppPrefs.getInstance().keyboard.autoCorrection.setValue(previousCorrection)
        }
        if (!daemonConnected) return@runBlocking
        try {
            connection.runOnReady {
                if (profileSelected) runCatching {
                    setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(
                        RawConfig("Action", "switch"), RawConfig("Name", previousProfile))))
                }
                if (profileCreated) runCatching {
                    setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(
                        RawConfig("Action", "delete"), RawConfig("Name", profile))))
                }
            }
        } finally {
            FcitxDaemon.disconnect(javaClass.name)
            daemonConnected = false
        }
    }

    private suspend fun drainChannels() {
        while (commits.tryReceive().isSuccess) Unit
    }

    private fun visibleCandidates(): Array<CandidateWord> = connection.runImmediately {
        when (val ev = candidateEventCached) {
            is FcitxEvent.PagedCandidateEvent -> ev.data.candidates
            is FcitxEvent.CandidateListEvent -> ev.data.candidates
            else -> emptyArray()
        }
    }

    private suspend fun awaitCommit(): String = withTimeout(5_000) { commits.receive() }

    private suspend fun beginAndType(
        raw: String,
        hostCtxText: String?,
        noLearning: Boolean = false,
        expectedAnyCandidate: String? = null,
    ): Pair<Long, Array<CandidateWord>> {
        drainChannels()
        val session = connection.runOnReady {
            setCapFlags(
                if (noLearning) CapabilityFlags(CapabilityFlag.Sensitive.flag)
                else CapabilityFlags.DefaultFlags
            )
            val s = invalidateInputSession()
            startInputSession(s, "a2.ui.test")
            setRimeOption("ascii_mode", false)
            s
        }
        val perm = connection.runOnReady {
            getCandidates(0, 1)
            hostContextPermission
        }
        if (hostCtxText != null && perm.allowed && perm.inputSession == session) {
            connection.runOnReady {
                setHostContext(
                    HostContextSnapshot(
                        inputSession = session,
                        editorSession = 1,
                        composition = 1L,
                        cursor = hostCtxText.length,
                        text = hostCtxText,
                        permissionRevision = perm.policyRevision,
                    )
                )
            }
        }
        connection.runOnReady {
            for (ch in raw) {
                sendKey(ch, KeyState.Virtual.state)
                sendKey(ch, KeyState.Virtual.state, up = true)
            }
            getCandidates(0, 1)
        }
        var current = emptyArray<CandidateWord>()
        withTimeout(10_000) {
            while (true) {
                current = visibleCandidates()
                if (current.size >= 2 && (expectedAnyCandidate == null || current.any { it.text == expectedAnyCandidate })) {
                    break
                }
                kotlinx.coroutines.delay(25)
            }
        }
        return session to current
    }

    @Test
    fun verifyLcp1LoadAndAllInteractivePaths(): Unit = runBlocking {
        // 1. Measure cold load of bundled LCP1 binary table directly on ART
        Runtime.getRuntime().gc()
        Thread.yield()
        val heapBefore = usedJavaHeap()
        val cpu0 = Debug.threadCpuTimeNanos()
        val wall0 = SystemClock.elapsedRealtimeNanos()
        val bytes = context.assets.open(ConservativePairTable.ASSET_PATH).use { it.readBytes() }
        val table = requireNotNull(ConservativePairTable.parse(bytes))
        val wall1 = SystemClock.elapsedRealtimeNanos()
        val cpu1 = Debug.threadCpuTimeNanos()
        val heapAfter = usedJavaHeap()
        assertEquals(2, table.minCount)
        assertTrue(table.lookup("不动产", "登记") >= 2)
        val loadWallMs = (wall1 - wall0) / 1_000_000.0
        val loadCpuMs = (cpu1 - cpu0) / 1_000_000.0
        val loadHeapBytes = (heapAfter - heapBefore).coerceAtLeast(0L)
        android.util.Log.i(
            "A2Lcp1Bench",
            "bytes=${bytes.size} contexts=${table.contextCount} pairs=${table.pairCount} wallMs=$loadWallMs cpuMs=$loadCpuMs heapDeltaBytes=$loadHeapBytes"
        )

        fun step(msg: String) = android.util.Log.i("A2UiStep", msg)

        // 2. Toggle OFF: exact original Rime order ("等级" #0) and Space commits "等级"
        step("2-off")
        AppPrefs.getInstance().internal.contextPairRerankEnabled.setValue(false)
        val (_, offCands) = beginAndType("dengji", "不动产", expectedAnyCandidate = "等级")
        assertEquals("Toggle OFF must keep native order", "等级", offCands[0].text)
        connection.runOnReady { sendKey(32, KeyState.Virtual.state); sendKey(32, KeyState.Virtual.state, up = true) }
        assertEquals("等级", awaitCommit())

        // 3. Toggle ON: inline candidates reordered ("登记" #0, "等级" #1) with true global nativeIndex
        step("3-on-click0")
        AppPrefs.getInstance().internal.contextPairRerankEnabled.setValue(true)
        val (_, onCands) = beginAndType("dengji", "不动产", expectedAnyCandidate = "登记")
        assertEquals("Toggle ON must promote 登记 to #0", "登记", onCands[0].text)
        assertEquals("Toggle ON must keep 等级 at #1", "等级", onCands[1].text)
        val target0 = requireNotNull(onCands[0].selectionTarget)
        val target1 = requireNotNull(onCands[1].selectionTarget)
        assertTrue("Reordered target0 must use global nativeIndex", target0.global)
        assertTrue("Reordered target1 must use global nativeIndex", target1.global)
        assertFalse("Reordered targets must differ", target0.index == target1.index)

        // 3a. Click via selectionTarget on display #0 -> commits "登记"
        val clicked0 = connection.runOnReady { selectCandidateIfCurrent(target0.index, target0.global, target0.context) }
        assertTrue(clicked0)
        assertEquals("登记", awaitCommit())

        // 3b. Click via selectionTarget on display #1 -> commits "等级"
        step("3b-click1")
        val (_, click1Cands) = beginAndType("dengji", "不动产", expectedAnyCandidate = "登记")
        val t1 = requireNotNull(click1Cands[1].selectionTarget)
        assertEquals("等级", click1Cands[1].text)
        val clicked1 = connection.runOnReady { selectCandidateIfCurrent(t1.index, t1.global, t1.context) }
        assertTrue(clicked1)
        assertEquals("等级", awaitCommit())

        // 3c. Virtual Space key commits displayed #0 ("登记"), NOT native #0 ("等级")
        step("3c-space-virtual")
        val (_, spaceCands) = beginAndType("dengji", "不动产", expectedAnyCandidate = "登记")
        assertEquals("登记", spaceCands[0].text)
        connection.runOnReady { sendKey(32, KeyState.Virtual.state); sendKey(32, KeyState.Virtual.state, up = true) }
        assertEquals("Space must commit reranked #0", "登记", awaitCommit())

        // 3c2. Down arrow highlights displayed #1 ("等级"); Space must commit "等级", NOT "登记" (P1 #1 regression)
        step("3c2-down-space-highlighted")
        val (_, hlCands) = beginAndType("dengji", "不动产", expectedAnyCandidate = "登记")
        assertEquals("登记", hlCands[0].text)
        assertEquals("等级", hlCands[1].text)
        connection.runOnReady { sendKey(0xff54, 0U); sendKey(0xff54, 0U, up = true) } // Down
        connection.runOnReady { sendKey(32, 0U); sendKey(32, 0U, up = true) } // Space
        assertEquals("Down+Space must commit highlighted displayed #1", "等级", awaitCommit())

        // 3c3. NumLock (0x10) Space must still map through activeRerankMap to displayed #0 ("登记") (P1 #2 regression)
        step("3c3-numlock-space")
        val (_, numCands) = beginAndType("dengji", "不动产", expectedAnyCandidate = "登记")
        assertEquals("登记", numCands[0].text)
        connection.runOnReady { sendKey(32, 0x10U); sendKey(32, 0x10U, up = true) }
        assertEquals("NumLock+Space must commit reranked #0", "登记", awaitCommit())

        // 3d. Digit key '1' (virtual) commits "登记", digit key '2' (hardware 0U) commits "等级"
        step("3d-digits")
        val (_, d1Cands) = beginAndType("dengji", "不动产", expectedAnyCandidate = "登记")
        assertEquals("登记", d1Cands[0].text)
        connection.runOnReady { sendKey('1'.code, KeyState.Virtual.state); sendKey('1'.code, KeyState.Virtual.state, up = true) }
        assertEquals("Digit 1 must commit reranked #0", "登记", awaitCommit())

        val (_, d2Cands) = beginAndType("dengji", "不动产", expectedAnyCandidate = "登记")
        assertEquals("等级", d2Cands[1].text)
        connection.runOnReady { sendKey('2'.code); sendKey('2'.code, up = true) }
        assertEquals("Digit 2 must commit reranked #1", "等级", awaitCommit())

        // 3e. Expanded / paged getCandidates(offset, limit) matches Top-5 and preserves untouched tail
        step("3e-paging")
        val (_, pageCands) = beginAndType("dengji", "不动产", expectedAnyCandidate = "登记")
        assertEquals("登记", pageCands[0].text)
        val all10 = connection.runOnReady { getCandidates(0, 10) }
        assertTrue(all10.size >= 8)
        assertEquals("登记", all10[0].text)
        assertEquals("等级", all10[1].text)
        val slice2to5 = connection.runOnReady { getCandidates(2, 3) }
        assertEquals(all10.slice(2 until 5).map { it.text }, slice2to5.map { it.text })
        val tail5to10 = connection.runOnReady { getCandidates(5, 5) }
        assertEquals(all10.slice(5 until 10).map { it.text }, tail5to10.map { it.text })
        val tailTarget = requireNotNull(tail5to10[0].selectionTarget)
        assertEquals(5, tailTarget.index)
        assertTrue(tailTarget.global)
        // Select page-2 candidate via its selectionTarget
        val expectedTailText = tail5to10[0].text
        assertTrue(connection.runOnReady { selectCandidateIfCurrent(tailTarget.index, tailTarget.global, tailTarget.context) })
        assertEquals(expectedTailText, awaitCommit())

        // 3f. Cancel (Escape) clears active rerank and subsequent input with unknown context keeps baseline
        step("3f-cancel-unknown")
        val (_, cancelCands) = beginAndType("dengji", "不动产", expectedAnyCandidate = "登记")
        assertEquals("登记", cancelCands[0].text)
        connection.runOnReady { sendKey(0xff1b, KeyState.Virtual.state); sendKey(0xff1b, KeyState.Virtual.state, up = true) } // Escape
        val (_, unknownCands) = beginAndType("dengji", "绝不存在的前文", expectedAnyCandidate = "等级")
        assertEquals("Unknown context must fall back to native #0", "等级", unknownCands[0].text)
        connection.runOnReady { sendKey(32, KeyState.Virtual.state); sendKey(32, KeyState.Virtual.state, up = true) }
        assertEquals("等级", awaitCommit())

        // 3g. Privacy exclusion (Sensitive): must never rerank
        step("3g-privacy")
        val (_, privCands) = beginAndType("dengji", "不动产", noLearning = true, expectedAnyCandidate = "等级")
        assertEquals("Sensitive must deny context reranking", "等级", privCands[0].text)
        connection.runOnReady { sendKey(32, KeyState.Virtual.state); sendKey(32, KeyState.Virtual.state, up = true) }
        assertEquals("等级", awaitCommit())

        // 3h. Toggle back OFF while running: immediately restores baseline order
        step("3h-back-off")
        AppPrefs.getInstance().internal.contextPairRerankEnabled.setValue(false)
        val (_, backOffCands) = beginAndType("dengji", "不动产", expectedAnyCandidate = "等级")
        assertEquals("Toggle back OFF must restore native #0", "等级", backOffCands[0].text)
        step("ALL-PASSED")
    }

    @Test
    fun runRootPowerPerfWorkload(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("mode") ?: "off"
        val enabled = mode == "on"
        val loops = args.getString("loops")?.toIntOrNull()?.coerceIn(1, 100) ?: 20
        val idleSeconds = args.getString("idleSeconds")?.toIntOrNull()?.coerceIn(0, 60) ?: 0
        val paceMs = args.getString("paceMs")?.toLongOrNull()?.coerceIn(0L, 500L) ?: 10L
        val outFile = File(context.cacheDir, "a2-power-perf-$mode.json")

        val phrases = listOf(
            "不动产" to "dengji",
            "二十一" to "shiji",
            "周边" to "jingdian",
            "老字号" to "canguan",
            "地址" to "zainali",
            "比较喜欢" to "nabu",
            "绝不存在" to "nihao",
            "你好" to "shijie",
            "今天" to "tianqi",
            "我们" to "yiqi",
        )

        AppPrefs.getInstance().internal.contextPairRerankEnabled.setValue(enabled)

        // Warm-up (also triggers lazy LCP1 load when enabled so active window measures steady state
        // AND separately record coldLoadMs before warmup if enabled).
        val coldStartNs = SystemClock.elapsedRealtimeNanos()
        beginAndType("dengji", "不动产", expectedAnyCandidate = if (enabled) "登记" else "等级")
        connection.runOnReady { sendKey(32, KeyState.Virtual.state); sendKey(32, KeyState.Virtual.state, up = true) }
        awaitCommit()
        val coldFirstPhraseMs = (SystemClock.elapsedRealtimeNanos() - coldStartNs) / 1_000_000.0
        for ((ctx, raw) in phrases.take(3)) {
            beginAndType(raw, ctx)
            connection.runOnReady { sendKey(32, KeyState.Virtual.state); sendKey(32, KeyState.Virtual.state, up = true) }
            awaitCommit()
        }

        val phaseFile = File(context.cacheDir, "a2-power-phase")
        val gcCount0 = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: -1L
        val gcTime0 = Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull() ?: -1L
        val pssBeforeKb = Debug.getPss()
        val javaHeapBefore = usedJavaHeap()
        val nativeHeapBefore = Debug.getNativeHeapAllocatedSize()
        val procCpu0 = android.os.Process.getElapsedCpuTime()
        val wall0 = SystemClock.elapsedRealtimeNanos()
        val compWallNs = org.json.JSONArray()
        val keyWallNs = org.json.JSONArray()
        var rescuedCommits = 0
        var totalCompositions = 0
        var totalKeys = 0

        if (idleSeconds > 0) {
            phaseFile.writeText("IDLE_START ${SystemClock.elapsedRealtimeNanos()}\n")
            android.util.Log.i("A2PowerPhase", "IDLE_START mode=$mode pid=${android.os.Process.myPid()}")
            kotlinx.coroutines.delay(idleSeconds * 1000L)
            android.util.Log.i("A2PowerPhase", "IDLE_END mode=$mode pid=${android.os.Process.myPid()}")
            phaseFile.writeText("IDLE_END ${SystemClock.elapsedRealtimeNanos()}\n")
        } else {
            phaseFile.writeText("WORKLOAD_START ${SystemClock.elapsedRealtimeNanos()}\n")
            android.util.Log.i("A2PowerPhase", "WORKLOAD_START mode=$mode loops=$loops pid=${android.os.Process.myPid()}")
            for (loop in 0 until loops) {
                for ((ctx, raw) in phrases) {
                    drainChannels()
                    val tComp0 = SystemClock.elapsedRealtimeNanos()
                    val session = connection.runOnReady {
                        setCapFlags(CapabilityFlags.DefaultFlags)
                        val s = invalidateInputSession()
                        startInputSession(s, "a2.power.test")
                        setRimeOption("ascii_mode", false)
                        s
                    }
                    val perm = connection.runOnReady {
                        getCandidates(0, 1)
                        hostContextPermission
                    }
                    if (perm.allowed && perm.inputSession == session) {
                        connection.runOnReady {
                            setHostContext(
                                HostContextSnapshot(
                                    inputSession = session,
                                    editorSession = 1,
                                    composition = 1L,
                                    cursor = ctx.length,
                                    text = ctx,
                                    permissionRevision = perm.policyRevision,
                                )
                            )
                        }
                    }
                    for (ch in raw) {
                        val tk0 = SystemClock.elapsedRealtimeNanos()
                        connection.runOnReady {
                            sendKey(ch, KeyState.Virtual.state)
                            sendKey(ch, KeyState.Virtual.state, up = true)
                            getCandidates(0, 1)
                        }
                        val tk1 = SystemClock.elapsedRealtimeNanos()
                        keyWallNs.put(tk1 - tk0)
                        totalKeys++
                        if (paceMs > 0) kotlinx.coroutines.delay(paceMs)
                    }
                    connection.runOnReady {
                        sendKey(32, KeyState.Virtual.state)
                        sendKey(32, KeyState.Virtual.state, up = true)
                    }
                    val committed = awaitCommit()
                    val tComp1 = SystemClock.elapsedRealtimeNanos()
                    compWallNs.put(tComp1 - tComp0)
                    totalCompositions++
                    if (ctx == "不动产" && committed == "登记") rescuedCommits++
                    if (ctx == "二十一" && committed == "世纪") rescuedCommits++
                    if (ctx == "周边" && committed == "景点") rescuedCommits++
                    if (ctx == "老字号" && committed == "餐馆") rescuedCommits++
                }
            }
            android.util.Log.i("A2PowerPhase", "WORKLOAD_END mode=$mode pid=${android.os.Process.myPid()}")
            phaseFile.writeText("WORKLOAD_END ${SystemClock.elapsedRealtimeNanos()}\n")
        }

        val wall1 = SystemClock.elapsedRealtimeNanos()
        val procCpu1 = android.os.Process.getElapsedCpuTime()
        val gcCount1 = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: -1L
        val gcTime1 = Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull() ?: -1L
        val pssAfterKb = Debug.getPss()
        val javaHeapAfter = usedJavaHeap()
        val nativeHeapAfter = Debug.getNativeHeapAllocatedSize()

        val result = org.json.JSONObject()
            .put("mode", mode)
            .put("enabled", enabled)
            .put("loops", loops)
            .put("idleSeconds", idleSeconds)
            .put("paceMs", paceMs)
            .put("pid", android.os.Process.myPid())
            .put("coldFirstPhraseMs", coldFirstPhraseMs)
            .put("wallMs", (wall1 - wall0) / 1_000_000.0)
            .put("processCpuMs", procCpu1 - procCpu0)
            .put("totalCompositions", totalCompositions)
            .put("totalKeys", totalKeys)
            .put("rescuedCommits", rescuedCommits)
            .put("pssBeforeKb", pssBeforeKb)
            .put("pssAfterKb", pssAfterKb)
            .put("javaHeapBeforeBytes", javaHeapBefore)
            .put("javaHeapAfterBytes", javaHeapAfter)
            .put("nativeHeapBeforeBytes", nativeHeapBefore)
            .put("nativeHeapAfterBytes", nativeHeapAfter)
            .put("gcCountDelta", if (gcCount0 >= 0 && gcCount1 >= 0) gcCount1 - gcCount0 else -1L)
            .put("gcTimeMsDelta", if (gcTime0 >= 0 && gcTime1 >= 0) gcTime1 - gcTime0 else -1L)
            .put("compWallNs", compWallNs)
            .put("keyWallNs", keyWallNs)
        outFile.writeText(result.toString(), Charsets.UTF_8)
        android.util.Log.i("A2PowerPhase", "SAVED ${outFile.absolutePath} rescued=$rescuedCommits wallMs=${(wall1-wall0)/1e6} cpuMs=${procCpu1-procCpu0} pssKb=$pssAfterKb")
    }
}
