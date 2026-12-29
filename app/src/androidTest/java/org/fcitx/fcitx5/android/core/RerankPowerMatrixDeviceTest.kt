/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import android.content.Context
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnit4
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.core.engine.RimeEngineSelection
import org.fcitx.fcitx5.android.core.engine.RimeEngineStore
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Multi-scenario root-assisted power & performance matrix on a real device.
 *
 * Supports toggling:
 *   - `lcp1`: true/false (static LCP1 table)
 *   - `personal`: true/false (personal context preference store)
 *   - `loops`: repetition count of the 10-phrase workload
 *   - `paceMs`: inter-key delay in milliseconds
 *   - `idleSeconds`: >0 runs an idle standby measurement instead of typing
 *
 * Saves and restores all preferences, personal pairs.tsv, and active Rime profile.
 */
@RunWith(AndroidJUnit4::class)
class RerankPowerMatrixDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val connection by lazy { FcitxDaemon.connect(javaClass.name) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val commits = Channel<String>(Channel.UNLIMITED)
    private val profile = "pwr-matrix-${System.currentTimeMillis()}"

    private var previousProfile = "rime"
    private var prevLcp1 = false
    private var prevPersonal = false
    private var prevCorrection = false
    private var profileCreated = false
    private var profileSelected = false
    private var daemonConnected = false
    private var prefsCaptured = false
    private var pairsBackupFile: File? = null
    private var pairsExisted = false
    private var wakeLock: PowerManager.WakeLock? = null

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

    @Suppress("DEPRECATION")
    @Before
    fun prepare(): Unit = runBlocking {
        assertEquals(BuildConfig.APPLICATION_ID, context.packageName)
        require(RimeEngineStore.repository(context).state().active == RimeEngineSelection.Builtin) {
            "Requires built-in engine"
        }

        // Keep screen awake at current dim brightness without mutating global settings.
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK or PowerManager.ON_AFTER_RELEASE, "lince:pwr-matrix").apply {
            acquire(10 * 60 * 1000L)
        }

        // Backup personal pairs.tsv so test runs never pollute user data.
        val pairsFile = File(context.noBackupFilesDir, "personal-context-prefs/pairs.tsv")
        pairsExisted = pairsFile.isFile
        if (pairsExisted) {
            val bak = File(context.cacheDir, "pairs.tsv.pwr-bak")
            pairsFile.copyTo(bak, overwrite = true)
            pairsBackupFile = bak
        }

        val internal = AppPrefs.getInstance().internal
        prevLcp1 = internal.contextPairRerankEnabled.getValue()
        prevPersonal = internal.personalContextPreferenceEnabled.getValue()
        prevCorrection = AppPrefs.getInstance().keyboard.autoCorrection.getValue()
        prefsCaptured = true

        internal.contextPairRerankEnabled.setValue(false)
        internal.personalContextPreferenceEnabled.setValue(false)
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
            val internal = AppPrefs.getInstance().internal
            internal.contextPairRerankEnabled.setValue(prevLcp1)
            internal.personalContextPreferenceEnabled.setValue(prevPersonal)
            AppPrefs.getInstance().keyboard.autoCorrection.setValue(prevCorrection)
        }
        // Restore original personal pairs.tsv
        val pairsFile = File(context.noBackupFilesDir, "personal-context-prefs/pairs.tsv")
        val bak = pairsBackupFile
        if (bak != null && bak.isFile) {
            pairsFile.parentFile?.mkdirs()
            bak.copyTo(pairsFile, overwrite = true)
            bak.delete()
        } else if (!pairsExisted && pairsFile.isFile) {
            pairsFile.delete()
        }
        if (daemonConnected) {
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
        wakeLock?.let { if (it.isHeld) it.release() }
    }

    private suspend fun drainChannels() {
        while (commits.tryReceive().isSuccess) Unit
    }

    private suspend fun awaitCommit(): String = withTimeout(5_000) { commits.receive() }

    private suspend fun typePhrase(ctx: String, raw: String, paceMs: Long, keyWallNs: JSONArray?): String {
        drainChannels()
        val session = connection.runOnReady {
            setCapFlags(CapabilityFlags.DefaultFlags)
            val s = invalidateInputSession()
            startInputSession(s, "lince.power.matrix")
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
            }
            val tk1 = SystemClock.elapsedRealtimeNanos()
            keyWallNs?.put(tk1 - tk0)
            if (paceMs > 0) delay(paceMs)
        }
        connection.runOnReady {
            sendKey(32, KeyState.Virtual.state)
            sendKey(32, KeyState.Virtual.state, up = true)
        }
        return awaitCommit()
    }

    private data class Scenario(
        val tag: String,
        val group: String,
        val mode: String,
        val lcp1: Boolean,
        val personal: Boolean,
        val loops: Int,
        val paceMs: Long,
        val idleSeconds: Int,
    )

    @Test
    fun runFullMatrix(): Unit = runBlocking {
        val scenarios = listOf(
            Scenario("norm_off_1", "normal", "all_off", false, false, 3, 80, 0),
            Scenario("norm_pairs", "normal", "lcp1_only", true, false, 3, 80, 0),
            Scenario("norm_personal", "normal", "lcp1_personal", true, true, 3, 80, 0),
            Scenario("norm_off_2", "normal", "all_off", false, false, 3, 80, 0),
            Scenario("fast_off", "fast", "all_off", false, false, 6, 10, 0),
            Scenario("fast_pairs", "fast", "lcp1_only", true, false, 6, 10, 0),
            Scenario("idle_off", "idle", "all_off", false, false, 1, 80, 12),
            Scenario("idle_pairs", "idle", "lcp1_only", true, false, 1, 80, 12),
        )

        val phrases = listOf(
            "不动产" to "dengji",     // LCP1: 登记
            "二十一" to "shiji",      // LCP1: 世纪
            "周边" to "jingdian",     // LCP1: 景点
            "老字号" to "canguan",    // LCP1: 餐馆
            "地址" to "zainali",
            "你好" to "shijie",
            "今天" to "tianqi",
            "我们" to "yiqi",
        )

        val internal = AppPrefs.getInstance().internal
        val phaseFile = File(context.cacheDir, "pwr-matrix-phase")
        val results = JSONArray()

        for (sc in scenarios) {
            internal.contextPairRerankEnabled.setValue(sc.lcp1)
            internal.personalContextPreferenceEnabled.setValue(sc.personal)

            // Cold load / warm-up
            val coldStartNs = SystemClock.elapsedRealtimeNanos()
            typePhrase("制作成本", "gaoda", paceMs = 60L, keyWallNs = null)
            typePhrase("不动产", "dengji", paceMs = 60L, keyWallNs = null)
            val coldWarmupMs = (SystemClock.elapsedRealtimeNanos() - coldStartNs) / 1_000_000.0
            delay(200L)

            val gcCount0 = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: -1L
            val gcTime0 = Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull() ?: -1L
            val pssBeforeKb = Debug.getPss()
            val javaHeapBefore = usedJavaHeap()
            val nativeHeapBefore = Debug.getNativeHeapAllocatedSize()
            val procCpu0 = Process.getElapsedCpuTime()
            val wall0 = SystemClock.elapsedRealtimeNanos()
            val compWallNs = JSONArray()
            val keyWallNs = JSONArray()
            var lcp1Rescued = 0
            var totalCompositions = 0
            var totalKeys = 0

            phaseFile.writeText("${sc.tag}\n")
            if (sc.idleSeconds > 0) {
                delay(sc.idleSeconds * 1000L)
            } else {
                for (loop in 0 until sc.loops) {
                    for ((ctx, raw) in phrases) {
                        val t0 = SystemClock.elapsedRealtimeNanos()
                        val committed = typePhrase(ctx, raw, sc.paceMs, keyWallNs)
                        val t1 = SystemClock.elapsedRealtimeNanos()
                        compWallNs.put(t1 - t0)
                        totalCompositions++
                        totalKeys += raw.length
                        if ((ctx == "不动产" && committed == "登记") ||
                            (ctx == "二十一" && committed == "世纪") ||
                            (ctx == "周边" && committed == "景点") ||
                            (ctx == "老字号" && committed == "餐馆")
                        ) lcp1Rescued++
                    }
                }
            }
            phaseFile.writeText("COOLDOWN\n")

            val wall1 = SystemClock.elapsedRealtimeNanos()
            val procCpu1 = Process.getElapsedCpuTime()
            val gcCount1 = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: -1L
            val gcTime1 = Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull() ?: -1L
            val pssAfterKb = Debug.getPss()
            val javaHeapAfter = usedJavaHeap()
            val nativeHeapAfter = Debug.getNativeHeapAllocatedSize()

            val obj = JSONObject()
                .put("tag", sc.tag)
                .put("group", sc.group)
                .put("mode", sc.mode)
                .put("lcp1", sc.lcp1)
                .put("personal", sc.personal)
                .put("loops", sc.loops)
                .put("paceMs", sc.paceMs)
                .put("idleSeconds", sc.idleSeconds)
                .put("coldWarmupMs", coldWarmupMs)
                .put("wallMs", (wall1 - wall0) / 1_000_000.0)
                .put("processCpuMs", procCpu1 - procCpu0)
                .put("totalCompositions", totalCompositions)
                .put("totalKeys", totalKeys)
                .put("lcp1Rescued", lcp1Rescued)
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
            results.put(obj)
            File(context.cacheDir, "pwr-matrix-all.json").writeText(results.toString(), Charsets.UTF_8)
            android.util.Log.i(
                "PwrMatrix",
                "${sc.tag} wall=${(wall1 - wall0) / 1_000_000} cpu=${procCpu1 - procCpu0} " +
                    "pss=$pssAfterKb rescued=$lcp1Rescued"
            )
            delay(1500L)
        }
    }

    @Test
    fun runCase(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val tag = args.getString("tag") ?: "case"
        val lcp1 = args.getString("lcp1")?.toBooleanStrictOrNull() ?: false
        val personal = args.getString("personal")?.toBooleanStrictOrNull() ?: false
        val loops = args.getString("loops")?.toIntOrNull()?.coerceIn(1, 100) ?: 5
        val paceMs = args.getString("paceMs")?.toLongOrNull()?.coerceIn(0L, 500L) ?: 80L
        val idleSeconds = args.getString("idleSeconds")?.toIntOrNull()?.coerceIn(0, 60) ?: 0
        val outFile = File(context.cacheDir, "pwr-matrix-$tag.json")

        val phrases = listOf(
            "不动产" to "dengji",     // LCP1: 登记
            "二十一" to "shiji",      // LCP1: 世纪
            "周边" to "jingdian",     // LCP1: 景点
            "老字号" to "canguan",    // LCP1: 餐馆
            "地址" to "zainali",
            "你好" to "shijie",
            "今天" to "tianqi",
            "我们" to "yiqi",
        )

        val internal = AppPrefs.getInstance().internal
        internal.contextPairRerankEnabled.setValue(lcp1)
        internal.personalContextPreferenceEnabled.setValue(personal)

        // Warm-up and lazy static pair-table load measurement.
        val coldStartNs = SystemClock.elapsedRealtimeNanos()
        typePhrase("制作成本", "gaoda", paceMs = 60L, keyWallNs = null)
        typePhrase("不动产", "dengji", paceMs = 60L, keyWallNs = null)
        val coldFirstTwoMs = (SystemClock.elapsedRealtimeNanos() - coldStartNs) / 1_000_000.0
        typePhrase("年轻", "paozhe", paceMs = 60L, keyWallNs = null)

        val phaseFile = File(context.cacheDir, "pwr-matrix-phase")
        val gcCount0 = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: -1L
        val gcTime0 = Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull() ?: -1L
        val pssBeforeKb = Debug.getPss()
        val javaHeapBefore = usedJavaHeap()
        val nativeHeapBefore = Debug.getNativeHeapAllocatedSize()
        val procCpu0 = Process.getElapsedCpuTime()
        val wall0 = SystemClock.elapsedRealtimeNanos()
        val compWallNs = JSONArray()
        val keyWallNs = JSONArray()
        var lcp1Rescued = 0
        var totalCompositions = 0
        var totalKeys = 0
        val phraseResults = JSONArray()

        if (idleSeconds > 0) {
            phaseFile.writeText("IDLE_START ${SystemClock.elapsedRealtimeNanos()}\n")
            delay(idleSeconds * 1000L)
            phaseFile.writeText("IDLE_END ${SystemClock.elapsedRealtimeNanos()}\n")
        } else {
            phaseFile.writeText("WORKLOAD_START ${SystemClock.elapsedRealtimeNanos()}\n")
            for (loop in 0 until loops) {
                for ((ctx, raw) in phrases) {
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    val committed = typePhrase(ctx, raw, paceMs, keyWallNs)
                    val t1 = SystemClock.elapsedRealtimeNanos()
                    compWallNs.put(t1 - t0)
                    totalCompositions++
                    totalKeys += raw.length
                    phraseResults.put(JSONObject().put("context", ctx).put("raw", raw).put("committed", committed))
                    if ((ctx == "不动产" && committed == "登记") ||
                        (ctx == "二十一" && committed == "世纪") ||
                        (ctx == "周边" && committed == "景点") ||
                        (ctx == "老字号" && committed == "餐馆")
                    ) lcp1Rescued++
                }
            }
            phaseFile.writeText("WORKLOAD_END ${SystemClock.elapsedRealtimeNanos()}\n")
        }

        val wall1 = SystemClock.elapsedRealtimeNanos()
        val procCpu1 = Process.getElapsedCpuTime()
        val gcCount1 = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: -1L
        val gcTime1 = Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull() ?: -1L
        val pssAfterKb = Debug.getPss()
        val javaHeapAfter = usedJavaHeap()
        val nativeHeapAfter = Debug.getNativeHeapAllocatedSize()

        val result = JSONObject()
            .put("tag", tag)
            .put("lcp1", lcp1)
            .put("personal", personal)
            .put("loops", loops)
            .put("paceMs", paceMs)
            .put("idleSeconds", idleSeconds)
            .put("coldWarmupMs", coldFirstTwoMs)
            .put("wallMs", (wall1 - wall0) / 1_000_000.0)
            .put("processCpuMs", procCpu1 - procCpu0)
            .put("totalCompositions", totalCompositions)
            .put("totalKeys", totalKeys)
            .put("lcp1Rescued", lcp1Rescued)
            .put("phraseResults", phraseResults)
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
    }
}
