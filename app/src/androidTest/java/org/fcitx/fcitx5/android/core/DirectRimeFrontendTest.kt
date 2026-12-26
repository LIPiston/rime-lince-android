/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.inspector.WindowInspector
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.RadioButton
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collect
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.directrime.Native
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.engine.RimeEngineSelection
import org.fcitx.fcitx5.android.core.engine.RimeEngineStore
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.usage.CorrectionUsageRecorder
import org.fcitx.fcitx5.android.input.InputView
import org.fcitx.fcitx5.android.input.candidates.floating.FloatingCandidatesMode
import org.fcitx.fcitx5.android.input.keyboard.MacroKey
import org.fcitx.fcitx5.android.input.keyboard.TextKeyboard
import org.fcitx.fcitx5.android.input.keyboard.TextKeyboardLayoutState
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.keyboard.KeyView
import org.fcitx.fcitx5.android.input.keyboard.NumberKeyboard
import org.fcitx.fcitx5.android.input.picker.PickerLayout
import org.fcitx.fcitx5.android.input.picker.PickerWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.ui.main.settings.behavior.manager.SubModeManager
import org.fcitx.fcitx5.android.ui.main.settings.im.RimeImportActivity
import org.fcitx.fcitx5.android.utils.config.ConfigDescriptor
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TestName
import java.io.File
import java.io.FileInputStream

/** Disposable emulator only: original UI on the direct backend, not the small lab service. */
class DirectRimeFrontendTest {
    @get:Rule val testName = TestName()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val connection by lazy { FcitxDaemon.connect(javaClass.name) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val commits = Channel<String>(Channel.UNLIMITED)
    private var previousProfile = "rime"
    private val createdImports = mutableListOf<String>()
    private var daemonConnected = false
    private var profileCreated = false
    private var profileSelected = false
    private var originalShowImeWithHardKeyboard: String? = null
    private var originalScreenOffTimeout: String? = null
    private var systemSettingsCaptured = false
    private var previousPreeditMode: String? = null
    private val fixtureArchive = InstrumentationRegistry.getArguments().getString("fixtureArchive")
    private val longStringFixture = InstrumentationRegistry.getArguments().getString("longStringFixture") == "true"
    private val heavyAlgebraFixture = InstrumentationRegistry.getArguments().getString("heavyAlgebraFixture") == "true"
    private val profile = "frontend-test-${System.currentTimeMillis()}"
    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        FileInputStream(it.fileDescriptor).bufferedReader().use { it.readText().trim() }
    }
    private fun await(message: String, condition: () -> Boolean) {
        val wait = InstrumentationRegistry.getArguments().getString("waitMs")?.toLongOrNull() ?: 30_000L
        val deadline = SystemClock.uptimeMillis() + wait
        var satisfied = false
        while (!satisfied && SystemClock.uptimeMillis() < deadline) {
            satisfied = condition()
            if (!satisfied) SystemClock.sleep(50)
        }
        assertTrue(message, satisfied)
    }
    private fun copyBundledRimeData(directory: File) {
        fun copyBundle(path: String, target: File) {
            val children = context.assets.list(path).orEmpty()
            if (children.isEmpty()) {
                context.assets.open(path).use { input -> target.outputStream().use { input.copyTo(it) } }
            } else {
                check(target.isDirectory || target.mkdirs())
                children.forEach { copyBundle("$path/$it", File(target, it)) }
            }
        }
        copyBundle("bundled/rime-lince/data", directory)
    }
    @Before fun prepare(): Unit = runBlocking {
        originalShowImeWithHardKeyboard = shell("settings get secure show_ime_with_hard_keyboard")
        originalScreenOffTimeout = shell("settings get system screen_off_timeout")
        for (value in listOf(originalShowImeWithHardKeyboard, originalScreenOffTimeout)) {
            require(value == "null" || value?.toLongOrNull() != null) { "Unexpected numeric system setting: $value" }
        }
        systemSettingsCaptured = true
        assertEquals(BuildConfig.APPLICATION_ID, context.packageName)
        // This suite installs and switches disposable profiles through the legacy global
        // profile manager. External engines have per-engine bindings and are covered by
        // RimeEngineVariantDeviceTest in separate instrumentation processes.
        require(RimeEngineStore.repository(context).state().active == RimeEngineSelection.Builtin) {
            "DirectRimeFrontendTest requires the stable built-in engine"
        }
        connection
        daemonConnected = true
        connection.runOnReady {
            previousPreeditMode = getImConfig("rime")["cfg"]["PreeditMode"].value
            previousProfile = getAddonSubConfig("rime", "profile-manager")["Current"].value
            setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(RawConfig("Action", "create"), RawConfig("Name", profile))))
            profileCreated = true
        }
        val directory = File(context.getExternalFilesDir(null), "data/$profile")
        if (fixtureArchive != null) {
            val archive = File(context.filesDir, fixtureArchive)
            require(archive.canonicalFile.parentFile == context.filesDir.canonicalFile)
            check(directory.delete())
            // The frozen performance fixture includes its model and generated caches.
            // This test-only budget matches the cadence probe; production imports keep
            // ProfileArchive's default limit. Extraction happens before timed input.
            archive.inputStream().use {
                org.fcitx.directrime.ProfileArchive.extract(it, directory, maxBytes = 1024L * 1024 * 1024)
            }
        } else if (testName.methodName == "captureCandidateRerankCorpus") {
            copyBundledRimeData(directory)
        } else {
            instrumentation.context.assets.list("smoke")!!.forEach { name ->
                instrumentation.context.assets.open("smoke/$name").use { input -> File(directory, name).outputStream().use { input.copyTo(it) } }
            }
            if (testName.methodName == "schemaCommentsAndSwitchGroupsMatchRime") writeCommentFixture(directory)
            if (testName.methodName == "replayPerformanceWorkload" && longStringFixture) writeLongStringFixture(directory)
            if (testName.methodName == "replayPerformanceWorkload" && heavyAlgebraFixture) writeHeavyAlgebraFixture(directory)
            if (testName.methodName == "schemaSwitchPreferencesSurviveNewSessionsAndRestart") writeSavedOptionsFixture(directory)
            if (testName.methodName == "preeditCursorUsesRawCoordinates") writeCursorFixture(directory)
            if (testName.methodName == "symbolKeysAndPopupsUseRimePunctuation") writePunctuationFixture(directory)
            if (testName.methodName in setOf("newSessionsKeepRimeSavedAscii", "modeMenuRemembersBothDirections",
                    "modeMenuWithoutSaveOptionsStaysSessionLocal")) {
                val schema = File(directory, "direct_smoke.schema.yaml")
                val text = schema.readText().replace("\r\n", "\n")
                val reset = "  - name: ascii_mode\n    reset: 0\n"
                check(text.contains(reset))
                schema.writeText(text.replace(reset, "  - name: ascii_mode\n"))
                val options = if (testName.methodName == "modeMenuWithoutSaveOptionsStaysSessionLocal") "[]" else "[ascii_mode]"
                File(directory, "default.yaml").appendText("\nswitcher:\n  save_options: $options\n")
            }
            if (testName.methodName == "newApplicationDoesNotInheritInlineAscii") {
                File(directory, "direct_smoke.schema.yaml").appendText("\nascii_composer:\n  inline_uppercase: true\n")
            }
            File(directory, "second.schema.yaml").writeText(File(directory, "direct_smoke.schema.yaml").readText()
                .replace("schema_id: direct_smoke", "schema_id: second").replace("name: 直连测试", "name: 第二方案"))
            File(directory, "default.yaml").appendText("\n")
            val default = File(directory, "default.yaml")
            default.writeText(default.readText().replace("- schema: direct_smoke", "- schema: direct_smoke\n  - schema: second"))
            if (testName.methodName == "newSessionsRespectRimeSchemaOrder") {
                default.appendText("\nswitcher:\n  fix_schema_list_order: true\n")
            }
            if (testName.methodName == "wanxiangAdvancedReadsPreserveDeployedFilesAndChineseInput") {
                File(directory, "wanxiang.schema.yaml").writeText(File(directory, "direct_smoke.schema.yaml").readText()
                    .replace("schema_id: direct_smoke", "schema_id: wanxiang"))
                default.writeText(default.readText().replace("schema: direct_smoke", "schema: wanxiang"))
            }
            if (testName.methodName == "redeployReloadsLuaAndSchema") writeReloadFixture(directory, "部署前", "before")
            if (testName.methodName in setOf("pinyinCorrectionCompetesWithOriginalCandidates",
                    "candidateUsageRecordsOnlyOptInCompleteCommits",
                    "compactKeyboardsTypeUsingFullBundledResources")) {
                copyBundledRimeData(directory)
            }
        }
        connection.runOnReady {
            setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(RawConfig("Action", "switch"), RawConfig("Name", profile))))
            profileSelected = true
            setImConfig("rime", RawConfig(arrayOf(RawConfig("PreeditMode", "No"))))
            // API-only scenarios model a new ordinary editor. A preceding UI
            // test can finish in a password field, whose capabilities must not
            // leak into this new test session and bypass the replayed keys.
            setCapFlags(CapabilityFlags.DefaultFlags)
            startInputSession(invalidateInputSession(), "frontend.test")
        }
        val flow = connection.runImmediately { eventFlow }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            flow.collect { if (it is FcitxEvent.CommitStringEvent && FcitxDaemon.isCurrentInputSession(it.inputSession)) commits.send(it.data.text) }
        }
    }
    @After fun cleanup(): Unit = runBlocking {
        scope.cancel()
        if (!daemonConnected) return@runBlocking
        try {
            connection.runOnReady {
                var failure: Throwable? = null
                if (profileSelected) runCatching {
                    setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(
                        RawConfig("Action", "switch"), RawConfig("Name", previousProfile))))
                }.onFailure { failure = it }
                previousPreeditMode?.let { mode ->
                    runCatching { setImConfig("rime", RawConfig(arrayOf(RawConfig("PreeditMode", mode)))) }
                        .onFailure { error ->
                            val previous = failure
                            if (previous == null) failure = error else previous.addSuppressed(error)
                        }
                }
                val profiles = buildList {
                    if (profileCreated) add(profile)
                    addAll(createdImports)
                }
                profiles.forEach { name ->
                    runCatching {
                        setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(
                            RawConfig("Action", "delete"), RawConfig("Name", name))))
                    }.onFailure { error ->
                        val previous = failure
                        if (previous == null) failure = error else previous.addSuppressed(error)
                    }
                }
                failure?.let { throw it }
            }
        } finally {
            FcitxDaemon.disconnect(javaClass.name)
            daemonConnected = false
        }
    }
    // JUnit runs every @After even when another teardown or @Before fails.
    // Keep restoration independent of daemon/profile cleanup and its early return.
    @After fun restoreSystemSettings() {
        if (!systemSettingsCaptured) return
        var failure: Throwable? = null
        fun restore(namespace: String, key: String, value: String?) {
            runCatching {
                val original = checkNotNull(value)
                if (shell("settings get $namespace $key") == original) return@runCatching
                if (original == "null") shell("settings delete $namespace $key")
                else {
                    check(original.toLongOrNull() != null) { "Unexpected saved value for $key: $original" }
                    shell("settings put $namespace $key $original")
                }
                check(shell("settings get $namespace $key") == original) { "Failed to restore $key" }
            }.onFailure { error ->
                val previous = failure
                if (previous == null) failure = error else previous.addSuppressed(error)
            }
        }
        restore("secure", "show_ime_with_hard_keyboard", originalShowImeWithHardKeyboard)
        restore("system", "screen_off_timeout", originalScreenOffTimeout)
        systemSettingsCaptured = false
        failure?.let { throw it }
    }

    private fun writeCursorFixture(directory: File) {
        val schema = File(directory, "direct_smoke.schema.yaml")
        val text = schema.readText().replace("\r\n", "\n")
        check(text.contains("translator:\n"))
        schema.writeText(text.replace("translator:\n", "translator:\n  preedit_format:\n    - 'xform/^(.)(.*)$/${'$'}1 ${'$'}2/'\n"))
        File(directory, "direct_smoke.dict.yaml").appendText("\n奶\tnai\t200\n")
    }

    @Test fun pinyinCorrectionCompetesWithOriginalCandidates(): Unit = runBlocking {
        val preference = AppPrefs.getInstance().keyboard.autoCorrection
        val saved = if (preference.sharedPreferences.contains(preference.key)) preference.getValue() else null
        // Observe the displayed page atomically; an expanded-list read is intentionally
        // cancelled if the correction replaces its candidate version between batches.
        fun visibleCandidates() = connection.runImmediately {
            when (val event = candidateEventCached) {
                is FcitxEvent.PagedCandidateEvent -> event.data.candidates
                is FcitxEvent.CandidateListEvent -> event.data.candidates
                else -> emptyArray()
            }
        }
        suspend fun awaitCorrection(raw: String): Array<CandidateWord> {
            var expanded = emptyArray<CandidateWord>()
            val found = withTimeoutOrNull(10_000) {
                while (true) {
                    try {
                        expanded = connection.runOnReady { getCandidates(0, 64) }
                    } catch (changed: kotlinx.coroutines.CancellationException) {
                        // A menu version can change between the two 32-item reads.
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        delay(25)
                        continue
                    }
                    if (expanded.any { it.isCorrection }) break
                    delay(25)
                }
                true
            } == true
            assertTrue("$raw: correction missing; ime=${connection.runImmediately { inputMethodEntryCached }}; " +
                "candidates=${expanded.toList()}", found)
            return expanded
        }
        suspend fun selectExpected(candidates: Array<CandidateWord>, expected: String) {
            val candidate = candidates.firstOrNull { it.text == expected && it.isCorrection }
            assertNotNull("Expected complete correction $expected in ${candidates.toList()}", candidate)
            val target = checkNotNull(candidate?.selectionTarget)
            connection.runOnReady { assertTrue(selectCandidateIfCurrent(target.index, target.global, target.context)) }
        }
        try {
            assertTrue(preference.defaultValue)
            preference.setValue(false)
            instrumentation.waitForIdleSync()
            connection.runOnReady {
                reset(); setRimeOption("ascii_mode", false)
                "numenhao".forEach { sendKey(it, KeyState.Virtual.state) }
            }
            delay(300)
            assertTrue(visibleCandidates().none { it.comment.startsWith("纠错") })
            connection.runOnReady {
                reset()
                "meiykou".forEach { sendKey(it, KeyState.Virtual.state) }
                assertTrue("Fixture must include a deeper original duplicate",
                    getCandidates(0, 32).indexOfFirst { it.text == "没有" } > 1)
            }
            preference.setValue(true)
            instrumentation.waitForIdleSync()
            for ((raw, expected) in listOf("meiykou" to "没有", "mekiyou" to "没有",
                    "numenhao" to "你们好", "niho" to "你好",
                    "wijinyianqulebeijinf" to "我今天去了北京",
                    "wojjujinrianguoqu" to "我就今天过去", "wojjujinrian" to "我就今天")) {
                connection.runOnReady {
                    reset()
                    raw.forEach { sendKey(it, KeyState.Virtual.state) }
                }
                val expanded = awaitCorrection(raw)
                assertTrue("At most three distinct whole-input corrections", expanded.count { it.isCorrection } in 1..3)
                assertEquals("Correction texts must be unique", expanded.filter { it.isCorrection }.map { it.text }.distinct().size,
                    expanded.count { it.isCorrection })
                assertEquals("Correction word must appear only once", 1, expanded.count { it.text == expected })
                if (visibleCandidates().any { it.isCorrection }) {
                    val preedit = connection.runImmediately { inputPanelCached.preedit }
                    assertTrue("$raw: correction must mark the implicated preedit letters",
                        preedit.flags.any { it.hasFlag(TextFormatFlag.Italic) })
                }
                if (fixtureArchive != null && raw == "wojjujinrian") {
                    val directory = File(context.getExternalFilesDir(null), "data/$profile")
                    val report = org.json.JSONObject().apply {
                        put("fixture", fixtureArchive)
                        put("ime", connection.runImmediately { inputMethodEntryCached }.toString())
                        put("modelBytes", File(directory, "qwen-zh-hans.gram").length())
                        put("modelMappings", File("/proc/self/maps").readLines()
                            .filter { it.contains(".gram") }.joinToString("\n"))
                        for (name in listOf("lince.custom.yaml", "build/lince.schema.yaml")) {
                            put(name, File(directory, name).takeIf { it.isFile }?.readText())
                        }
                    }
                    File(context.filesDir, "correction-model-evidence.json").writeText(report.toString(2))
                }
                selectExpected(expanded, expected)
                assertEquals(raw, expected, withTimeout(10_000) { commits.receive() })
                assertNull(withTimeoutOrNull(250) { commits.receive() })
            }
            // Keep typing after a correction has already appeared, without confirming it.
            connection.runOnReady {
                reset()
                "wojjujinrian".forEach { sendKey(it, KeyState.Virtual.state) }
            }
            val prefix = awaitCorrection("sentence prefix")
            assertTrue(prefix.any { it.text == "我就今天" && it.isCorrection })
            for (letter in "guoqu") {
                connection.runOnReady { sendKey(letter, KeyState.Virtual.state) }
                delay(40)
            }
            selectExpected(awaitCorrection("continued sentence"), "我就今天过去")
            assertEquals("我就今天过去", withTimeout(10_000) { commits.receive() })
            assertTrue(connection.runImmediately { inputPanelCached.preedit.flags.none { it.hasFlag(TextFormatFlag.Italic) } })
            // Optional frozen fixtures exercise the same corrections with the
            // existing offline grammar model. Check actual loading, not just YAML.
            if (fixtureArchive != null && File(context.getExternalFilesDir(null),
                    "data/$profile/qwen-zh-hans.gram").isFile) {
                assertTrue("The correction fixture must load its long-sentence model",
                    File("/proc/self/maps").readText().contains("qwen-zh-hans.gram"))
            }
            // A finger may still be on the old menu when candidate competition reorders the menu.
            // Both local and expanded selections must keep that exact displayed target.
            for (global in listOf(false, true)) {
                connection.runOnReady {
                    reset()
                    "numenhao".forEach { sendKey(it, KeyState.Virtual.state) }
                }
                val displayed = visibleCandidates().first()
                val target = checkNotNull(displayed.selectionTarget)
                awaitCorrection("pending original selection")
                connection.runOnReady {
                    assertTrue(selectCandidateIfCurrent(target.index, global, target.context))
                }
                assertEquals(displayed.text, withTimeout(10_000) { commits.receive() })
                assertNull(withTimeoutOrNull(250) { commits.receive() })
                connection.runOnReady {
                    reset()
                    sendKey('n', KeyState.Virtual.state)
                    assertFalse("A different composition must still reject stale targets",
                        selectCandidateIfCurrent(target.index, global, target.context))
                    reset()
                }
            }
            connection.runOnReady { "numenhao".forEach { sendKey(it, KeyState.Virtual.state) } }
            awaitCorrection("numenhao after commit")
            preference.setValue(false)
            withTimeout(10_000) {
                while (visibleCandidates().any { it.comment.startsWith("纠错") }) delay(25)
            }
        } finally {
            if (saved == null) preference.sharedPreferences.edit().remove(preference.key).commit()
            else preference.setValue(saved)
            connection.runOnReady { reset() }
        }
    }

    @Test fun candidateUsageRecordsOnlyOptInCompleteCommits(): Unit = runBlocking {
        val recorder = CorrectionUsageRecorder.get(context)
        withTimeout(10_000) { while (!recorder.consent.value.loaded) delay(10) }
        val savedConsent = recorder.consent.value.enabled
        val preference = AppPrefs.getInstance().keyboard.autoCorrection
        val savedCorrection = preference.getValue()
        val exported = File(context.cacheDir, "candidate-usage-device-test.json")
        suspend fun report(): org.json.JSONObject {
            recorder.export(android.net.Uri.fromFile(exported))
            return org.json.JSONObject(exported.readText())
        }
        suspend fun type(raw: String) = connection.runOnReady {
            reset(); setRimeOption("ascii_mode", false)
            raw.forEach { sendKey(it, KeyState.Virtual.state) }
        }
        suspend fun choose(method: String = "candidate"): String {
            val first = connection.runOnReady { getCandidates(0, 1).first() }
            val target = checkNotNull(first.selectionTarget)
            connection.runOnReady {
                when (method) {
                    "space" -> sendKey(' ', KeyState.Virtual.state)
                    "number_key" -> sendKey('1', KeyState.Virtual.state)
                    else -> assertTrue(selectCandidateIfCurrent(target.index, target.global, target.context))
                }
            }
            assertEquals(first.text, withTimeout(10_000) { commits.receive() })
            return first.text
        }
        try {
            recorder.setEnabled(false)
            preference.setValue(false)
            instrumentation.waitForIdleSync()
            val initial = report()
            val baseline = initial.getLong("totalSelections")
            type("nihao"); choose()
            assertEquals("Disabled collection must not record", baseline, report().getLong("totalSelections"))
            recorder.setEnabled(true)
            type("nihao")
            val stale = connection.runOnReady { getCandidates(0, 1).first().selectionTarget!! }
            connection.runOnReady {
                sendKey('m', KeyState.Virtual.state)
                assertFalse(selectCandidateIfCurrent(stale.index, stale.global, stale.context))
            }
            assertEquals("Rejected stale selections must not record", baseline, report().getLong("totalSelections"))
            for (method in listOf("candidate", "space", "number_key")) {
                type("nihao"); assertEquals("你好", choose(method))
            }
            assertEquals(baseline + 3, report().getLong("totalSelections"))
            preference.setValue(true)
            instrumentation.waitForIdleSync()
            type("niho")
            val correction = withTimeout(10_000) {
                var found: CandidateWord? = null
                while (found == null) {
                    try {
                        found = connection.runOnReady { getCandidates(0, 32) }
                            .firstOrNull { it.isCorrection && it.text == "你好" }
                    } catch (_: CancellationException) { currentCoroutineContext().ensureActive() }
                    if (found == null) delay(25)
                }
                checkNotNull(found)
            }
            connection.runOnReady {
                val target = checkNotNull(correction.selectionTarget)
                assertTrue(selectCandidateIfCurrent(target.index, target.global, target.context))
            }
            assertEquals("你好", withTimeout(10_000) { commits.receive() })
            assertEquals(initial.getLong("correctionSelections") + 1, report().getLong("correctionSelections"))
            preference.setValue(false)
            instrumentation.waitForIdleSync()
            connection.runOnReady { reset(); setRimeOption("private_mode", true) }
            try { type("nihao"); choose() }
            finally { connection.runOnReady { reset(); setRimeOption("private_mode", false) } }
            assertEquals("Private mode must not record", baseline + 4, report().getLong("totalSelections"))
            // _no_learning is host-owned: the public option API intentionally rejects it.
            // Exercise the real editor request rather than trying to mutate that option.
            val noPersonalizedLearning = CapabilityFlags.fromEditorInfo(android.view.inputmethod.EditorInfo().apply {
                inputType = InputType.TYPE_CLASS_TEXT
                imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            })
            for (capabilities in listOf(CapabilityFlags(CapabilityFlag.Sensitive), noPersonalizedLearning)) {
                connection.runOnReady {
                    setCapFlags(capabilities)
                    startInputSession(invalidateInputSession(), "frontend.usage.sensitive")
                }
                type("nihao"); choose()
                assertEquals("Sensitive/no-learning editors must not record", baseline + 4, report().getLong("totalSelections"))
            }
            connection.runOnReady {
                setCapFlags(CapabilityFlags.DefaultFlags)
                startInputSession(invalidateInputSession(), "frontend.usage.ordinary")
            }
            recorder.setEnabled(false)
            type("nihao"); choose("space")
            val result = report()
            assertEquals("Disabling must stop additions and keep export available", baseline + 4, result.getLong("totalSelections"))
            val samples = result.getJSONArray("samples")
            assertTrue((0 until samples.length()).map { samples.getJSONObject(it) }.any {
                it.getString("rawPinyin") == "niho" && it.getString("correctedPinyin") == "nihao" &&
                    it.getString("chosenText") == "你好" && it.getLong("count") >= 1
            })
        } finally {
            connection.runOnReady {
                reset(); setCapFlags(CapabilityFlags.DefaultFlags)
                startInputSession(invalidateInputSession(), "frontend.usage.restored")
            }
            recorder.setEnabled(savedConsent)
            preference.setValue(savedCorrection)
            exported.delete()
        }
    }

    /** Captures only the checked-in synthetic corpus through the real built-in Rime owner. */
    @Test fun captureCandidateRerankCorpus(): Unit = runBlocking {
        val mode = InstrumentationRegistry.getArguments().getString("candidateRerankCorrection") ?: "off"
        require(mode == "off" || mode == "on") { "candidateRerankCorrection must be off or on" }
        val preference = AppPrefs.getInstance().keyboard.autoCorrection
        val saved = preference.getValue()
        try {
            preference.setValue(mode == "on")
            captureCandidateRerankReport(mode == "on")
        } finally {
            preference.setValue(saved)
        }
    }

    private suspend fun captureCandidateRerankReport(correctionEnabled: Boolean) {
        val datasetBytes = instrumentation.context.assets.open("candidate-rerank/seed-v1.json").use { it.readBytes() }
        val dataset = org.json.JSONObject(String(datasetBytes, Charsets.UTF_8))
        val datasetCases = dataset.getJSONArray("cases")
        val captureCases = org.json.JSONArray()
        val deviceTag = InstrumentationRegistry.getArguments().getString("candidateRerankDeviceTag")?.trim()
        require(!deviceTag.isNullOrEmpty() && deviceTag.matches(Regex("[a-zA-Z0-9_.-]{1,64}"))) {
            "candidateRerankDeviceTag is required and must be a stable non-sensitive label"
        }

        suspend fun enter(case: org.json.JSONObject) {
            val input = case.getString("input")
            require(input.isNotEmpty() && input.all { it in 'a'..'z' }) { "Corpus input must be lowercase ASCII" }
            val sensitive = case.optString("kind") == "protected"
            connection.runOnReady {
                reset()
                setCapFlags(if (sensitive) CapabilityFlags(CapabilityFlag.Sensitive) else CapabilityFlags.DefaultFlags)
                startInputSession(invalidateInputSession(), "frontend.rerank.capture")
                setRimeOption("ascii_mode", false)
                input.forEach { sendKey(it, KeyState.Virtual.state) }
            }
        }

        suspend fun readCandidatesStable(): List<CandidateWord> = withTimeout(10_000) {
            var result: List<CandidateWord>? = null
            while (result == null) {
                try {
                    result = connection.runOnReady { getCandidates(0, 256).toList() }
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    delay(25)
                }
            }
            checkNotNull(result)
        }

        val originalCandidates = ArrayList<List<CandidateWord>>(datasetCases.length())
        for (index in 0 until datasetCases.length()) {
            val spec = datasetCases.getJSONObject(index)
            enter(spec)
            val words = readCandidatesStable()
            originalCandidates += words
            val capturedCandidates = org.json.JSONArray().apply {
                words.forEach { word ->
                    val target = checkNotNull(word.selectionTarget)
                    check(target.global) { "Captured candidate must use a global native index" }
                    val nativeIndex = target.index
                    put(org.json.JSONObject().put("text", word.text).put("nativeIndex", nativeIndex))
                }
            }
            val captured = org.json.JSONObject()
                .put("id", spec.getString("id"))
                .put("unitId", spec.getString("unitId"))
                .put("split", spec.getString("split"))
                .put("kind", spec.getString("kind"))
                .put("input", spec.getString("input"))
                .put("target", if (spec.isNull("target")) org.json.JSONObject.NULL else spec.get("target"))
                .put("candidates", capturedCandidates)
                // This phase has no reranker or observable fallback state.
                .put("fallback", org.json.JSONObject.NULL)
            if (spec.has("targetNativeIndices")) captured.put("targetNativeIndices", spec.getJSONArray("targetNativeIndices"))
            captureCases.put(captured)
        }

        // Mapping probes run after all quality snapshots so their commits cannot train later cases.
        for (index in 0 until datasetCases.length()) {
            val spec = datasetCases.getJSONObject(index)
            val targets = if (spec.isNull("target")) emptySet() else when (val value = spec.get("target")) {
                is String -> setOf(value)
                is org.json.JSONArray -> (0 until value.length()).map { value.getString(it) }.toSet()
                else -> error("Unsupported target type for ${spec.getString("id")}")
            }
            val targetNativeIndices = if (spec.has("targetNativeIndices")) {
                val values = spec.getJSONArray("targetNativeIndices")
                (0 until values.length()).map { values.getInt(it) }.toSet()
            } else emptySet()
            val original = when {
                targetNativeIndices.isNotEmpty() -> originalCandidates[index].withIndex()
                    .firstOrNull { it.value.selectionTarget?.index in targetNativeIndices }
                targets.isNotEmpty() -> originalCandidates[index].withIndex()
                    .firstOrNull { it.value.text in targets && originalCandidates[index].count { word -> word.text == it.value.text } == 1 }
                spec.getString("kind") in setOf("normal", "protected") -> originalCandidates[index]
                    .withIndex().firstOrNull()
                else -> null
            } ?: continue
            val expectedNativeIndex = checkNotNull(original.value.selectionTarget).also { check(it.global) }.index
            val mappingCheck = org.json.JSONObject()
                .put("displayIndex", original.index)
                .put("expectedNativeIndex", expectedNativeIndex)
            val outputChecks = org.json.JSONArray()
            fun unobservable(reason: String, requestedNativeIndex: Int? = null) {
                outputChecks.put(mappingCheck
                    .put("status", "unobservable")
                    .put("reason", reason)
                    .put("requestedNativeIndex", requestedNativeIndex ?: org.json.JSONObject.NULL)
                    .put("committedText", org.json.JSONObject.NULL))
            }
            if (originalCandidates[index].count { it.text == original.value.text } != 1) {
                unobservable("duplicate-candidate-text")
                captureCases.getJSONObject(index).put("mappingChecks", outputChecks)
                continue
            }
            enter(spec)
            val current = readCandidatesStable()
            val shown = current.getOrNull(original.index)
            if (shown?.text != original.value.text || shown.selectionTarget?.index != expectedNativeIndex ||
                shown.selectionTarget?.global != true) {
                unobservable("candidate-changed")
                captureCases.getJSONObject(index).put("mappingChecks", outputChecks)
                continue
            }
            val target = checkNotNull(shown.selectionTarget)
            val accepted = connection.runOnReady {
                selectCandidateIfCurrent(target.index, target.global, target.context)
            }
            if (!accepted) {
                unobservable("selection-rejected", target.index)
                captureCases.getJSONObject(index).put("mappingChecks", outputChecks)
                continue
            }
            val committed = withTimeoutOrNull(10_000) { commits.receive() }
            if (committed == null) {
                unobservable("commit-timeout", target.index)
            } else {
                mappingCheck
                    .put("requestedNativeIndex", target.index)
                    .put("committedText", committed)
                    .put("status", if (committed == shown.text) "matched" else "mismatch")
                outputChecks.put(mappingCheck)
            }
            captureCases.getJSONObject(index).put("mappingChecks", outputChecks)
            if (accepted && committed == null) {
                // Do not let a late commit from a timed-out probe be attributed to the next case.
                break
            }
        }

        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(datasetBytes)
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        fun apkSha256(path: String): String {
            val messageDigest = java.security.MessageDigest.getInstance("SHA-256")
            File(path).inputStream().buffered().use { input ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    messageDigest.update(buffer, 0, count)
                }
            }
            return messageDigest.digest().joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        }
        val report = org.json.JSONObject()
            .put("manifest", org.json.JSONObject()
                .put("formatVersion", 1)
                .put("configuration", org.json.JSONObject().put("autoCorrection", correctionEnabled))
                .put("datasetId", dataset.getString("datasetId"))
                .put("datasetSha256", digest)
                .put("device", org.json.JSONObject()
                    .put("tag", deviceTag)
                    .put("api", android.os.Build.VERSION.SDK_INT)
                    .put("model", android.os.Build.MODEL)
                    .put("abi", android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"))
                .put("source", "app=${BuildConfig.APPLICATION_ID};version=${BuildConfig.VERSION_NAME};git=${BuildConfig.BUILD_GIT_HASH};appApkSha256=${apkSha256(context.applicationInfo.sourceDir)};testApkSha256=${apkSha256(instrumentation.context.applicationInfo.sourceDir)};capture=DirectRimeFrontendTest.captureCandidateRerankCorpus"))
            .put("cases", captureCases)
        File(context.filesDir, "candidate-rerank-baseline.json").writeText(report.toString(2))
    }

    @Test fun nativeSnapshotsShareOnlyEqualDisplayArrays(): Unit = runBlocking {
        try {
            connection.runOnReady { reset(); setRimeOption("ascii_mode", false) }
            withContext(checkNotNull(connection.interactiveDispatcher)) {
                val generation = connection.runImmediately { inputSession }
                val first = Native.key(generation, 'n'.code, 0, false, false)
                val firstValues = listOf(first.candidates, first.comments, first.tabs, first.labels).map { it.copyOf() }
                val second = Native.key(generation, 'i'.code, 0, false, false)
                assertTrue(first.ready && second.ready)
                assertTrue(second.handled)
                assertNotSame(first, second)
                assertTrue(second.revision > first.revision)
                assertNotEquals(first.preedit, second.preedit)
                assertTrue(second.candidates.isNotEmpty())
                assertArrayEquals(first.labels, second.labels)
                for ((index, arrays) in listOf(
                    Triple("candidates", first.candidates, second.candidates),
                    Triple("comments", first.comments, second.comments),
                    Triple("tabs", first.tabs, second.tabs),
                    Triple("labels", first.labels, second.labels),
                ).withIndex()) {
                    val (field, original, current) = arrays
                    assertArrayEquals("Old $field must remain immutable", firstValues[index], original)
                    if (original.contentEquals(current)) assertSame("Unchanged $field must be shared", original, current)
                    else assertNotSame("Changed $field must be rebuilt", original, current)
                }
                val before = second.candidates.copyOf()
                val committed = Native.key(generation, ' '.code, 0, false, false)
                assertEquals("你", committed.commit)
                assertArrayEquals(before, second.candidates)
                assertTrue(committed.candidates.isEmpty())
                assertNotSame(second.candidates, committed.candidates)
                val released = Native.key(generation, ' '.code, 0, true, false)
                assertEquals("", released.commit)
                assertEquals("你", committed.commit)
            }
        } finally {
            connection.runOnReady { reset() }
        }
    }

    @Test fun preeditCursorUsesRawCoordinates(): Unit = runBlocking {
        connection.runOnReady {
            sendKey('n'); sendKey('i')
            val panel = inputPanelCached
            assertEquals("n i", panel.preedit.toString())
            assertTrue(movePanelCursor(2, panel))
            sendKey('a')
            assertFalse(movePanelCursor(0, panel))
            sendKey(0xff57)
            assertEquals("奶", getCandidates(0, 1).single().text)
            reset()
        }
        connection.runOnReady {
            setImConfig("rime", RawConfig(arrayOf(RawConfig("PreeditMode", "ComposingText"))))
            setCandidatePagingMode(1)
            sendKey('n'); sendKey('i')
            assertEquals("n i", clientPreeditCached.toString())
            val candidatesBeforeRefresh = candidateActionContext
            setCandidatePagingMode(1)
            assertEquals(candidatesBeforeRefresh, candidateActionContext)
            assertTrue(moveCursorIfCurrent(2, inputSession, "n i"))
            sendKey('a')
            sendKey(0xff57) // End: include the original suffix when confirming the edited code.
            assertEquals("奶", getCandidates(0, 1).single().text)
            assertTrue(selectGlobal(0))
        }
        assertEquals("奶", withTimeout(5_000) { commits.receive() })
    }

    private fun writeCommentFixture(directory: File) {
        // Wanxiang uses a three-way comment group and Lua to rewrite/clear comments.
        // Reproduce that contract with a tiny dictionary, without bundling its data.
        val schema = File(directory, "direct_smoke.schema.yaml")
        val text = schema.readText().replace("\r\n", "\n")
        check(text.contains("engine:\n"))
        schema.writeText(text.replace("engine:\n", """
  - name: emoji
    reset: 0
    states: [表情关, 表情开]
  - options: [raw_input, tone_display, full_pinyin]
    reset: 0
    states: [原编码, 有声调, 无声调]
  - options: [comment_off, tone_hint, toneless_hint]
    reset: 0
    states: [注释关, 有声调, 无声调]
  - name: internal_hint
engine:
""".trimStart('\n')).replace("  translators: [table_translator]",
            "  translators: [table_translator]\n  filters: [lua_filter@*frontend_comment_test]"))
        File(directory, "lua").mkdirs()
        File(directory, "lua/frontend_comment_test.lua").writeText("""
return function(input, env)
  local context = env.engine.context
  for candidate in input:iter() do
    local comment = ""
    if context:get_option("tone_hint") then comment = "nǐ"
    elseif context:get_option("toneless_hint") then comment = "ni" end
    yield(ShadowCandidate(candidate, candidate.type, candidate.text, comment))
  end
end
""".trimIndent())
    }
    private fun writeLongStringFixture(directory: File) {
        val schema = File(directory, "direct_smoke.schema.yaml")
        val text = schema.readText().replace("\r\n", "\n")
        check(text.contains("  translators: [table_translator]"))
        schema.writeText(text.replace("  translators: [table_translator]",
            "  translators: [table_translator]\n  filters: [lua_filter@*frontend_long_string_test]"))
        File(directory, "lua").mkdirs()
        File(directory, "lua/frontend_long_string_test.lua").writeText("""
return function(input, env)
  local comment = string.rep("候选注释", 1024)
  for candidate in input:iter() do
    yield(ShadowCandidate(candidate, candidate.type, candidate.text, comment))
  end
end
""".trimIndent())
    }
    private fun writeHeavyAlgebraFixture(directory: File) {
        val schema = File(directory, "direct_smoke.schema.yaml")
        val text = schema.readText().replace("\r\n", "\n")
        val speller = "speller:\n  alphabet: abcdefghijklmnopqrstuvwxyz\n"
        check(text.contains(speller))
        val rules = buildString {
            append("speller:\n  alphabet: abcdefghijklmnopqrstuvwxyz\n  algebra:\n")
            // Identity xlit exercises reverse-map construction without changing the
            // smoke dictionary's accepted input or committed words.
            append("    - xlit/abcdefghijklmnopqrstuvwxyz/abcdefghijklmnopqrstuvwxyz/\n")
            repeat(128) { index -> append("    - xform/^fixture${index}$/fixture${index}/\n") }
        }
        schema.writeText(text.replace(speller, rules))
    }
    private fun writeSavedOptionsFixture(directory: File) {
        File(directory, "default.yaml").appendText("\nswitcher:\n  save_options: [remembered, radio_a, radio_b, reset_preference]\n")
        val schema = File(directory, "direct_smoke.schema.yaml")
        schema.writeText(schema.readText().replace("\r\n", "\n").replace("engine:\n", """
  - name: remembered
    states: [关闭, 开启]
  - options: [radio_a, radio_b]
    states: [甲, 乙]
  - name: reset_preference
    reset: 1
    states: [关闭, 开启]
  - name: local_only
    states: [关闭, 开启]
engine:
""".trimStart('\n')))
    }

    @Test fun schemaSwitchPreferencesSurviveNewSessionsAndRestart(): Unit = runBlocking {
        org.junit.Assume.assumeTrue("Uses the disposable smoke fixture", fixtureArchive == null)
        suspend fun toggle(name: String) = connection.runOnReady {
            activateAction(statusArea().first { it.name == name }.id)
        }
        suspend fun selectRadio(name: String) = connection.runOnReady {
            activateAction(statusArea().first { it.name == "select-radio_a" }.menu!!.first { it.name == name }.id)
        }
        suspend fun expect(remembered: Boolean, radio: String, reset: Boolean = true, local: Boolean = false) = connection.runOnReady {
            val actions = statusArea()
            for ((name, enabled) in listOf("remembered" to remembered, "reset_preference" to reset, "local_only" to local)) {
                assertEquals(name, if (enabled) "开启 → 关闭" else "关闭 → 开启", actions.first { it.name == name }.shortText)
            }
            assertEquals(listOf(radio), actions.first { it.name == "select-radio_a" }.menu!!.filter { it.isChecked }.map { it.name })
        }
        suspend fun newSession(program: String) = connection.runOnReady {
            startInputSession(invalidateInputSession(), program)
        }

        toggle("remembered")
        selectRadio("radio_b")
        toggle("reset_preference")
        toggle("local_only")
        expect(remembered = true, radio = "radio_b", reset = false, local = true)
        // Ordinary cross-application editors reuse the live native session, including
        // reset-managed and session-local values.
        newSession("frontend.options.second")
        expect(remembered = true, radio = "radio_b", reset = false, local = true)
        // Deployment finalizes and initializes librime, exercising persistence beyond its config cache.
        connection.runOnReady { activateAction(11) }
        newSession("frontend.options.restarted")
        expect(remembered = true, radio = "radio_b")

        toggle("remembered")
        selectRadio("radio_a")
        newSession("frontend.options.disabled")
        expect(remembered = false, radio = "radio_a")

        val default = File(context.getExternalFilesDir(null), "data/$profile/default.yaml")
        default.writeText(default.readText().replace("[remembered, radio_a", "[local_only, radio_a"))
        connection.runOnReady { activateAction(11) }
        toggle("local_only")
        toggle("remembered")
        // Redeployment is the fresh-session boundary now that ordinary clients share one native session.
        connection.runOnReady { activateAction(11) }
        newSession("frontend.options.new-whitelist")
        expect(remembered = false, radio = "radio_a", local = true)
    }

    private suspend fun FcitxAPI.expectRimeState(schema: String, ascii: Boolean) {
        val actions = statusArea()
        val menu = actions.first { it.name == "rime" }.menu!!
        val selected = SubModeManager.resolveSelectedSchemaAction(actions)
        assertEquals("Actual Rime schema", schema, menu.first { it.id == selected }.name)
        assertEquals("Actual Rime ASCII option", ascii, menu.first { it.name == "ascii_mode" }.isChecked)
    }

    private suspend fun FcitxAPI.selectTestSchema(schema: String) {
        val selected = statusArea().first { it.name == "rime" }.menu!!.first { it.name == schema }
        assertTrue(activateSchemaActionIfCurrent(selected.id, inputSession))
    }

    @Test fun newSessionsRespectRimeAsciiReset(): Unit = runBlocking {
        org.junit.Assume.assumeTrue("Uses the disposable smoke fixture", fixtureArchive == null)
        connection.runOnReady {
            startInputSession(invalidateInputSession(), "frontend.state.same")
            expectRimeState("direct_smoke", ascii = false)
            toggleIme()
            expectRimeState("direct_smoke", ascii = true)

            // Ordinary editors in the same app reuse the native session and its mode.
            startInputSession(invalidateInputSession(), "frontend.state.same")
            expectRimeState("direct_smoke", ascii = true)
            // Ordinary cross-application editors reuse the same live session and its explicit mode.
            startInputSession(invalidateInputSession(), "frontend.state.other")
            expectRimeState("direct_smoke", ascii = true)

            // Sensitive input remains an isolation boundary, so its fresh session applies reset: 0.
            setCapFlags(CapabilityFlags(CapabilityFlag.Sensitive))
            startInputSession(invalidateInputSession(), "frontend.state.sensitive")
            expectRimeState("direct_smoke", ascii = false)
            setCapFlags(CapabilityFlags.DefaultFlags)
            startInputSession(invalidateInputSession(), "frontend.state.ordinary")
            expectRimeState("direct_smoke", ascii = false)

            toggleIme()
            activateAction(11)
            expectRimeState("direct_smoke", ascii = false)
            toggleIme()
            activateAction(12)
            expectRimeState("direct_smoke", ascii = false)
        }
    }

    @Test fun singleSessionPreferenceControlsCrossApplicationReuse(): Unit = runBlocking {
        org.junit.Assume.assumeTrue("Uses the disposable smoke fixture", fixtureArchive == null)
        val preference = AppPrefs.getInstance().keyboard.useSingleRimeSession
        val previous = preference.getValue()
        try {
            instrumentation.runOnMainSync { preference.setValue(true) }
            connection.runOnReady {
                startInputSession(invalidateInputSession(), "frontend.single-session.one")
                toggleIme()
                expectRimeState("direct_smoke", ascii = true)
                startInputSession(invalidateInputSession(), "frontend.single-session.two")
                expectRimeState("direct_smoke", ascii = true)
            }

            instrumentation.runOnMainSync { preference.setValue(false) }
            connection.runOnReady {
                // Opting out affects the next binding: another package becomes a fresh session,
                // while the legacy same-program path still reuses it.
                startInputSession(invalidateInputSession(), "frontend.single-session.three")
                expectRimeState("direct_smoke", ascii = false)
                toggleIme()
                expectRimeState("direct_smoke", ascii = true)
                startInputSession(invalidateInputSession(), "frontend.single-session.three")
                expectRimeState("direct_smoke", ascii = true)
            }
        } finally {
            instrumentation.runOnMainSync { preference.setValue(previous) }
        }
    }

    @Test fun newSessionsKeepRimeSavedAscii(): Unit = runBlocking {
        org.junit.Assume.assumeTrue("Uses the disposable smoke fixture", fixtureArchive == null)
        connection.runOnReady {
            expectRimeState("direct_smoke", ascii = false)
            // This fixture declares save_options without an ascii_mode reset.
            activateAction(statusArea().first { it.name == "ascii_mode" }.id)
            expectRimeState("direct_smoke", ascii = true)
            startInputSession(invalidateInputSession(), "frontend.saved-ascii.other")
            expectRimeState("direct_smoke", ascii = true)
            activateAction(11)
            expectRimeState("direct_smoke", ascii = true)
            startInputSession(invalidateInputSession(), "frontend.saved-ascii.restarted")
            expectRimeState("direct_smoke", ascii = true)
        }
    }

    @Test fun modeMenuRemembersBothDirections(): Unit = runBlocking {
        connection.runOnReady {
            suspend fun mode() = statusArea().first { it.name == "rime" }.menu!!.first { it.name == "ascii_mode" }
            val english = context.getString(R.string.direct_rime_ascii_mode)
            val chinese = context.getString(R.string.direct_rime_chinese_mode)
            expectRimeState("direct_smoke", false)
            assertEquals(english, mode().shortText)
            activateAction(mode().id)
            expectRimeState("direct_smoke", true)
            assertEquals(english, inputPanelCached.auxUp.toString())
            assertEquals(chinese, mode().shortText)
            assertEquals(english, statusArea().first { it.name == "rime" }.shortText)

            startInputSession(invalidateInputSession(), "frontend.mode-menu.english")
            expectRimeState("direct_smoke", true)
            assertEquals(chinese, mode().shortText)
            activateAction(mode().id)
            expectRimeState("direct_smoke", false)
            assertEquals(chinese, inputPanelCached.auxUp.toString())
            assertEquals(english, mode().shortText)

            startInputSession(invalidateInputSession(), "frontend.mode-menu.chinese")
            expectRimeState("direct_smoke", false)
            val config = File(context.getExternalFilesDir(null), "data/$profile/user.yaml").readText()
            assertTrue("Menu must persist the disabled value", Regex("(?m)^\\s+ascii_mode: false\\s*$").containsMatchIn(config))
            activateAction(11) // Rebuild the engine and restore the saved disabled value.
            expectRimeState("direct_smoke", false)
            assertEquals(english, mode().shortText)
        }
    }

    @Test fun modeMenuWithoutSaveOptionsStaysSessionLocal(): Unit = runBlocking {
        connection.runOnReady {
            val mode = statusArea().first { it.name == "rime" }.menu!!.first { it.name == "ascii_mode" }
            activateAction(mode.id)
            expectRimeState("direct_smoke", true)
            // The live reused session keeps the value across ordinary clients, but it remains
            // session-local: a fresh native session must not restore it.
            startInputSession(invalidateInputSession(), "frontend.mode-menu.local")
            expectRimeState("direct_smoke", true)
            activateAction(11)
            expectRimeState("direct_smoke", false)
            val file = File(context.getExternalFilesDir(null), "data/$profile/user.yaml")
            val config = if (file.exists()) file.readText() else ""
            assertFalse("An unlisted option must not be saved", Regex("(?m)^\\s+ascii_mode:").containsMatchIn(config))
        }
    }

    @Test fun newSessionsRespectRimeSchemaOrder(): Unit = runBlocking {
        org.junit.Assume.assumeTrue("Uses the disposable smoke fixture", fixtureArchive == null)
        connection.runOnReady {
            selectTestSchema("second")
            expectRimeState("second", ascii = false)
            startInputSession(invalidateInputSession(), "frontend.test")
            expectRimeState("second", ascii = false)

            // Ordinary cross-application reuse keeps the live schema selection.
            startInputSession(invalidateInputSession(), "frontend.schema.other")
            expectRimeState("second", ascii = false)

            // fix_schema_list_order chooses the first schema when deploy or sync creates a fresh native session.
            activateAction(11)
            expectRimeState("direct_smoke", ascii = false)
            selectTestSchema("second")
            activateAction(12)
            expectRimeState("direct_smoke", ascii = false)
        }
    }

    @Test fun newSessionsKeepRimeRecentSchema(): Unit = runBlocking {
        org.junit.Assume.assumeTrue("Uses the disposable smoke fixture", fixtureArchive == null)
        connection.runOnReady {
            selectTestSchema("second")
            expectRimeState("second", ascii = false)
            // Ordinary cross-application reuse keeps the live selection.
            startInputSession(invalidateInputSession(), "frontend.recent-schema.other")
            expectRimeState("second", ascii = false)
            // Deployment creates a fresh native session; without fixed ordering, librime restores the recent schema itself.
            activateAction(11)
            expectRimeState("second", ascii = false)
            startInputSession(invalidateInputSession(), "frontend.recent-schema.restarted")
            expectRimeState("second", ascii = false)
        }
    }

    @Test fun newApplicationDoesNotInheritInlineAscii(): Unit = runBlocking {
        org.junit.Assume.assumeTrue("Uses the disposable smoke fixture", fixtureArchive == null)
        connection.runOnReady {
            sendKey('N')
            expectRimeState("direct_smoke", ascii = true)
            assertEquals("N", inputPanelCached.preedit.toString())
            // Reuse still clears composition, ending the temporary inline ASCII state.
            startInputSession(invalidateInputSession(), "frontend.inline-ascii.other")
            expectRimeState("direct_smoke", ascii = false)
            assertTrue(inputPanelCached.preedit.isEmpty())
        }
    }

    private fun writeReloadFixture(directory: File, label: String, option: String) {
        val original = instrumentation.context.assets.open("smoke/direct_smoke.schema.yaml")
            .bufferedReader().use { it.readText() }.replace("\r\n", "\n")
        val schema = File(directory, "direct_smoke.schema.yaml")
        val previousTime = schema.lastModified()
        schema.writeText(original
            .replace("name: 直连测试", "name: $label")
            .replace("engine:\n", "  - name: reload_$option\n    states: [关闭, 开启]\nengine:\n")
            .replace("  translators: [table_translator]", "  translators: [table_translator]\n  filters: [lua_filter@*redeploy_probe]"))
        if (previousTime > 0) check(schema.setLastModified(previousTime)) // Force redeploy even with preserved mtimes.
        File(directory, "lua").mkdirs()
        File(directory, "lua/redeploy_probe.lua").writeText("""
local label = "$label"
local software = rime_api.get_distribution_code_name() .. " " .. rime_api.get_distribution_version()
return function(input, env)
  for candidate in input:iter() do
    local result = ShadowCandidate(candidate, candidate.type, candidate.text, label .. ":" .. software)
    yield(result)
  end
end
""".trimIndent())
    }
    @Test fun redeployReloadsLuaAndSchema(): Unit = runBlocking {
        org.junit.Assume.assumeTrue("Uses the disposable smoke fixture", fixtureArchive == null)
        val directory = File(context.getExternalFilesDir(null), "data/$profile")
        suspend fun expectLoaded(label: String, option: String) {
            connection.runOnReady {
                assertTrue(acceptsInput)
                assertEquals(label, currentIme().subMode.label)
                assertEquals(listOf("reload_$option"), statusArea().filter { it.name.startsWith("reload_") }.map { it.name })
                sendKey('n', KeyState.Virtual.state); sendKey('i', KeyState.Virtual.state)
                val words = getCandidates(0, 10)
                assertEquals(listOf("你", "泥", "拟", "逆"), words.map { it.text })
                assertTrue("Lua must see the new source and the APK's Chinese distribution/version",
                    words.all { it.comment == "$label:rime-lince-android ${BuildConfig.VERSION_NAME}" })
                assertTrue(selectGlobal(0))
            }
            assertEquals("你", withTimeout(10_000) { commits.receive() })
        }
        expectLoaded("部署前", "before") // Populate Lua require()'s module cache.
        for ((label, option, settingsEntry) in listOf(Triple("部署后", "after", true), Triple("再次部署", "again", false))) {
            writeReloadFixture(directory, label, option)
            File(directory, "third.schema.yaml").writeText(File(directory, "second.schema.yaml").readText()
                .replace("schema_id: second", "schema_id: third").replace("name: 第二方案", "name: 新增方案"))
            val default = File(directory, "default.yaml")
            val previousTime = default.lastModified()
            default.writeText(default.readText().replace("- schema: second", "- schema: third"))
            check(default.setLastModified(previousTime))
            connection.runOnReady {
                val previousGeneration = inputSession
                if (settingsEntry) setAddonSubConfig("rime", "deploy", RawConfig())
                else activateAction(11) // The expanded status area's deployment action.
                assertNotEquals(previousGeneration, inputSession)
                assertEquals(listOf(label, "新增方案"), SubModeManager.resolveSchemaMenuEntries(statusArea()).map { it.first })
            }
            expectLoaded(label, option)
        }
        assertNull("Deployment must not replay an old commit", withTimeoutOrNull(250) { commits.receive() })
    }
    /** Reproducible adapter measurements; deliberately not a UI latency benchmark. */
    @Test fun replayPerformanceWorkload(): Unit = runBlocking {
        val eventCounts = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connection.runImmediately { eventFlow }.collect {
                eventCounts.getOrPut(it.javaClass.simpleName) { java.util.concurrent.atomic.AtomicInteger() }.incrementAndGet()
            }
        }
        val durations = mutableListOf<Long>()
        val delivered = mutableListOf<String>()
        var previousEntry = connection.runImmediately { inputMethodEntryCached }
        var entryIdentityChanges = 0
        val inputs = if (fixtureArchive == null) listOf("ni") else listOf("nihao", "zhongguo", "shurufa", "wode", "xingneng", "zhongzhou", "fangan", "zhongwen")
        suspend fun word(input: String, measure: Boolean) {
            for (key in input.map { it.toString() } + "space") {
                val start = System.nanoTime()
                val nextEntry = connection.runOnReady {
                    sendKey(key, KeyState.Virtual.state)
                    inputMethodEntryCached
                }
                if (measure && nextEntry !== previousEntry) entryIdentityChanges++
                previousEntry = nextEntry
                if (measure) durations += System.nanoTime() - start
            }
            val text = withTimeout(30_000) { commits.receive() }
            if (fixtureArchive == null) assertEquals("Every replayed word must commit exactly once", "你", text)
            else assertTrue("Wanxiang must produce a Chinese commit", text.any { it.code in 0x3400..0x9fff })
            if (measure) delivered += text
        }
        try {
            repeat(20) { word(inputs[it % inputs.size], false) }
            val modelMapped = fixtureArchive != null && File("/proc/self/maps").readText().contains("wanxiang-lts-zh-hans.gram")
            delay(150)
            Runtime.getRuntime().gc()
            delay(100)
            fun runtimeStat(name: String) = android.os.Debug.getRuntimeStat(name)?.toLongOrNull()
            val objectsBefore = runtimeStat("art.gc.objects-allocated")
            val bytesBefore = runtimeStat("art.gc.bytes-allocated")
            eventCounts.clear()
            repeat(100) { word(inputs[it % inputs.size], true) }
            delay(150)
            val objectsAfter = runtimeStat("art.gc.objects-allocated")
            val bytesAfter = runtimeStat("art.gc.bytes-allocated")
            assertNull("No duplicate commits after replay", withTimeoutOrNull(250) { commits.receive() })
            val sorted = durations.sorted()
            fun percentile(p: Int) = sorted[((sorted.size * p + 99) / 100 - 1).coerceAtLeast(0)] / 1_000_000.0
            val result = org.json.JSONObject().apply {
                put("metric", "sendKey completion including adapter and native owner; not input-to-display latency")
                put("harness_commit", BuildConfig.BUILD_GIT_HASH)
                put("fixture", fixtureArchive ?: "bundled-smoke")
                put("long_string_fixture", longStringFixture)
                put("heavy_algebra_fixture", heavyAlgebraFixture)
                put("model_mapped", modelMapped)
                put("commits", org.json.JSONArray(delivered))
                put("words", 100)
                put("keys", sorted.size)
                put("p50_ms", percentile(50)); put("p95_ms", percentile(95)); put("p99_ms", percentile(99))
                put("entry_identity_changes", entryIdentityChanges)
                put("art_objects_allocated", if (objectsBefore != null && objectsAfter != null) objectsAfter - objectsBefore else org.json.JSONObject.NULL)
                put("art_bytes_allocated", if (bytesBefore != null && bytesAfter != null) bytesAfter - bytesBefore else org.json.JSONObject.NULL)
                put("events", org.json.JSONObject(eventCounts.mapValues { it.value.get() }))
            }
            File(context.filesDir, "direct-rime-replay.json").writeText(result.toString(2))
            android.util.Log.i("DirectRimeReplay", result.toString())
        } finally { collector.cancelAndJoin() }
    }

    /** Exercises the same ordered service queue used by soft-key actions. */
    @Test fun serviceQueuePerformanceWorkload(): Unit = runBlocking {
        val component = "${context.packageName}/org.fcitx.fcitx5.android.input.FcitxInputMethodService"
        val previous = shell("settings get secure default_input_method")
        val previousShowImeWithHardKeyboard = shell("settings get secure show_ime_with_hard_keyboard")
        check(previousShowImeWithHardKeyboard == "null" || previousShowImeWithHardKeyboard.toIntOrNull() != null)
        val enabled = component in shell("ime list -s")
        val prefs = AppPrefs.getInstance()
        val oldFloating = prefs.candidates.mode.getValue()
        val oldLayout = prefs.keyboard.textKeyboardLayoutProfile.getValue()
        val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager
        var activity: RimeImportActivity? = null
        val forwardedBackspaces = java.util.concurrent.atomic.AtomicInteger()
        val eventFlow = connection.runImmediately { eventFlow }
        val eventCollector = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            eventFlow.collect { event ->
                if (event is FcitxEvent.KeyEvent && event.data.sym.sym == FcitxKeyMapping.FcitxKey_BackSpace)
                    forwardedBackspaces.incrementAndGet()
            }
        }
        fun descendants(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
        }
        fun inputView(): InputView? {
            var result: InputView? = null
            instrumentation.runOnMainSync {
                result = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                    .filterIsInstance<InputView>().firstOrNull { it.isShown && it.service.isInputViewShown }
            }
            return result
        }
        fun editorLength(editor: EditText): Int {
            var length = -1
            instrumentation.runOnMainSync { length = editor.length() }
            return length
        }
        suspend fun deleteWorkload(
            service: org.fcitx.fcitx5.android.input.FcitxInputMethodService,
            count: Int,
            intervalMs: Long,
            initialDelayMs: Long,
            traceName: String
        ): Long {
            val jobs = ArrayList<Job>(count)
            val started = SystemClock.elapsedRealtimeNanos()
            android.os.Trace.beginSection(traceName)
            try {
                if (initialDelayMs > 0) {
                    jobs += service.postFcitxKeyJob { sendKey("BackSpace", KeyState.Virtual.state) }
                    delay(initialDelayMs)
                }
                repeat(count - jobs.size) {
                    jobs += service.postFcitxKeyJob { sendKey("BackSpace", KeyState.Virtual.state) }
                    if (intervalMs > 0) delay(intervalMs)
                }
                jobs.joinAll()
            } finally {
                android.os.Trace.endSection()
            }
            return SystemClock.elapsedRealtimeNanos() - started
        }
        try {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("settings put secure show_ime_with_hard_keyboard 1")
            instrumentation.runOnMainSync {
                prefs.candidates.mode.setValue(FloatingCandidatesMode.Disabled)
                prefs.keyboard.textKeyboardLayoutProfile.setValue("default")
            }
            shell("ime enable $component"); shell("ime set $component")
            activity = instrumentation.startActivitySync(Intent(context, RimeImportActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as RimeImportActivity
            val host = requireNotNull(activity)
            val editor = host.findViewById<EditText>(R.id.direct_rime_test_editor)
            val sourceLength = 600
            instrumentation.runOnMainSync {
                editor.setText("x".repeat(sourceLength))
                editor.setSelection(editor.length())
                editor.requestFocus()
                imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
            await("Service queue workload needs a settled editor and IME") {
                var focused = false
                instrumentation.runOnMainSync {
                    focused = host.hasWindowFocus() && editor.hasFocus() && imm.isActive(editor)
                }
                val visible = inputView() != null
                if (focused && !visible)
                    instrumentation.runOnMainSync { imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT) }
                focused && visible
            }
            val service = requireNotNull(inputView()).service
            connection.runOnReady { reset() }
            val repeatDeletes = 41
            val repeatNanos = deleteWorkload(
                service, repeatDeletes,
                org.fcitx.fcitx5.android.input.keyboard.CustomGestureView.RepeatInterval,
                org.fcitx.fcitx5.android.input.keyboard.CustomGestureView.longPressDelay.toLong(),
                "rime.service.workload.user_repeat"
            )
            await("User-rate workload must forward every BackSpace") {
                forwardedBackspaces.get() >= repeatDeletes
            }
            val repeatForwarded = forwardedBackspaces.get()
            assertEquals("User-rate service tasks must not be lost or merged", repeatDeletes, repeatForwarded)
            await("Every forwarded user-rate BackSpace must delete exactly once") {
                editorLength(editor) == sourceLength - repeatForwarded
            }
            val lengthAtRelease = editorLength(editor)
            delay(300)
            assertEquals("No deletion may continue after release", lengthAtRelease, editorLength(editor))

            val burstDeletes = 200
            val burstSourceLength = lengthAtRelease
            val forwardedBeforeBurst = forwardedBackspaces.get()
            val burstNanos = deleteWorkload(
                service, burstDeletes, 0, 0, "rime.service.workload.burst"
            )
            await("Burst workload must forward every BackSpace") {
                forwardedBackspaces.get() - forwardedBeforeBurst >= burstDeletes
            }
            val burstForwarded = forwardedBackspaces.get() - forwardedBeforeBurst
            assertEquals("Burst service tasks must not be lost or merged", burstDeletes, burstForwarded)
            await("Every forwarded burst BackSpace must drain without merging or loss") {
                editorLength(editor) == burstSourceLength - burstForwarded
            }
            val lengthAfterBurst = editorLength(editor)
            delay(300)
            assertEquals("A drained burst must stay drained", lengthAfterBurst, editorLength(editor))

            File(context.filesDir, "direct-rime-service-queue.json").writeText(org.json.JSONObject().apply {
                put("harness_commit", BuildConfig.BUILD_GIT_HASH)
                put("user_repeat_enqueued", repeatDeletes)
                put("user_repeat_forwarded", repeatForwarded)
                put("user_repeat_deleted", sourceLength - lengthAtRelease)
                put("user_repeat_interval_ms", org.fcitx.fcitx5.android.input.keyboard.CustomGestureView.RepeatInterval)
                put("user_repeat_initial_delay_ms", org.fcitx.fcitx5.android.input.keyboard.CustomGestureView.longPressDelay)
                put("user_repeat_elapsed_ms", repeatNanos / 1_000_000.0)
                put("burst_enqueued", burstDeletes)
                put("burst_forwarded", burstForwarded)
                put("burst_deleted", burstSourceLength - lengthAfterBurst)
                put("burst_elapsed_ms", burstNanos / 1_000_000.0)
                put("post_release_length", lengthAtRelease)
                put("post_burst_length", lengthAfterBurst)
            }.toString(2))
        } finally {
            eventCollector.cancelAndJoin()
            activity?.let { instrumentation.runOnMainSync { it.finish() } }
            instrumentation.runOnMainSync {
                prefs.candidates.mode.setValue(oldFloating)
                prefs.keyboard.textKeyboardLayoutProfile.setValue(oldLayout)
            }
            if (previousShowImeWithHardKeyboard == "null") shell("settings delete secure show_ime_with_hard_keyboard")
            else shell("settings put secure show_ime_with_hard_keyboard $previousShowImeWithHardKeyboard")
            if (previous.isNotBlank() && previous != "null") shell("ime set $previous")
            if (!enabled) shell("ime disable $component")
        }
    }

    @Test fun schemaCommentsAndSwitchGroupsMatchRime(): Unit = runBlocking {
        val candidates = Channel<Array<CandidateWord>>(Channel.UNLIMITED)
        val flow = connection.runImmediately { eventFlow }
        val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            flow.collect { if (it is FcitxEvent.PagedCandidateEvent && FcitxDaemon.isCurrentInputSession(it.inputSession))
                candidates.send(it.data.candidates) }
        }
        suspend fun expectComment(comment: String) {
            withTimeout(10_000) {
                while (candidates.receive().firstOrNull { it.text == "你" }?.comment != comment) { }
            }
            assertEquals("Expanded candidates must show the same schema comment", comment,
                connection.runOnReady { getCandidates(0, 10) }.first { it.text == "你" }.comment)
        }
        try {
            connection.runOnReady {
                setCandidatePagingMode(1)
                val actions = statusArea()
                val menu = actions.first { it.name == "rime" }.menu!!
                assertFalse("Schema menu must not repeat option switches", menu.any { it.name in
                    listOf("emoji", "comment_off", "tone_hint", "toneless_hint", "raw_input") || it.name.startsWith("select-") })
                assertFalse("Switches without states stay hidden", actions.any { it.name == "internal_hint" })
                val groups = actions.filter { it.menu?.size == 3 }
                assertEquals("Each options group needs its own button", 2, groups.size)
                assertEquals("原编码", groups.first { it.name == "select-raw_input" }.shortText)
                assertEquals("注释关", groups.first { it.name == "select-comment_off" }.shortText)
                val toggle = actions.first { it.name == "emoji" }
                assertEquals("表情关 → 表情开", toggle.shortText)
                activateAction(toggle.id)
                assertEquals("表情开 → 表情关", statusArea().first { it.name == "emoji" }.shortText)
                sendKey('n', KeyState.Virtual.state); sendKey('i', KeyState.Virtual.state)
            }
            expectComment("")
            for ((option, label, comment) in listOf(Triple("tone_hint", "有声调", "nǐ"),
                Triple("toneless_hint", "无声调", "ni"), Triple("comment_off", "注释关", ""))) {
                connection.runOnReady {
                    val group = statusArea().first { it.name == "select-comment_off" }
                    activateAction(group.menu!!.first { it.name == option }.id)
                    val changed = statusArea().first { it.name == group.name }
                    assertEquals(label, changed.shortText)
                    assertEquals(listOf(option), changed.menu!!.filter { it.isChecked }.map { it.name })
                    assertEquals("原编码", statusArea().first { it.name == "select-raw_input" }.shortText)
                }
                expectComment(comment)
            }
        } finally { collector.cancelAndJoin(); candidates.close() }
    }
    @Test fun wanxiangAdvancedReadsPreserveDeployedFilesAndChineseInput(): Unit = runBlocking {
        val directory = File(context.getExternalFilesDir(null), "data/$profile")
        val paths = listOf("default.yaml", "wanxiang.schema.yaml", "build/default.yaml", "build/wanxiang.schema.yaml")
        val original = paths.associateWith { path -> File(directory, path).let { it.readText() to it.lastModified() } }
        connection.runOnReady {
            val generation = inputSession
            repeat(3) {
                assertNotNull(getAddonSubConfig("rime", "wanxiang-settings/default.yaml")["Snapshot"])
                assertNotNull(getAddonSubConfig("rime", "wanxiang-settings/wanxiang.schema.yaml")["Snapshot"])
            }
            assertEquals(generation, inputSession)
            assertEquals(original, paths.associateWith { path -> File(directory, path).let { it.readText() to it.lastModified() } })
            // Reproduce the previous reader's damage, then exercise the real repair path.
            assertTrue(File(directory, "build/default.yaml").delete())
            setAddonSubConfig("rime", "wanxiang-settings-repair", RawConfig(arrayOf(
                RawConfig("Profile", profile), RawConfig("Path", directory.canonicalPath))))
            assertTrue(File(directory, "build/default.yaml").isFile)
            sendKey('n', KeyState.Virtual.state); sendKey('i', KeyState.Virtual.state)
            assertEquals("ni", inputPanelCached.preedit.toString())
            assertEquals("你", getCandidates(0, 1).single().text)
            assertTrue(select(0))
        }
        assertEquals("你", withTimeout(10_000) { commits.receive() })
    }

    @Test fun candidateSchemaAndEditorContracts(): Unit = runBlocking {
        connection.runOnReady {
            assertTrue(ConfigDescriptor.parseTopLevel(getImConfig("rime")["desc"]).isRight())
            sendKey('n', KeyState.Virtual.state); sendKey('i', KeyState.Virtual.state)
            assertEquals("ni", inputPanelCached.preedit.toString())
            assertTrue(clientPreeditCached.isEmpty())
            assertEquals(listOf("你", "泥", "拟", "逆"), getCandidates(0, 10).map { it.text })
            offsetCandidatePage(1)
            assertTrue(select(0))
        }
        assertEquals("逆", withTimeout(10_000) { commits.receive() })
        connection.runOnReady {
            setCandidatePagingMode(1)
            sendKey('n', KeyState.Virtual.state); sendKey('i', KeyState.Virtual.state)
            assertTrue(selectGlobal(1))
        }
        assertEquals("泥", withTimeout(10_000) { commits.receive() })
        connection.runOnReady {
            setCandidatePagingMode(1)
            val menu = SubModeManager.resolveSchemaMenuEntries(statusArea())
            assertEquals(listOf("直连测试", "第二方案"), menu.map { it.first })
            toggleIme()
            activateAction(menu[1].second)
            assertEquals("fcitx-rime:second", currentIme().subMode.icon)
            assertEquals("第二方案", currentIme().subMode.label)
            activateIme("keyboard-us") // A stale system subtype during first bind.
            activateAction(menu[0].second)
            setImConfig("rime", RawConfig(arrayOf(RawConfig("PreeditMode", "ComposingText"))))
            sendKey('n', KeyState.Virtual.state); sendKey('i', KeyState.Virtual.state)
            assertEquals("ni", clientPreeditCached.toString())
            val expired = inputSession
            startInputSession(invalidateInputSession(), "editor.two")
            assertNotEquals(expired, inputSession)
            assertTrue(clientPreeditCached.isEmpty())
            sendKey('h', KeyState.Virtual.state); sendKey('a', KeyState.Virtual.state); sendKey('o', KeyState.Virtual.state)
            select(0)
        }
        assertEquals("好", withTimeout(10_000) { commits.receive() })
        assertNull("A UI refresh must not repeat a commit", withTimeoutOrNull(250) { commits.receive() })
    }
    @Test fun bindingReplayPreservesForwardedHardwareKeyPairs(): Unit = runBlocking {
        val forwarded = Channel<FcitxEvent.KeyEvent.Data>(Channel.UNLIMITED)
        val collector = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connection.runImmediately { eventFlow }.collect {
                if (it is FcitxEvent.KeyEvent) forwarded.send(it.data)
            }
        }
        try {
            connection.runOnReady {
                // F12 is unbound in the fixture, so Android receives both halves.
                sendKey("F12", code = 88, timestamp = 1)
                startInputSession(inputSession, "frontend.test")
                sendKey("F12", code = 88, up = true, timestamp = 2)
            }
            val down = withTimeout(10_000) { forwarded.receive() }
            val up = withTimeout(10_000) { forwarded.receive() }
            assertFalse(down.up)
            assertTrue(up.up)
            assertEquals(down.sym, up.sym)
        } finally { collector.cancelAndJoin(); forwarded.close() }
    }
    @Test fun silentNonEditorCanBePromotedWithoutDroppingItsFirstKey(): Unit = runBlocking {
        val generation = FcitxDaemon.invalidateInputSession()
        FcitxDaemon.prepareInputSession(generation, "frontend.null", CapabilityFlags.DefaultFlags, false)
        connection.runOnReady {
            startInputSession(generation, "frontend.null")
            // Repeated focus/show callbacks for a known non-editor must remain
            // inactive and must not replace its generation behind queued keys.
            focus(true)
            focus(true)
            assertEquals(generation, inputSession)
            assertFalse(acceptsInput)
            assertTrue(inputPanelCached.preedit.isEmpty())
        }
        assertNull(FcitxDaemon.captureInputKey())
        assertTrue(FcitxDaemon.requireInputSession())
        val first = FcitxDaemon.captureInputKey()!!
        // Engine readiness may re-apply the original TYPE_NULL descriptor after
        // the first key was accepted. It must preserve that pending key demand.
        FcitxDaemon.prepareInputSession(generation, "frontend.null.updated", CapabilityFlags.DefaultFlags, false)
        connection.runOnReady {
            startInputSession(generation, "frontend.null")
            assertEquals("Promoting a non-editor must not change its generation", generation, inputSession)
            assertTrue(FcitxDaemon.canDeliverInputKey(first))
            sendKey('n', KeyState.Virtual.state)
            sendKey('i', KeyState.Virtual.state)
            assertTrue(select(0))
        }
        FcitxDaemon.releaseInputKey(first)
        assertEquals("你", withTimeout(10_000) { commits.receive() })
    }
    /** Only invoked by the isolated diagnostic workflow with the checksum-pinned full fixture. */
    @Test fun diagnoseColdCandidateCore(): Unit = runBlocking {
        org.junit.Assume.assumeTrue(fixtureArchive != null &&
            InstrumentationRegistry.getArguments().getString("probeCold") == "true")
        val records = org.json.JSONArray()
        repeat(6) { round ->
            val record = org.json.JSONObject().put("round", round)
            connection.runOnReady {
                val before = System.nanoTime()
                startInputSession(invalidateInputSession(), "diagnostic.client.$round")
                record.put("bind_ms", (System.nanoTime() - before) / 1e6)
                for ((index, key) in "nihao".withIndex()) {
                    val start = System.nanoTime()
                    sendKey(key, KeyState.Virtual.state)
                    record.put("key_${index + 1}_ms", (System.nanoTime() - start) / 1e6)
                }
                val start = System.nanoTime()
                assertTrue(select(0))
                record.put("select_ms", (System.nanoTime() - start) / 1e6)
            }
            val commit = withTimeout(30_000) { commits.receive() }
            assertTrue(commit.any { it.code in 0x3400..0x9fff })
            record.put("commit_chars", commit.length)
            records.put(record)
        }
        assertNull("No duplicate commits", withTimeoutOrNull(250) { commits.receive() })
        assertTrue("The LTS model must be mapped", File("/proc/self/maps").readText().contains("wanxiang-lts-zh-hans.gram"))
        val report = org.json.JSONObject()
            .put("source", BuildConfig.BUILD_GIT_HASH).put("records", records)
            .put("metric", "Current Debug backend operation completion; not phone/UI latency or a before/after comparison")
        File(context.filesDir, "direct-rime-cold-probe.json").writeText(report.toString(2))
        // AGP may uninstall the target after connected tests. Preserve the report in
        // logcat before that teardown; do not depend on run-as after the test runner exits.
        android.util.Log.i("DirectRimeColdProbe", report.toString())
    }
    @Test fun modeAndSchemaHintsExpireWithoutReplayingCommits(): Unit = runBlocking {
        val catalogueStarted = SystemClock.uptimeMillis()
        val control = Key.parse("Control_L")
        val catalogueMs = SystemClock.uptimeMillis() - catalogueStarted
        connection.runOnReady {
            assertTrue("New sessions must not show a switch hint", inputPanelCached.auxUp.isEmpty())
            toggleIme()
            assertEquals(context.getString(R.string.direct_rime_ascii_mode), inputPanelCached.auxUp.toString())
            // Releasing a key must not immediately erase a mode hint.
            val generation = inputSession
            val releaseStarted = SystemClock.uptimeMillis()
            sendKey(control.sym, KeyState.Virtual.state, up = true)
            File(context.filesDir, "direct-rime-hint-release.json").writeText(org.json.JSONObject()
                .put("runtime_version", context.packageManager.getPackageInfo(context.packageName, 0).versionName)
                .put("catalogue_init_ms", catalogueMs).put("release_ms", SystemClock.uptimeMillis() - releaseStarted)
                .put("generation_before", generation).put("generation_after", inputSession)
                .put("hint_after_release", inputPanelCached.auxUp.toString()).toString(2))
            assertEquals("The release check must stay in the same editor", generation, inputSession)
            assertTrue("A release must not clear a hint before its deadline", inputPanelCached.auxUp.isNotEmpty())
            statusHintPresented(inputPanelCached.statusHintId, SystemClock.uptimeMillis()) // Model the UI's first visible frame.
        }
        delay(1800)
        connection.runOnReady {
            assertTrue("Mode hints should expire", inputPanelCached.auxUp.isEmpty())
            toggleIme()
            assertEquals(context.getString(R.string.direct_rime_chinese_mode), inputPanelCached.auxUp.toString())
            val second = statusArea().first { it.name == "rime" }.menu!!.first { it.name == "second" }
            activateAction(second.id)
            assertEquals("第二方案", inputPanelCached.auxUp.toString())
            sendKey('n', KeyState.Virtual.state)
            assertTrue("Typing must replace the hint with composition", inputPanelCached.auxUp.isEmpty())
            sendKey('i', KeyState.Virtual.state)
            select(0)
        }
        assertEquals("你", withTimeout(10_000) { commits.receive() })
        delay(1800)
        assertNull("Hint expiry must never replay a commit", withTimeoutOrNull(250) { commits.receive() })
        connection.runOnReady {
            toggleIme()
            startInputSession(invalidateInputSession(), "hint.new-editor")
            assertTrue("Hints must not leak across input sessions", inputPanelCached.auxUp.isEmpty())
        }
    }

    private fun writePunctuationFixture(directory: File) {
        val schema = File(directory, "direct_smoke.schema.yaml")
        val text = schema.readText().replace("\r\n", "\n")
        check(text.contains("[ascii_composer, speller,"))
        check(text.contains("[ascii_segmentor, abc_segmentor,"))
        check(text.contains("[table_translator]"))
        schema.writeText(text
            .replace("[ascii_composer, speller,", "[ascii_composer, punctuator, speller,")
            .replace("[ascii_segmentor, abc_segmentor,", "[ascii_segmentor, punct_segmentor, abc_segmentor,")
            .replace("[table_translator]", "[punct_translator, table_translator]") + """

            punctuator:
              half_shape:
                ".": { commit: "。" }
                ",": { commit: "，" }
            """.trimIndent() + "\n")
    }

    @Test fun symbolKeysAndPopupsUseRimePunctuation(): Unit = runBlocking {
        keyboardTouchScenario(false, punctuation = true)
    }

    @Test fun originalKeyboardCanTypeUsingTouch(): Unit = runBlocking { keyboardTouchScenario(false) }

    @Test fun hostContextSurvivesTouchCompositionAndClearsAfterCommit(): Unit = runBlocking {
        keyboardTouchScenario(false, hostContextProbe = true)
    }

    @Test fun compactKeyboardsTypeUsingFullBundledResources(): Unit = runBlocking {
        keyboardTouchScenario(false, compact = true)
    }

    @Test fun immediateTypingAndCandidateTapAfterRebind(): Unit = runBlocking { keyboardTouchScenario(true) }

    @Test fun idlePreloadedPickersReuseViewsAndCommitUsingTouch(): Unit = runBlocking {
        keyboardTouchScenario(false, pickers = true)
    }

    @Test fun letterMacroTouchesComposeAndCommitOnce(): Unit = runBlocking {
        keyboardTouchScenario(false, macroLetters = true)
    }

    @Test fun statusAreaOmitsAutomaticSchemaAndOptionMenus(): Unit = runBlocking {
        val component = "${context.packageName}/org.fcitx.fcitx5.android.input.FcitxInputMethodService"
        val previous = shell("settings get secure default_input_method")
        val enabled = component in shell("ime list -s")
        var activity: RimeImportActivity? = null
        fun descendants(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
        }
        fun inputView(): InputView? {
            var result: InputView? = null
            instrumentation.runOnMainSync {
                result = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                    .filterIsInstance<InputView>().firstOrNull { it.isShown && it.service.isInputViewShown }
            }
            return result
        }
        fun visibleText(text: String): android.widget.TextView? {
            var result: android.widget.TextView? = null
            instrumentation.runOnMainSync {
                result = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                    .filterIsInstance<android.widget.TextView>().firstOrNull {
                        it.isShown && it.text.toString() == text && it.getGlobalVisibleRect(Rect())
                    }
            }
            return result
        }
        fun tap(view: View) {
            var bounds: Rect? = null
            var stable = 0
            await("The visible touch target must settle") {
                var next: Rect? = null
                instrumentation.runOnMainSync {
                    val visible = Rect()
                    if (view.isShown && view.getLocalVisibleRect(visible) && !visible.isEmpty) {
                        val origin = IntArray(2)
                        view.getLocationOnScreen(origin)
                        next = Rect(visible).apply { offset(origin[0], origin[1]) }
                    }
                }
                stable = if (next != null && next == bounds) stable + 1 else 0
                bounds = next
                stable >= 5
            }
            val target = bounds!!
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    target.exactCenterX(), target.exactCenterY(), 0)
                event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
                finally { event.recycle() }
            }
        }
        try {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("settings put secure show_ime_with_hard_keyboard 1")
            shell("ime enable $component"); shell("ime set $component")
            activity = instrumentation.startActivitySync(Intent(context, RimeImportActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as RimeImportActivity
            val editor = activity.findViewById<EditText>(R.id.direct_rime_test_editor)
            instrumentation.runOnMainSync {
                editor.requestFocus()
                (context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
            await("The actual editor and keyboard must be attached") {
                val service = inputView()?.service
                var attached = false
                instrumentation.runOnMainSync {
                    attached = service?.currentInputEditorInfo?.fieldId == editor.id &&
                        service?.editorSession?.capture()?.isCurrent() == true
                }
                attached
            }
            for (ascii in listOf(false, true)) {
                connection.runOnReady {
                    if (ascii) toggleIme()
                    expectRimeState("direct_smoke", ascii)
                }
                val input = inputView()!!
                instrumentation.runOnMainSync { input.executeButtonAction("more") }
                lateinit var grid: androidx.recyclerview.widget.RecyclerView
                var position = -1
                instrumentation.runOnMainSync {
                    grid = descendants(input).filterIsInstance<androidx.recyclerview.widget.RecyclerView>()
                        .first { it.adapter is org.fcitx.fcitx5.android.input.status.StatusAreaAdapter }
                }
                // onAttached reads actions on the owner before posting adapter updates to main.
                // A newly attached status window can therefore still have an empty adapter.
                await("Status area must load its configured controls") {
                    instrumentation.runOnMainSync {
                        val adapter = grid.adapter as org.fcitx.fcitx5.android.input.status.StatusAreaAdapter
                        val hidden = connection.runImmediately {
                            setOf("rime") + RimeSwitches.controls(statusAreaActionsCached, inputSession).map { it.action.name }
                        }
                        assertFalse("Scheme/options are managed in settings", adapter.entries.any {
                            (it as? org.fcitx.fcitx5.android.input.status.StatusAreaEntry.Fcitx)?.action?.name in hidden
                        })
                        position = adapter.entries.indexOfFirst { it is org.fcitx.fcitx5.android.input.status.StatusAreaEntry.ActionEntry }
                    }
                    position >= 0
                }
            }
        } finally {
            activity?.let { instrumentation.runOnMainSync { it.finish() } }
            if (previous.isNotBlank() && previous != "null") shell("ime set $previous")
            if (!enabled) shell("ime disable $component")
        }
    }

    @Test fun candidateActionMenuCannotOutliveItsEditor(): Unit = runBlocking {
        val component = "${context.packageName}/org.fcitx.fcitx5.android.input.FcitxInputMethodService"
        val previous = shell("settings get secure default_input_method")
        val prefs = AppPrefs.getInstance()
        val oldFloating = prefs.candidates.mode.getValue()
        val oldLayout = prefs.keyboard.textKeyboardLayoutProfile.getValue()
        val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager
        var activity: RimeImportActivity? = null
        fun descendants(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
        }
        fun inputView(): InputView? {
            fun find() = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                .filterIsInstance<InputView>().firstOrNull { it.isShown }
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return find()
            var result: InputView? = null
            instrumentation.runOnMainSync {
                result = find()
            }
            return result
        }
        fun menuVisible(): Boolean {
            var visible = false
            instrumentation.runOnMainSync {
                visible = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                    .filterIsInstance<android.widget.TextView>().any { it.isShown && it.text.toString() == "忘记此词" }
            }
            return visible
        }
        try {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("settings put secure show_ime_with_hard_keyboard 1")
            instrumentation.runOnMainSync {
                prefs.candidates.mode.setValue(FloatingCandidatesMode.Disabled)
                prefs.keyboard.textKeyboardLayoutProfile.setValue("default")
            }
            shell("ime enable $component"); shell("ime set $component")
            activity = instrumentation.startActivitySync(Intent(context, RimeImportActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as RimeImportActivity
            val editor = activity!!.findViewById<EditText>(R.id.direct_rime_test_editor)
            instrumentation.runOnMainSync {
                editor.inputType = InputType.TYPE_CLASS_TEXT
                editor.setText("")
                editor.requestFocus()
                imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
            var generation = Long.MIN_VALUE
            var stableSince = SystemClock.uptimeMillis()
            await("The candidate menu needs a settled visible editor") {
                var settled = false
                instrumentation.runOnMainSync {
                    // Observe the active editor and its generation together: waiting for Main
                    // must not combine an earlier TYPE_NULL binding with a later visible editor.
                    val before = connection.runImmediately { inputSession }
                    val service = inputView()?.service
                    val editorReady = service?.isInputViewShown == true &&
                        service.currentInputEditorInfo?.fieldId == editor.id &&
                        service.currentInputEditorInfo?.inputType == editor.inputType &&
                        activity!!.hasWindowFocus() && editor.hasFocus() && imm.isActive(editor)
                    val next = connection.runImmediately { inputSession }
                    val now = SystemClock.uptimeMillis()
                    if (!editorReady || before != next || next != generation) {
                        generation = next
                        stableSince = now
                    }
                    settled = editorReady && before == next && now - stableSince >= 750
                }
                settled
            }
            connection.runOnReady { sendKey('n'); sendKey('i') }
            var menuGeneration = Long.MIN_VALUE
            val field = org.fcitx.fcitx5.android.input.BaseInputView::class.java.getDeclaredField("displayedCandidateContext")
                .apply { isAccessible = true }
            await("Candidate view must bind the Chinese fixture from its current producer") {
                var opened = false
                instrumentation.runOnMainSync {
                    val view = inputView() ?: return@runOnMainSync
                    val producerContext = requireNotNull(connection.runImmediately { candidateActionContext })
                    // sendKey completes on the owner before Main necessarily collects its candidates.
                    // A matching word alone may still belong to an earlier candidate publication.
                    if (field.get(view) != producerContext) return@runOnMainSync
                    val anchor = descendants(view)
                        .filterIsInstance<org.fcitx.fcitx5.android.input.keyboard.CustomGestureView>()
                        .firstOrNull { root -> descendants(root).filterIsInstance<android.widget.TextView>()
                            .any { it.text.toString() == "你" } } ?: return@runOnMainSync
                    assertTrue("Candidate view must handle events", view.handleEvents)
                    assertTrue("The original view must own the service", view.service.inputView === view)
                    assertNotNull("The editor session must still be active", view.service.editorSession.capture())
                    menuGeneration = connection.runImmediately { inputSession }
                    assertEquals("Candidate preparation must not rebind the settled editor", generation, menuGeneration)
                    assertEquals("Candidate producer must belong to the active editor", menuGeneration, producerContext.inputSession)
                    assertEquals("Displayed candidates must keep their producer context", producerContext, field.get(view))
                    view.showCandidateActionMenu(0, "你", anchor)
                    opened = true
                }
                opened
            }
            await("The current candidate action menu must be usable") { menuVisible() }
            delay(800)
            assertTrue("The current candidate menu must stay open", menuVisible())
            instrumentation.runOnMainSync {
                assertTrue("Candidate actions must keep the editor window focused", activity!!.hasWindowFocus())
                assertTrue(editor.hasFocus())
                val menu = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                    .filterIsInstance<android.widget.TextView>().first { it.isShown && it.text.toString() == "忘记此词" }
                val flags = (menu.rootView.layoutParams as WindowManager.LayoutParams).flags
                assertTrue(flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
                assertEquals(0, flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            }
            assertEquals("Candidate actions must not rebind the editor", menuGeneration,
                connection.runImmediately { inputSession })
            shell("screencap -p /data/local/tmp/candidate-menu-current.png")
            instrumentation.runOnMainSync {
                editor.inputType = InputType.TYPE_CLASS_NUMBER
                imm.restartInput(editor)
            }
            await("Changing the editor must dismiss its old candidate actions") { !menuVisible() }
            shell("screencap -p /data/local/tmp/candidate-menu-invalidated.png")
        } finally {
            activity?.let { instrumentation.runOnMainSync { it.finish() } }
            instrumentation.runOnMainSync {
                prefs.candidates.mode.setValue(oldFloating)
                prefs.keyboard.textKeyboardLayoutProfile.setValue(oldLayout)
            }
            if (previous.isNotBlank() && previous != "null") shell("ime set $previous")
        }
    }

    @Test fun schemaMenuKeepsPasswordEditorFocused(): Unit = runBlocking {
        val component = "${context.packageName}/org.fcitx.fcitx5.android.input.FcitxInputMethodService"
        val previous = shell("settings get secure default_input_method")
        val enabled = component in shell("ime list -s")
        val prefs = AppPrefs.getInstance()
        val oldFloating = prefs.candidates.mode.getValue()
        val oldLayout = prefs.keyboard.textKeyboardLayoutProfile.getValue()
        val fixtureText = "1237" // Synthetic text shared by the four editor types.
        val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager
        var activity: RimeImportActivity? = null
        fun descendants(view: View): Sequence<View> = sequence {
            yield(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) yieldAll(descendants(view.getChildAt(i)))
        }
        fun shownInputView() = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
            .filterIsInstance<InputView>().firstOrNull { it.isShown }
        fun menuChoice(): RadioButton? {
            var result: RadioButton? = null
            instrumentation.runOnMainSync {
                result = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                    .filterIsInstance<RadioButton>().firstOrNull { it.isShown && it.text.toString() == "第二方案" }
            }
            return result
        }
        try {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("settings put secure show_ime_with_hard_keyboard 1")
            instrumentation.runOnMainSync {
                prefs.candidates.mode.setValue(FloatingCandidatesMode.Disabled)
                prefs.keyboard.textKeyboardLayoutProfile.setValue("default")
            }
            shell("ime enable $component"); shell("ime set $component")
            activity = instrumentation.startActivitySync(Intent(context, RimeImportActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as RimeImportActivity
            val host = requireNotNull(activity)
            val editor = host.findViewById<EditText>(R.id.direct_rime_test_editor)
            for (type in listOf(InputType.TYPE_CLASS_TEXT,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD)) {
                connection.runOnReady {
                    activateAction(SubModeManager.resolveSchemaMenuEntries(statusArea()).first().second)
                }
                instrumentation.runOnMainSync {
                    editor.inputType = type
                    editor.setText(fixtureText)
                    editor.setSelection(editor.length())
                    editor.requestFocus()
                }
                // Changing inputType restarts the input connection asynchronously. Model the
                // user's explicit focus gesture after that change, instead of relying on a
                // show request submitted against the previous connection.
                val editorBounds = Rect()
                await("The inputType=$type editor must be visible before touching it") {
                    var ready = false
                    instrumentation.runOnMainSync {
                        ready = host.hasWindowFocus() && editor.getGlobalVisibleRect(editorBounds)
                        if (ready) {
                            val origin = IntArray(2)
                            editor.rootView.getLocationOnScreen(origin)
                            editorBounds.offset(origin[0], origin[1])
                        }
                    }
                    ready
                }
                val touchDown = SystemClock.uptimeMillis()
                for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                    val event = MotionEvent.obtain(touchDown, SystemClock.uptimeMillis(), action,
                        editorBounds.exactCenterX(), editorBounds.exactCenterY(), 0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
                    finally { event.recycle() }
                }
                // setInputType can request a connection with the previous round's text and selection.
                // Bind after the real focus gesture and final cursor, before exercising the menu.
                val previousGeneration = connection.runImmediately { inputSession }
                instrumentation.runOnMainSync {
                    editor.setSelection(editor.length())
                    imm.restartInput(editor)
                    imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
                }
                var generation = Long.MIN_VALUE
                var stableSince = SystemClock.uptimeMillis()
                var editorState = ""
                var settledView: InputView? = null
                try {
                    await("Password editor $type must own a settled, visible IME") {
                        instrumentation.runOnMainSync {
                            val view = shownInputView()
                            val info = view?.service?.currentInputEditorInfo
                            val visible = view?.service?.isInputViewShown == true
                            val focused = host.hasWindowFocus() && editor.hasFocus() && imm.isActive(editor)
                            val next = connection.runImmediately { inputSession }
                            val bound = focused && visible && next != previousGeneration && info != null &&
                                info.packageName == host.packageName && info.fieldId == editor.id && info.inputType == type &&
                                info.initialSelStart == fixtureText.length && info.initialSelEnd == fixtureText.length
                            val now = SystemClock.uptimeMillis()
                            if (!bound || generation != next) stableSince = now
                            generation = next
                            editorState = "focused=$focused,visible=$visible,generation=$next,type=${info?.inputType}," +
                                "field=${info?.fieldId},selection=[${info?.initialSelStart},${info?.initialSelEnd}]"
                            if (focused && !visible) imm.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
                            if (bound && now - stableSince >= 750) settledView = view
                        }
                        settledView != null
                    }
                } catch (failure: AssertionError) {
                    shell("screencap -p /data/local/tmp/schema-editor-$type-failure.png")
                    throw AssertionError("${failure.message}; $editorState; ime=${shell("settings get secure default_input_method")}", failure)
                }
                val service = requireNotNull(settledView).service
                val secondSchemaAction = connection.runImmediately {
                    SubModeManager.resolveSchemaMenuEntries(statusAreaActionsCached).first { it.first == "第二方案" }.second
                }
                var focusLosses = 0
                val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (!focused) focusLosses++ }
                instrumentation.runOnMainSync { host.window.decorView.viewTreeObserver.addOnWindowFocusChangeListener(listener) }
                try {
                    fun assertEditorHeld(stage: String) {
                        instrumentation.runOnMainSync {
                            assertTrue("Menu must keep host window focus for inputType=$type", host.hasWindowFocus())
                            assertEquals("Menu must not transiently steal password focus", 0, focusLosses)
                            assertTrue(editor.hasFocus())
                            assertEquals("The tested editor type must reach the IME", type, service.currentInputEditorInfo.inputType)
                            assertTrue("Menu must keep the keyboard visible: $stage, inputType=$type", service.isInputViewShown)
                            assertEquals("Opening a menu must not change editor text", fixtureText, editor.text.toString())
                        }
                        assertEquals("Opening/closing menus must not rebind the editor", generation,
                            connection.runImmediately { inputSession })
                    }
                    suspend fun openMenu() {
                        instrumentation.runOnMainSync {
                            // Exact application-action entry used by MacroStep.AppAction.
                            service.inputView!!.executeButtonAction("rime_schema_menu")
                        }
                        await("Schema menu must stay available in password inputType=$type") { menuChoice() != null }
                        delay(800) // The reported focus/hide cycle occurs about 350 ms after show.
                        val choice = menuChoice()
                        assertNotNull("Schema menu disappeared after showing", choice)
                        val secondSelected = connection.runImmediately {
                            SubModeManager.resolveSelectedSchemaAction(statusAreaActionsCached) == secondSchemaAction
                        }
                        instrumentation.runOnMainSync {
                            assertEquals("Menu selection must use the engine schema, including password mode",
                                secondSelected, choice!!.isChecked)
                            val flags = (choice!!.rootView.layoutParams as WindowManager.LayoutParams).flags
                            assertTrue("The shown menu must not take editor focus",
                                flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
                            assertEquals("AlertDialog must not restore ALT_FOCUSABLE_IM while creating its content",
                                0, flags and WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                        }
                        assertEditorHeld("menu shown")
                    }
                    openMenu()
                    val bounds = Rect()
                    val choice = menuChoice()!!
                    instrumentation.runOnMainSync {
                        val origin = IntArray(2)
                        choice.getLocationOnScreen(origin)
                        bounds.set(origin[0], origin[1], origin[0] + choice.width, origin[1] + choice.height)
                    }
                    val down = SystemClock.uptimeMillis()
                    for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                            bounds.exactCenterX(), bounds.exactCenterY(), 0)
                        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
                        finally { event.recycle() }
                    }
                    await("Touch must activate the selected schema and dismiss its menu") {
                        menuChoice() == null && connection.runImmediately {
                            SubModeManager.resolveSelectedSchemaAction(statusAreaActionsCached) == secondSchemaAction
                        }
                    }
                    assertEquals("Password editors must retain direct-input presentation",
                        if (type == InputType.TYPE_CLASS_TEXT) "第二方案" else "abc",
                        connection.runImmediately { inputMethodEntryCached.subMode.label })
                    delay(500)
                    assertEditorHeld("schema selected")
                    openMenu()
                    shell("input keyevent KEYCODE_BACK")
                    await("Back must dismiss the menu") { menuChoice() == null }
                    delay(500)
                    assertEditorHeld("Back dismissed menu")
                    if (type == InputType.TYPE_CLASS_TEXT) {
                        openMenu()
                        val menu = menuChoice()!!
                        var x = 0
                        var y = 0
                        instrumentation.runOnMainSync {
                            val origin = IntArray(2)
                            menu.rootView.getLocationOnScreen(origin)
                            val menuBounds = Rect(origin[0], origin[1],
                                origin[0] + menu.rootView.width, origin[1] + menu.rootView.height)
                            host.window.decorView.getLocationOnScreen(origin)
                            val hostBounds = Rect(origin[0], origin[1],
                                origin[0] + host.window.decorView.width, origin[1] + host.window.decorView.height)
                            editor.getLocationOnScreen(origin)
                            val targets = listOf(
                                (origin[0] + editor.width / 2) to (origin[1] + editor.height / 2),
                                (menuBounds.left - 2) to menuBounds.centerY(),
                                (menuBounds.right + 2) to menuBounds.centerY(),
                                menuBounds.centerX() to (menuBounds.top - 2),
                                menuBounds.centerX() to (menuBounds.bottom + 2)
                            )
                            val target = targets.firstOrNull { hostBounds.contains(it.first, it.second) &&
                                !menuBounds.contains(it.first, it.second) }
                            assertNotNull("Host window must expose a safe point outside the menu", target)
                            x = target!!.first
                            y = target.second
                            assertFalse("Outside-touch fixture must be outside the menu", menuBounds.contains(x, y))
                        }
                        shell("input tap $x $y")
                        await("Touching outside must dismiss the non-focusable menu") { menuChoice() == null }
                        delay(500)
                        assertEditorHeld("outside touch dismissed menu")
                    }
                    instrumentation.runOnMainSync { editor.setSelection(editor.length()) }
                    shell("input text 7")
                    await("Typing must still reach the same editor after menu dismissal") {
                        var text = ""
                        instrumentation.runOnMainSync { text = editor.text.toString() }
                        text == "12377"
                    }
                } finally {
                    instrumentation.runOnMainSync {
                        host.window.decorView.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
                    }
                }
            }
            shell("input keyevent KEYCODE_BACK")
            await("Back must hide the keyboard normally when no menu is open") {
                var visible = false
                instrumentation.runOnMainSync { visible = shownInputView()?.service?.isInputViewShown == true }
                !visible
            }
        } finally {
            activity?.let { instrumentation.runOnMainSync { it.finish() } }
            instrumentation.runOnMainSync {
                prefs.candidates.mode.setValue(oldFloating)
                prefs.keyboard.textKeyboardLayoutProfile.setValue(oldLayout)
            }
            if (previous.isNotBlank() && previous != "null") shell("ime set $previous")
            if (!enabled) shell("ime disable $component")
        }
    }

    private suspend fun keyboardTouchScenario(
        immediate: Boolean,
        punctuation: Boolean = false,
        macroLetters: Boolean = false,
        pickers: Boolean = false,
        compact: Boolean = false,
        hostContextProbe: Boolean = false,
    ) {
        val component = "${context.packageName}/org.fcitx.fcitx5.android.input.FcitxInputMethodService"
        val previous = shell("settings get secure default_input_method")
        val enabled = component in shell("ime list -s")
        val prefs = AppPrefs.getInstance()
        val oldFloating = prefs.candidates.mode.getValue()
        val oldLayout = prefs.keyboard.textKeyboardLayoutProfile.getValue()
        val oldSymbolLayout = prefs.internal.lastSymbolLayout.getValue()
        val macroProfile = "frontend-macros-${System.nanoTime()}"
        val macroFile = if (macroLetters) requireNotNull(
            org.fcitx.fcitx5.android.input.config.UserConfigFiles.textKeyboardLayoutJson(macroProfile)) else null
        var activity: RimeImportActivity? = null
        var hintView: InputView? = null
        var hintRoot: View? = null
        var hintListener: ViewTreeObserver.OnPreDrawListener? = null
        val hintFrames = org.json.JSONArray()
        val hintPresentations = org.json.JSONArray()
        var restoreHintPresentationCallback: (() -> Unit)? = null
        val hintPanels = java.util.concurrent.ConcurrentLinkedQueue<org.json.JSONObject>()
        var hintEvents: Job? = null
        val observedServices = linkedSetOf<org.fcitx.fcitx5.android.input.FcitxInputMethodService>()
        data class AndroidBinding(val service: org.fcitx.fcitx5.android.input.FcitxInputMethodService, val generation: Int)
        // isActive(editor) changes in the client before the IME receives onStartInput.
        // Observe that actual Android callback, without waiting for native readiness.
        val bindingCounter = org.fcitx.fcitx5.android.input.FcitxInputMethodService::class.java
            .getDeclaredField("inputSessionGeneration").apply { isAccessible = true }
        fun androidBinding(editor: EditText? = null): AndroidBinding? {
            var binding: AndroidBinding? = null
            instrumentation.runOnMainSync {
                fun find(view: View) {
                    if (view is InputView) observedServices += view.service
                    if (binding == null && view.isShown && view is InputView) {
                        val service = view.service
                        val info = service.currentInputEditorInfo
                        if (service.isInputViewShown && service.editorSession.capture()?.isCurrent() == true &&
                            info != null && (editor == null ||
                                (info.packageName == context.packageName && info.fieldId == editor.id && info.inputType == editor.inputType))) {
                            binding = AndroidBinding(service, bindingCounter.getInt(service))
                        }
                    }
                    if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))
                }
                WindowInspector.getGlobalWindowViews().forEach(::find)
            }
            return binding
        }
        try {
            shell("input keyevent KEYCODE_WAKEUP")
            shell("settings put system screen_off_timeout 1800000")
            shell("settings put secure show_ime_with_hard_keyboard 1")
            macroFile?.let { file ->
                file.parentFile!!.mkdirs()
                file.writeText("""
                    {
                      "rime": {
                        "default": [[
                          {"type":"MacroKey","label":"n","weight":0.5,"tap":{"macro":[{"type":"tap","keys":[{"fcitx":"N"}]}]}},
                          {"type":"MacroKey","label":"i","weight":0.5,"tap":{"macro":[{"type":"tap","keys":[{"fcitx":"I"}]}]}}
                        ]]
                      }
                    }
                """.trimIndent())
            }
            instrumentation.runOnMainSync {
                prefs.candidates.mode.setValue(FloatingCandidatesMode.Disabled)
                prefs.keyboard.textKeyboardLayoutProfile.setValue(if (macroLetters) macroProfile else "default")
                if (pickers) prefs.internal.lastSymbolLayout.setValue(PickerWindow.Key.Symbol.name)
            }
            shell("ime enable $component"); shell("ime set $component")
            val beforeShowBinding = if (immediate) androidBinding() else null
            activity = instrumentation.startActivitySync(Intent(context, RimeImportActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as RimeImportActivity
            val editor = activity.findViewById<EditText>(R.id.direct_rime_test_editor)
            instrumentation.runOnMainSync {
                editor.requestFocus()
                (context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
            // Use the public window inspector to find the actual custom TextView.
            // AutoScaleTextView draws its own text instead of updating TextView.mText,
            // so AccessibilityNodeInfo.text is empty for these existing keyboard cells.
            fun key(text: String, root: View? = null): Rect? {
                var result: Rect? = null
                instrumentation.runOnMainSync {
                    fun find(view: android.view.View): Rect? {
                        if (!view.isShown) return null
                        if (compact && view is androidx.recyclerview.widget.RecyclerView) {
                            val adapter = view.adapter as?
                                org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateViewAdapter
                            val index = adapter?.candidates?.indexOfFirst { it.text == text } ?: -1
                            if (index >= 0) {
                                val item = view.findViewHolderForAdapterPosition(index)?.itemView
                                val rect = Rect()
                                if (item != null && item.getGlobalVisibleRect(rect) && !rect.isEmpty) return rect
                            }
                        }
                        if (view is KeyView && text == "icon:${view.themedIconSlot}") {
                            val origin = IntArray(2)
                            view.getLocationOnScreen(origin)
                            return Rect(origin[0], origin[1], origin[0] + view.width, origin[1] + view.height)
                        }
                        if (view is org.fcitx.fcitx5.android.input.AutoScaleTextView) {
                            val label = view.text.toString().trim()
                            if (label.equals(text, ignoreCase = true) || (text == "你" && label.startsWith(text))) {
                                val rect = Rect()
                                if (view.getGlobalVisibleRect(rect) && !rect.isEmpty) {
                                    val origin = IntArray(2)
                                    view.getLocationOnScreen(origin)
                                    return Rect(origin[0], origin[1], origin[0] + view.width, origin[1] + view.height)
                                }
                            }
                        }
                        if (view is android.view.ViewGroup) for (i in 0 until view.childCount)
                            find(view.getChildAt(i))?.let { return it }
                        return null
                    }
                    result = if (root != null) find(root) else
                        android.view.inspector.WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull { find(it) }
                }
                return result
            }
            fun horizontalCandidates(): org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateViewAdapter? {
                var result: org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateViewAdapter? = null
                instrumentation.runOnMainSync {
                    fun find(view: View) {
                        if (result != null || !view.isShown) return
                        if (view is androidx.recyclerview.widget.RecyclerView) {
                            result = view.adapter as?
                                org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateViewAdapter
                        }
                        if (result == null && view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))
                    }
                    WindowInspector.getGlobalWindowViews().forEach(::find)
                }
                return result
            }
            val touchTrace = org.json.JSONArray()
            fun tapFirstStable(labels: List<String>, pressMs: Long = 50, root: View? = null): String {
                // Target validity is orthogonal to native readiness: the IME window can
                // still be animating after Android binding. Never inject at a moving key position.
                var selected: String? = null
                var bounds: Rect? = null
                var stable = 0
                await("Original keyboard did not settle key " + labels.joinToString(" or ")) {
                    // A missing label during layout does not prove its alias is present.
                    val next = labels.firstNotNullOfOrNull { label -> key(label, root)?.let { label to it } }
                    stable = if (next != null && next.first == selected && next.second == bounds) stable + 1 else 0
                    selected = next?.first
                    bounds = next?.second
                    stable >= 5
                }
                val text = requireNotNull(selected)
                val target = bounds!!
                val trace = if (immediate) org.json.JSONObject().apply {
                    put("key", text); put("bounds", target.toShortString())
                    put("at_uptime_ms", SystemClock.uptimeMillis())
                }.also(touchTrace::put) else null
                val down = SystemClock.uptimeMillis()
                fun inject(action: Int) {
                    val eventTime = SystemClock.uptimeMillis()
                    trace?.put(if (action == MotionEvent.ACTION_DOWN) "down_ms" else "up_ms", eventTime)
                    trace?.put(if (action == MotionEvent.ACTION_DOWN) "generation_at_down" else "generation_at_up",
                        FcitxDaemon.currentInputSession)
                    val event = MotionEvent.obtain(down, eventTime, action,
                        target.exactCenterX(), target.exactCenterY(), 0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try { assertTrue("Touch injection failed for '$text' at $target",
                        // Waiting for DOWN to finish on TCG can turn a requested 20 ms
                        // tap into a >300 ms hold. Queue DOWN promptly; synchronize UP
                        // to flush both events before reading native/editor state.
                        instrumentation.uiAutomation.injectInputEvent(event, action == MotionEvent.ACTION_UP)) }
                    finally { event.recycle() }
                    trace?.put(if (action == MotionEvent.ACTION_DOWN) "down_return_ms" else "up_return_ms", SystemClock.uptimeMillis())
                }
                inject(MotionEvent.ACTION_DOWN)
                SystemClock.sleep(pressMs)
                inject(MotionEvent.ACTION_UP)
                instrumentation.waitForIdleSync()
                return text
            }
            fun tap(text: String, pressMs: Long = 50) { tapFirstStable(listOf(text), pressMs) }
            fun expectPreedit(expected: String) {
                try { await("Touch keys did not produce '$expected'") {
                    connection.runImmediately { inputPanelCached.preedit.toString() } == expected
                } } catch (e: AssertionError) {
                    shell("screencap -p /data/local/tmp/direct-frontend-failure.png")
                    throw AssertionError("${e.message}; actual='${connection.runImmediately { inputPanelCached.preedit }}'; " +
                        "ime=${connection.runImmediately { inputMethodEntryCached }}", e)
                }
            }
            await("Keyboard must be visible before mode switching") { key("n") != null }
            await("Keyboard test must bind its actual editor") { androidBinding(editor) != null }
            val inputViewAtShow = requireNotNull(androidBinding(editor)?.service?.inputView)
            val windowsAtShow = InputView::class.java.getDeclaredField("windowManager").apply { isAccessible = true }
                .get(inputViewAtShow) as InputWindowManager
            instrumentation.runOnMainSync {
                val keyboardWindow = windowsAtShow.getEssentialWindow(KeyboardWindow)
                val keyboards = KeyboardWindow::class.java.getDeclaredField("keyboards").apply { isAccessible = true }
                    .get(keyboardWindow) as Map<*, *>
                // Optional upstream layout presets are disabled in this product. Verify the
                // actual built-in views, including the numeric one before its first use.
                for (name in listOf(TextKeyboard.Name, NumberKeyboard.Name)) {
                    val keyboard = keyboards[name] as? ViewGroup
                    assertTrue("$name must already have its key views when the IME appears", keyboard != null && keyboard.childCount > 0)
                }
            }
            if (hostContextProbe) {
                val service = requireNotNull(androidBinding(editor)).service
                instrumentation.runOnMainSync { service.hostContextCollectionForTesting = true }
                try {
                    val collectorField = service.javaClass.getDeclaredField("hostContextCollector").apply { isAccessible = true }
                    fun contextSnapshot(): HostContextSnapshot? {
                        var result: HostContextSnapshot? = null
                        instrumentation.runOnMainSync {
                            val collector = collectorField.get(service)
                            result = collector.javaClass.getDeclaredField("snapshot").apply { isAccessible = true }
                                .get(collector) as HostContextSnapshot?
                        }
                        return result
                    }
                    connection.runOnReady {
                        reset()
                        selectTestSchema("direct_smoke")
                        setRimeOption("ascii_mode", false)
                        setRimeOption("private_mode", false)
                    }
                    await("Native Rime privacy permission must allow an ordinary session") {
                        connection.runImmediately {
                            hostContextPermission.allowed &&
                                hostContextPermission.inputSession == inputSession
                        }
                    }
                    connection.runOnReady { setRimeOption("private_mode", true) }
                    await("Rime private_mode must revoke host context permission") {
                        connection.runImmediately { !hostContextPermission.allowed }
                    }
                    connection.runOnReady { setRimeOption("private_mode", false) }
                    await("Leaving Rime private_mode must restore permission for a new composition") {
                        connection.runImmediately { hostContextPermission.allowed }
                    }
                    instrumentation.runOnMainSync {
                        editor.setText("测试前文")
                        editor.setSelection(editor.length())
                    }
                    await("The real editor cursor must reach the context suffix") {
                        var ready = false
                        instrumentation.runOnMainSync { ready = service.currentInputSelection.start == 4 &&
                            service.currentInputSelection.end == 4 }
                        ready
                    }
                    tap("n"); expectPreedit("n")
                    await("The first touch must capture the real editor's Han suffix") {
                        contextSnapshot()?.text == "测试前文"
                    }
                    val first = requireNotNull(contextSnapshot())
                    tap("i"); expectPreedit("ni")
                    assertEquals("Further touches must retain the initial snapshot", first, contextSnapshot())
                    await("The candidate must be visible") { key("你") != null }
                    tap("你")
                    await("The touch candidate must commit into the same editor") {
                        var actual = ""
                        instrumentation.runOnMainSync { actual = editor.text.toString() }
                        actual == "测试前文你"
                    }
                    assertEquals("你", withTimeout(10_000) { commits.receive() })
                    await("Commit must clear the transient host context") { contextSnapshot() == null }
                    tap("n"); expectPreedit("n")
                    await("The next composition must read the updated editor") {
                        contextSnapshot()?.text == "测试前文你"
                    }
                    connection.runOnReady { reset() }
                    await("Cancel must clear the transient host context") { contextSnapshot() == null }
                    return
                } finally {
                    instrumentation.runOnMainSync { service.hostContextCollectionForTesting = false }
                }
            }
            if (compact) {
                val cases = listOf(
                    "lince_14" to listOf("BN", "UI", "GH", "AS", "OP"),
                    "lince_9" to listOf("MNO", "GHI", "GHI", "ABC", "MNO"),
                    "double_pinyin_14" to listOf("BN", "UI", "GH", "JK"),
                    "double_pinyin_flypy_14" to listOf("BN", "UI", "GH", "CV"),
                )
                for ((schema, labels) in cases) {
                    connection.runOnReady {
                        reset()
                        selectTestSchema(schema)
                        setRimeOption("ascii_mode", false)
                        setRimeOption("prediction", false)
                    }
                    labels.forEach { tap(it) }
                    try {
                        await("$schema must show 你好 using the full dictionary") {
                            horizontalCandidates()?.candidates?.any { it.text == "你好" } == true
                        }
                    } catch (failure: AssertionError) {
                        shell("screencap -p /data/local/tmp/lince-compact-failure.png")
                        throw AssertionError("${failure.message}; preedit=${connection.runImmediately { inputPanelCached.preedit }}; " +
                            "ime=${connection.runImmediately { inputMethodEntryCached }}; " +
                            "candidates=${horizontalCandidates()?.candidates?.toList()}", failure)
                    }
                    if (schema.startsWith("double_pinyin")) {
                        val horizontal = requireNotNull(horizontalCandidates()).candidates
                        val expanded = connection.runOnReady { getCandidates(0, 10) }
                        assertTrue(horizontal.all { it.displayComment.isEmpty() })
                        assertTrue(expanded.isNotEmpty() && expanded.all { it.displayComment.isEmpty() })
                    }
                    shell("screencap -p /data/local/tmp/lince-compact-$schema.png")
                    var before = ""
                    instrumentation.runOnMainSync { before = editor.text.toString() }
                    assertEquals("$schema must compose without committing", "", before)
                    connection.runOnReady { reset() }
                    connection.runOnReady { toggleIme() }
                    await("$schema English mode must return to QWERTY") { key("n") != null && key("BN") == null }
                    connection.runOnReady { toggleIme() }
                    await("$schema Chinese mode must restore compact keys") { key(labels.first()) != null }
                }
                connection.runOnReady { reset(); selectTestSchema("lince") }
                await("The original full-pinyin scheme must restore QWERTY") { key("n") != null && key("BN") == null }
                connection.runOnReady {
                    setRimeOption("prediction", false)
                    "hao".forEach { sendKey(it, KeyState.Virtual.state) }
                    val index = getCandidates(0, 10).indexOfFirst { it.text == "好" }
                    assertTrue(index >= 0 && selectGlobal(index))
                }
                assertTrue("The disabled association switch must suppress follow-up candidates",
                    connection.runOnReady { getCandidates(0, 10).isEmpty() })
                connection.runOnReady {
                    setRimeOption("prediction", true)
                    assertTrue(statusArea().none { it.name == "prediction_direct_backspace" })
                    "hao".forEach { sendKey(it, KeyState.Virtual.state) }
                    val index = getCandidates(0, 10).indexOfFirst { it.text == "好" }
                    assertTrue(index >= 0 && selectGlobal(index))
                }
                await("Chat prediction after 好") {
                    horizontalCandidates()?.candidates?.firstOrNull()?.text == "的"
                }
                connection.runOnReady {
                    val expected = candidateActionContext
                    assertTrue(dismissSuggestions(expected))
                    sendKey('n', KeyState.Virtual.state)
                    assertFalse(dismissSuggestions(expected))
                    assertFalse(isEmpty())
                    reset()
                }
                return
            }
            if (pickers) {
                await("Picker test must bind its actual editor") { androidBinding(editor) != null }
                val inputView = requireNotNull(androidBinding(editor)?.service?.inputView)
                val windows = InputView::class.java.getDeclaredField("windowManager").apply { isAccessible = true }
                    .get(inputView) as InputWindowManager
                val preloader = InputView::class.java.getDeclaredField("panelPreloader").apply { isAccessible = true }
                    .get(inputView)
                val progress = preloader.javaClass.getDeclaredField("nextTask").apply { isAccessible = true }
                val tasks = preloader.javaClass.getDeclaredField("tasks").apply { isAccessible = true }
                val started = SystemClock.uptimeMillis()
                // Observe normal idle scheduling: never call a preload method from this test.
                await("All detached picker/page steps must finish automatically while idle") {
                    var done = false
                    instrumentation.runOnMainSync {
                        done = progress.getInt(preloader) == (tasks.get(preloader) as List<*>).size
                    }
                    done
                }
                val cachedRoots = mutableMapOf<PickerWindow.Key, PickerLayout>()
                val evidence = org.json.JSONObject().put("idle_completion_observed_ms", SystemClock.uptimeMillis() - started)
                instrumentation.runOnMainSync {
                    assertTrue(windows.currentWindowOrNull() is KeyboardWindow)
                    val cache = InputWindowManager::class.java.getDeclaredField("essentialWindows")
                        .apply { isAccessible = true }.get(windows) as Map<*, *>
                    PickerWindow.Key.entries.forEach { picker ->
                        val root = (cache[picker] as Pair<*, *>).second as PickerLayout
                        assertNull("Preloading $picker must leave it detached", root.parent)
                        val recycler = root.pager.getChildAt(0) as androidx.recyclerview.widget.RecyclerView
                        val count = recycler.recycledViewPool.getRecycledViewCount(0)
                        assertEquals("$picker must prepare its three page holders", minOf(3, recycler.adapter!!.itemCount), count)
                        cachedRoots[picker] = root
                        evidence.put(picker.name, org.json.JSONObject().put("pooled_pages_before_attach", count))
                    }
                }
                fun assertPicker(picker: PickerWindow.Key) {
                    await("$picker must attach the preloaded root") {
                        var attached = false
                        instrumentation.runOnMainSync {
                            val root = cachedRoots.getValue(picker)
                            attached = (windows.currentWindowOrNull() as? PickerWindow)?.key == picker && root.isShown && root.parent != null
                        }
                        attached
                    }
                }
                fun swipePage(picker: PickerWindow.Key) {
                    val pager = cachedRoots.getValue(picker).pager
                    var before = 0
                    val bounds = Rect()
                    instrumentation.runOnMainSync {
                        before = pager.currentItem
                        assertTrue("Fixture needs a next page", before + 1 < pager.adapter!!.itemCount)
                        assertTrue(pager.getGlobalVisibleRect(bounds))
                    }
                    assertTrue("$picker pager must have laid out before the touch swipe", bounds.width() > 0 && bounds.height() > 0)
                    instrumentation.waitForIdleSync()
                    SystemClock.sleep(180)
                    val down = SystemClock.uptimeMillis()
                    fun inject(action: Int, x: Float) {
                        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, bounds.exactCenterY(), 0)
                        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) }
                        finally { event.recycle() }
                    }
                    inject(MotionEvent.ACTION_DOWN, bounds.left + bounds.width() * 0.8f)
                    for (step in 1..12) {
                        val x = bounds.left + bounds.width() * (0.8f - 0.6f * step / 12)
                        // Deliver each move synchronously so a slow software renderer cannot
                        // reorder the gesture around the ViewPager2 touch slop threshold.
                        inject(MotionEvent.ACTION_MOVE, x)
                        SystemClock.sleep(24)
                    }
                    inject(MotionEvent.ACTION_MOVE, bounds.left + bounds.width() * 0.2f)
                    SystemClock.sleep(80)
                    inject(MotionEvent.ACTION_UP, bounds.left + bounds.width() * 0.2f)
                    await("A touch swipe must advance $picker") {
                        var advanced = false
                        instrumentation.runOnMainSync { advanced = pager.currentItem == before + 1 && pager.scrollState == 0 }
                        advanced
                    }
                }
                fun commitPickerCell(picker: PickerWindow.Key) {
                    val root = cachedRoots.getValue(picker)
                    var page: View? = null
                    var label: String? = null
                    var before = ""
                    instrumentation.runOnMainSync {
                        val recycler = root.pager.getChildAt(0) as androidx.recyclerview.widget.RecyclerView
                        page = recycler.findViewHolderForAdapterPosition(root.pager.currentItem)?.itemView
                        fun find(view: View): String? {
                            if (!view.isShown) return null
                            if (view is org.fcitx.fcitx5.android.input.AutoScaleTextView && view.text.isNotBlank() &&
                                view.getGlobalVisibleRect(Rect())) return view.text.toString()
                            if (view is ViewGroup) for (index in 0 until view.childCount) find(view.getChildAt(index))?.let { return it }
                            return null
                        }
                        label = page?.let(::find)
                        before = editor.text.toString()
                    }
                    val text = requireNotNull(label) { "$picker needs a visible cell" }
                    tapFirstStable(listOf(text), 20, requireNotNull(page))
                    await("A touch on $picker must commit '$text' exactly once") {
                        var actual = ""
                        instrumentation.runOnMainSync { actual = editor.text.toString() }
                        actual == before + text
                    }
                    evidence.getJSONObject(picker.name).put("committed_cell", text)
                    shell("screencap -p /data/local/tmp/direct-frontend-preloaded-${picker.name}.png")
                }
                tap("?123")
                assertPicker(PickerWindow.Key.Symbol)
                tapFirstStable(listOf("icon:keys.numpad"), 20, cachedRoots.getValue(PickerWindow.Key.Symbol).embeddedKeyboard)
                tap("1")
                await("Number-key touch must commit into the Android editor") {
                    var actual = ""
                    instrumentation.runOnMainSync { actual = editor.text.toString() }
                    actual == "1"
                }
                tap("!?#")
                assertPicker(PickerWindow.Key.Symbol)
                swipePage(PickerWindow.Key.Symbol)
                commitPickerCell(PickerWindow.Key.Symbol)
                tap("ABC")
                await("ABC must return to the text keyboard") { key("n") != null }
                // Use the production routing API for emoji entry, then real touches for its cells and kaomoji switch.
                instrumentation.runOnMainSync {
                    (windows.getEssentialWindow(KeyboardWindow) as KeyboardWindow)
                        .switchLayout(PickerWindow.Key.Emoji.name, remember = false, fromUserKey = true)
                }
                assertPicker(PickerWindow.Key.Emoji)
                swipePage(PickerWindow.Key.Emoji)
                commitPickerCell(PickerWindow.Key.Emoji)
                tap(":-)")
                assertPicker(PickerWindow.Key.Kaomoji)
                swipePage(PickerWindow.Key.Kaomoji)
                commitPickerCell(PickerWindow.Key.Kaomoji)
                tap("ABC")
                repeat(3) {
                    tap("?123"); assertPicker(PickerWindow.Key.Symbol)
                    tapFirstStable(listOf("icon:keys.numpad"), 20, cachedRoots.getValue(PickerWindow.Key.Symbol).embeddedKeyboard)
                    tap("!?#"); assertPicker(PickerWindow.Key.Symbol); tap("ABC")
                    await("Repeated picker switches must return to text") { key("n") != null }
                }
                File(context.filesDir, "direct-rime-picker-preload.json").writeText(evidence.toString(2))
                return
            }
            if (macroLetters) {
                await("The letter macro keyboard must bind its actual editor") { androidBinding(editor) != null }
                val binding = requireNotNull(androidBinding(editor))
                instrumentation.runOnMainSync {
                    assertTrue(binding.service.useVirtualLetterForMacroTap())
                    val letters = TextKeyboard.getLayout(TextKeyboardLayoutState(TextKeyboard.ime)).flatten()
                        .filterIsInstance<MacroKey>()
                        .mapNotNull { it.textLetterTap }
                    assertTrue("The N and I fixture keys must be eligible letter macros", 'n' in letters && 'i' in letters)
                }
                tap("n")
                expectPreedit("n")
                tap("i")
                tap("你")
                await("Selecting a candidate from letter macros must commit into the Android editor") {
                    var text = ""
                    instrumentation.runOnMainSync { text = editor.text.toString() }
                    text == "你"
                }
                assertEquals("你", withTimeout(10_000) { commits.receive() })
                assertNull("A candidate from letter macros must commit exactly once", withTimeoutOrNull(250) { commits.receive() })
                return
            }
            if (punctuation) {
                await("Punctuation test must bind its actual editor") { androidBinding(editor) != null }
                val symbolLabel = tapFirstStable(listOf(".", "。"))
                await("The SymbolKey must let Rime convert period to Chinese punctuation") {
                    var text = ""
                    instrumentation.runOnMainSync { text = editor.text.toString() }
                    text == "。"
                }
                assertEquals("。", withTimeout(10_000) { commits.receive() })
                val inputView = requireNotNull(androidBinding(editor)?.service?.inputView)
                val popup = InputView::class.java.getDeclaredField("popup").apply { isAccessible = true }
                    .get(inputView) as org.fcitx.fcitx5.android.input.popup.PopupComponent
                val bounds = requireNotNull(key(symbolLabel))
                val downTime = SystemClock.uptimeMillis()
                fun inject(action: Int, x: Float, y: Float) {
                    val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
                    event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                    try {
                        val accepted = instrumentation.uiAutomation.injectInputEvent(event, true)
                        // Cancellation only releases an unfinished gesture during failure cleanup.
                        if (action != MotionEvent.ACTION_CANCEL) assertTrue("Touch action $action must be accepted", accepted)
                    }
                    finally { event.recycle() }
                }
                inject(MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY())
                var released = false
                try {
                    await("Long-press must show the literal comma popup candidate") {
                        key(",", popup.root) != null
                    }
                    shell("screencap -p /data/local/tmp/direct-frontend-punctuation-popup.png")
                    val comma = requireNotNull(key(",", popup.root))
                    // Popup rows switch focus above the lower 30% of a cell.
                    val commaY = comma.bottom - 1f
                    inject(MotionEvent.ACTION_MOVE, comma.exactCenterX(), commaY)
                    inject(MotionEvent.ACTION_UP, comma.exactCenterX(), commaY)
                    released = true
                } finally {
                    if (!released) inject(MotionEvent.ACTION_CANCEL, bounds.exactCenterX(), bounds.exactCenterY())
                }
                try {
                    await("Selecting the popup comma must pass through Rime instead of directly committing ASCII") {
                        var text = ""
                        instrumentation.runOnMainSync { text = editor.text.toString() }
                        text == "。，"
                    }
                } catch (error: AssertionError) {
                    var text = ""
                    instrumentation.runOnMainSync { text = editor.text.toString() }
                    shell("screencap -p /data/local/tmp/direct-frontend-punctuation-failure.png")
                    throw AssertionError("${error.message}; editor='$text'", error)
                }
                assertEquals("，", withTimeout(10_000) { commits.receive() })
                assertNull("Popup punctuation must commit exactly once", withTimeoutOrNull(250) { commits.receive() })
                shell("screencap -p /data/local/tmp/direct-frontend-punctuation.png")
                return
            }
            if (immediate) {
                val imm = context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager
                await("The IME must receive the target editor's Android binding callback") {
                    val binding = androidBinding(editor)
                    imm.isActive(editor) && binding != null &&
                        (beforeShowBinding == null || binding.service !== beforeShowBinding.service ||
                            binding.generation > beforeShowBinding.generation)
                }
                val rounds = org.json.JSONArray()
                repeat(6) { round ->
                    // Wait only for Android's new binding callback, never for native
                    // readiness or a warm-up word. The first round uses the first show.
                    if (round > 0) {
                        val previousGeneration = connection.runImmediately { inputSession }
                        val previousBinding = requireNotNull(androidBinding(editor))
                        instrumentation.runOnMainSync { imm.restartInput(editor) }
                        await("restartInput must deliver a new Android binding for this editor") {
                            val next = androidBinding(editor)
                            next != null && (next.service !== previousBinding.service || next.generation > previousBinding.generation) &&
                                connection.runImmediately { inputSession } > previousGeneration
                        }
                    }
                    val bindingAtTouch = requireNotNull(androidBinding(editor))
                    val generation = connection.runImmediately { inputSession }
                    val firstTouch = SystemClock.elapsedRealtimeNanos()
                    var stage = "first key"
                    try {
                        tap("n", 20L)
                        await("The first key after binding must be retained") {
                            connection.runImmediately { inputPanelCached.preedit.toString() } == "n"
                        }
                        val firstPreedit = SystemClock.elapsedRealtimeNanos()
                        stage = "second key and candidates"
                        tap("i", 20L)
                        await("The candidate view must bind immediately after typing") { key("你") != null }
                        val candidateBound = SystemClock.elapsedRealtimeNanos()
                        val selectTouch = SystemClock.elapsedRealtimeNanos()
                        stage = "candidate commit"
                        tap("你", 20L)
                        await("The first candidate tap after binding must reach the editor exactly once") {
                            var text = ""
                            instrumentation.runOnMainSync { text = editor.text.toString() }
                            text == "你".repeat(round + 1)
                        }
                        assertEquals("你", withTimeout(10_000) { commits.receive() })
                        rounds.put(org.json.JSONObject().apply {
                            put("round", round + 1); put("generation", generation)
                            put("android_binding_generation", bindingAtTouch.generation)
                            put("first_touch_to_preedit_observed_ms", (firstPreedit - firstTouch) / 1_000_000.0)
                            put("first_touch_to_candidate_view_bound_ms", (candidateBound - firstTouch) / 1_000_000.0)
                            put("candidate_touch_to_editor_observed_ms", (SystemClock.elapsedRealtimeNanos() - selectTouch) / 1_000_000.0)
                        })
                    } catch (error: Throwable) {
                        // Preserve the original assertion and criterion; collect state before
                        // finally closes the editor, so a missed touch can be distinguished
                        // from a key/session/commit defect on a slow emulator.
                        runCatching {
                            val diagnostic = connection.runImmediately { org.json.JSONObject().apply {
                                put("harness_compile_sha", BuildConfig.BUILD_GIT_HASH)
                                put("round", round + 1); put("stage", stage)
                                put("generation_before_touch_lookup", generation); put("generation_at_failure", inputSession)
                                put("android_binding_at_touch", bindingAtTouch.generation)
                                put("accepts_input", acceptsInput); put("ready", isReady)
                                put("preedit", inputPanelCached.preedit.toString())
                                put("client_preedit", clientPreeditCached.toString())
                                put("ime", inputMethodEntryCached.toString())
                                put("status", statusAreaActionsCached.joinToString())
                                put("touches", touchTrace)
                            } }
                            diagnostic.put("android_binding_at_failure", androidBinding(editor)?.generation)
                            diagnostic.put("target_package_version",
                                context.packageManager.getPackageInfo(context.packageName, 0).versionName)
                            instrumentation.runOnMainSync {
                                diagnostic.put("editor_text", editor.text.toString())
                                diagnostic.put("editor_id", editor.id)
                                diagnostic.put("editor_input_type", editor.inputType)
                                diagnostic.put("editor_focused", editor.hasFocus())
                                diagnostic.put("editor_window_focused", editor.hasWindowFocus())
                                diagnostic.put("android_active", imm.isActive(editor))
                            }
                            diagnostic.put("n_bounds_at_failure", key("n")?.toShortString())
                            diagnostic.put("candidate_bounds_at_failure", key("你")?.toShortString())
                            diagnostic.put("observed_commit", commits.tryReceive().getOrNull())
                            File(context.filesDir, "direct-rime-touch-failure.json").writeText(diagnostic.toString(2))
                            shell("screencap -p /data/local/tmp/direct-rime-touch-failure.png")
                        }
                        throw error
                    }

                }
                assertNull("Rebinding and candidate refresh must not duplicate commits", withTimeoutOrNull(250) { commits.receive() })
                val modelMapped = File("/proc/self/maps").readText().contains("wanxiang-lts-zh-hans.gram")
                if (fixtureArchive != null) assertTrue("The Wanxiang LTS model must actually be mapped", modelMapped)
                File(context.filesDir, "direct-rime-rebind.json").writeText(org.json.JSONObject().apply {
                    put("harness_commit", InstrumentationRegistry.getArguments().getString("harnessCommit") ?: BuildConfig.BUILD_GIT_HASH)
                    put("target_package_version", context.packageManager.getPackageInfo(context.packageName, 0).versionName)
                    put("fixture", fixtureArchive ?: "bundled-smoke")
                    put("model_mapped", modelMapped)
                    put("metric", "UI-injected touch through observed backend/view/editor state; includes injection and polling; not frame presentation latency")
                    put("rounds", rounds)
                    put("touches", touchTrace)
                }.toString(2))
                return
            }
            // A previous test can leave its keyboard window visible while Android is
            // still binding this editor. A new input session correctly clears hints.
            var settledSession = Long.MIN_VALUE
            var settledSince = SystemClock.uptimeMillis()
            await("The editor's input session must settle before checking a transient hint") {
                val session = connection.runImmediately { inputSession }
                if (session != settledSession) {
                    settledSession = session
                    settledSince = SystemClock.uptimeMillis()
                }
                (context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .isActive(editor) && SystemClock.uptimeMillis() - settledSince >= 750
            }
            val hintService = androidBinding(editor)?.service
            instrumentation.runOnMainSync {
                hintView = hintService?.inputView
                val view = requireNotNull(hintView)
                val component = InputView::class.java.getDeclaredField("preedit").apply { isAccessible = true }
                    .get(view) as org.fcitx.fcitx5.android.input.preedit.PreeditComponent
                hintRoot = component.ui.root
                val previousPresentation = component.onStatusHintPresented
                component.onStatusHintPresented = { id, frameTime ->
                    hintPresentations.put(org.json.JSONObject().put("id", id).put("frame_uptime_ms", frameTime))
                    previousPresentation(id, frameTime)
                }
                restoreHintPresentationCallback = { component.onStatusHintPresented = previousPresentation }
                var lastFrame = ""
                hintListener = ViewTreeObserver.OnPreDrawListener {
                    val root = component.ui.root
                    fun texts(node: View): List<String> = when (node) {
                        is android.widget.TextView -> listOf("${node.text}|shown=${node.isShown}|size=${node.width}x${node.height}")
                        is ViewGroup -> (0 until node.childCount).flatMap { texts(node.getChildAt(it)) }
                        else -> emptyList()
                    }
                    val state = "handle=${view.handleEvents},shown=${view.isShown},display=${component.shouldDisplay}," +
                        "rootShown=${root.isShown},visibility=${root.visibility},size=${root.width}x${root.height},texts=${texts(root)}"
                    if (state != lastFrame && hintFrames.length() < 64) {
                        lastFrame = state
                        hintFrames.put(org.json.JSONObject().put("uptime_ms", SystemClock.uptimeMillis()).put("state", state))
                    }
                    true
                }.also { view.viewTreeObserver.addOnPreDrawListener(it) }
            }
            hintEvents = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                connection.runImmediately { eventFlow }.collect { event ->
                    if (event is FcitxEvent.InputPanelEvent && hintPanels.size < 64) {
                        hintPanels.add(org.json.JSONObject().put("uptime_ms", SystemClock.uptimeMillis())
                            .put("session", event.inputSession).put("aux_up", event.data.auxUp.toString())
                            .put("preedit", event.data.preedit.toString()))
                    }
                }
            }
            fun hintIsVisible(text: String): Boolean {
                var visible = false
                instrumentation.runOnMainSync {
                    fun contains(view: android.view.View): Boolean {
                        if (!view.isShown) return false
                        if (view is android.widget.TextView && view.text.toString() == text) return true
                        return view is android.view.ViewGroup && (0 until view.childCount).any { contains(view.getChildAt(it)) }
                    }
                    visible = hintRoot?.let(::contains) == true
                }
                return visible
            }
            var expectedModeHintId = 0L
            connection.runOnReady {
                toggleIme()
                assertEquals("Mode hint must belong to the settled editor session",
                    context.getString(R.string.direct_rime_ascii_mode), inputPanelCached.auxUp.toString())
                expectedModeHintId = inputPanelCached.statusHintId
            }
            await("English-mode hint was not displayed in the preedit area") {
                hintIsVisible(context.getString(R.string.direct_rime_ascii_mode))
            }
            await("The visible English hint must acknowledge its own first frame") {
                var acknowledged = false
                instrumentation.runOnMainSync {
                    acknowledged = (0 until hintPresentations.length()).any {
                        hintPresentations.getJSONObject(it).getLong("id") == expectedModeHintId
                    }
                }
                acknowledged
            }
            shell("screencap -p /data/local/tmp/direct-rime-english-hint.png")
            delay(1800)
            connection.runOnReady {
                assertTrue("The first visible frame must arm normal hint expiry", inputPanelCached.auxUp.isEmpty())
            }
            await("The English hint must disappear from the actual preedit view") {
                !hintIsVisible(context.getString(R.string.direct_rime_ascii_mode))
            }
            connection.runOnReady {
                toggleIme()
                activateAction(statusArea().first { it.name == "rime" }.menu!!.first { it.name == "second" }.id)
            }
            await("Schema hint was not displayed in the preedit area") { hintIsVisible("第二方案") }
            connection.runOnReady {
                activateAction(statusArea().first { it.name == "rime" }.menu!!.first { it.name == "direct_smoke" }.id)
            }
            tap("n"); expectPreedit("n")
            tap("i"); expectPreedit("ni")
            shell("screencap -p /data/local/tmp/direct-frontend-keyboard.png")
            // Candidate taps exercise the original candidate adapter, not a hardware-space shortcut.
            await("Original candidate bar did not show Chinese") { key("你") != null }
            val initialHighlight = requireNotNull(horizontalCandidates()).activeIndex
            connection.runOnReady { sendKey("Down"); sendKey("Down", up = true) }
            var highlightedCandidate = ""
            await("Candidate navigation did not move the visible highlight") {
                horizontalCandidates()?.let { adapter ->
                    adapter.activeIndex.takeIf { it >= 0 && it != initialHighlight }
                        ?.let { adapter.candidates.getOrNull(it) }?.text?.takeIf { key(it) != null }
                        ?.also { highlightedCandidate = it } != null
                } == true
            }
            shell("screencap -p /data/local/tmp/direct-frontend-candidate-highlight.png")
            tap(highlightedCandidate)
            await("Candidate tap did not commit Chinese into Android editor") {
                var text = ""; instrumentation.runOnMainSync { text = editor.text.toString() }; text == highlightedCandidate
            }
            assertEquals(highlightedCandidate, withTimeout(10_000) { commits.receive() })
            assertNull("Navigated candidate tap must commit exactly once", withTimeoutOrNull(250) { commits.receive() })
            shell("screencap -p /data/local/tmp/direct-frontend-commit.png")
            val maps = File("/proc/self/maps").readText()
            assertFalse("Fcitx libraries must not be loaded in the direct APK", maps.contains("libFcitx5Core.so") ||
                maps.contains("libFcitx5Utils.so") || maps.contains("libFcitx5Config.so") ||
                maps.contains("libnative-lib.so") || maps.contains("librime.so"))
        } finally {
            androidBinding() // Include any still-attached service before finishing the editor.
            hintEvents?.cancelAndJoin()
            instrumentation.runOnMainSync {
                restoreHintPresentationCallback?.invoke()
                hintListener?.let { hintView?.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(it) }
            }
            if (hintListener != null) File(context.filesDir, "direct-rime-hint-ui.json").writeText(org.json.JSONObject()
                .put("runtime_version", context.packageManager.getPackageInfo(context.packageName, 0).versionName)
                .put("harness_commit", InstrumentationRegistry.getArguments().getString("harnessCommit") ?: BuildConfig.BUILD_GIT_HASH)
                .put("frames", hintFrames)
                .put("presentations", hintPresentations)
                .put("panels", org.json.JSONArray(hintPanels.toList())).toString(2))
            activity?.let { instrumentation.runOnMainSync { it.finish() } }
            instrumentation.runOnMainSync {
                prefs.candidates.mode.setValue(oldFloating)
                prefs.keyboard.textKeyboardLayoutProfile.setValue(oldLayout)
                prefs.internal.lastSymbolLayout.setValue(oldSymbolLayout)
            }
            macroFile?.delete()
            if (previous.isNotBlank() && previous != "null") shell("ime set $previous")
            if (!enabled) shell("ime disable $component")
            activity?.let { opened ->
                await("The keyboard test activity must reach onDestroy") {
                    var destroyed = false
                    instrumentation.runOnMainSync { destroyed = opened.isDestroyed }
                    destroyed
                }
                if (previous.isNotBlank() && previous != "null" && previous != component) {
                    assertTrue("The keyboard scenario must observe its IME service", observedServices.isNotEmpty())
                    // ime set returns before onFinishInput/onDestroy. Late callbacks would
                    // invalidate the next API-only test's binding during native maintenance.
                    await("The previous keyboard service must finish teardown before the next test") {
                        var destroyed = false
                        instrumentation.runOnMainSync {
                            destroyed = observedServices.all {
                                it.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.DESTROYED
                            }
                        }
                        destroyed
                    }
                }
            }
            instrumentation.waitForIdleSync()
        }
    }
    @Test fun profileImportSelectionAndMigration(): Unit = runBlocking {
        val folder = File(context.cacheDir, "rime-import").apply { mkdirs() }
        val archive = File(folder, "frontend-valid.zip")
        java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
            instrumentation.context.assets.list("smoke")!!.forEach { name ->
                zip.putNextEntry(java.util.zip.ZipEntry(name))
                instrumentation.context.assets.open("smoke/$name").use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        try {
            connection.runOnReady {
                val items = getAddonSubConfig("rime", "schema-selector")["Items"].value
                assertTrue(items.contains("direct_smoke") && items.contains("second"))
                setAddonSubConfig("rime", "schema-selector", RawConfig(arrayOf(
                    RawConfig("Items", "0\tdirect_smoke\t直连测试\n1\tsecond\t第二方案")
                )))
                assertEquals(listOf("第二方案"), SubModeManager.resolveSchemaMenuEntries(statusArea()).map { it.first })
                setAddonSubConfig("rime", "import-profile", RawConfig(arrayOf(RawConfig("Archive", archive.absolutePath))))
                val imported = getAddonSubConfig("rime", "profile-manager")["Current"].value
                createdImports += imported
                assertTrue(imported.startsWith("import-"))
                assertTrue(File(context.getExternalFilesDir(null), "data/$profile/direct_smoke.dict.yaml").exists())
                assertEquals(listOf("直连测试"), SubModeManager.resolveSchemaMenuEntries(statusArea()).map { it.first })
                java.util.zip.ZipOutputStream(archive.outputStream()).use { zip ->
                    zip.putNextEntry(java.util.zip.ZipEntry("../escape")); zip.write(byteArrayOf(1)); zip.closeEntry()
                }
                var rejected = false
                try { setAddonSubConfig("rime", "import-profile", RawConfig(arrayOf(RawConfig("Archive", archive.absolutePath)))) }
                catch (e: IllegalArgumentException) { rejected = true }
                catch (e: java.util.zip.ZipException) { rejected = true } // Android 14+ validates before our own path check.
                assertTrue("Unsafe archive must be rejected", rejected)
                assertEquals(imported, getAddonSubConfig("rime", "profile-manager")["Current"].value)
                sendKey('n', KeyState.Virtual.state); sendKey('i', KeyState.Virtual.state); select(0)
            }
            assertEquals("你", withTimeout(10_000) { commits.receive() })
        } finally { archive.delete() }
        val isolated = File(context.cacheDir, "migration-${System.nanoTime()}").apply { mkdirs() }
        try {
            val wrapped = object : android.content.ContextWrapper(context) {
                override fun getFilesDir() = File(isolated, "files").apply { mkdirs() }
                override fun getExternalFilesDir(type: String?) = File(isolated, "external").apply { mkdirs() }
            }
            val old = File(wrapped.filesDir, "rime/user").apply { mkdirs() }
            File(old, "default.yaml").writeText("schema_list: []\n")
            val migrated = DirectRimeConfig(wrapped).apply { load() }
            assertEquals("schema_list: []\n", File(migrated.user, "default.yaml").readText())
            File(migrated.user, "default.yaml").writeText("customized")
            DirectRimeConfig(wrapped).load()
            assertEquals("customized", File(migrated.user, "default.yaml").readText())
            assertTrue(File(old, "default.yaml").exists())
        } finally { isolated.deleteRecursively() }
    }
    @Test fun originalSettingsAndLayoutEditorOpen(): Unit = runBlocking {
        val component = "${context.packageName}/org.fcitx.fcitx5.android.input.FcitxInputMethodService"
        val previous = shell("settings get secure default_input_method")
        val enabled = component in shell("ime list -s")
        shell("ime enable $component"); shell("ime set $component")
        shell("pm grant ${context.packageName} android.permission.POST_NOTIFICATIONS")
        val main = instrumentation.startActivitySync(Intent(context, org.fcitx.fcitx5.android.ui.main.MainActivity::class.java)
            .setAction(Intent.ACTION_RUN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(org.fcitx.fcitx5.android.ui.main.MainActivity.EXTRA_SETTINGS_ROUTE,
                org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute.Index)) as org.fcitx.fcitx5.android.ui.main.MainActivity
        var editor: org.fcitx.fcitx5.android.ui.main.settings.behavior.TextKeyboardLayoutEditorActivity? = null
        try {
            val host = main.supportFragmentManager.fragments.filterIsInstance<androidx.navigation.fragment.NavHostFragment>().single()
            fun page(route: org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute, expected: String, screenshot: String) {
                instrumentation.runOnMainSync { host.navController.navigate(route) }
                await("Settings page did not open: $expected") {
                    var actual = ""
                    instrumentation.runOnMainSync { actual = host.childFragmentManager.primaryNavigationFragment?.javaClass?.simpleName.orEmpty() }
                    actual == expected
                }
                instrumentation.waitForIdleSync()
                shell("screencap -p /data/local/tmp/$screenshot.png")
            }
            shell("screencap -p /data/local/tmp/direct-frontend-settings.png")
            page(org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute.InputMethodConfig("Rime", "rime"), "InputMethodConfigFragment", "direct-frontend-rime-settings")
            page(org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute.GlobalConfig, "InputMethodConfigFragment", "direct-frontend-legacy-settings")
            val entries = org.fcitx.fcitx5.android.ui.main.settings.group.SettingsGroupSpecs.find("input")!!.entries(context)
            assertFalse(entries.any { it.title == R.string.global_options })
            page(org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute.About, "AboutFragment", "direct-frontend-about")
            instrumentation.runOnMainSync {
                val about = host.childFragmentManager.primaryNavigationFragment as androidx.preference.PreferenceFragmentCompat
                fun titles(group: androidx.preference.PreferenceGroup): List<String> = (0 until group.preferenceCount).flatMap {
                    val item = group.getPreference(it)
                    listOf(item.title.toString()) + if (item is androidx.preference.PreferenceGroup) titles(item) else emptyList()
                }
                val visible = titles(about.preferenceScreen)
                assertTrue(visible.contains(context.getString(R.string.direct_rime_app_name)))
                assertEquals("Build downloads follow the product update setting",
                    org.fcitx.fcitx5.android.utils.Const.appUpdatesEnabled,
                    visible.contains(context.getString(R.string.direct_rime_about_builds)))
                assertTrue(visible.contains(context.getString(R.string.direct_rime_about_package)))
            }
            page(org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute.Theme, "ThemeFragment", "direct-frontend-themes")
            page(org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute.VirtualKeyboard, "KeyboardSettingsFragment", "direct-frontend-keyboard-settings")
            editor = instrumentation.startActivitySync(Intent(context,
                org.fcitx.fcitx5.android.ui.main.settings.behavior.TextKeyboardLayoutEditorActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as org.fcitx.fcitx5.android.ui.main.settings.behavior.TextKeyboardLayoutEditorActivity
            fun rows(view: android.view.View): Boolean {
                if (view is androidx.recyclerview.widget.RecyclerView &&
                    view.adapter is org.fcitx.fcitx5.android.ui.main.settings.behavior.adapter.KeyboardLayoutAdapter &&
                    (view.adapter?.itemCount ?: 0) > 1) return true
                if (view is android.view.ViewGroup) for (i in 0 until view.childCount) if (rows(view.getChildAt(i))) return true
                return false
            }
            await("Layout editor did not load editable keyboard rows") {
                var loaded = false
                instrumentation.runOnMainSync { loaded = rows(editor!!.window.decorView) }
                loaded
            }
            shell("screencap -p /data/local/tmp/direct-frontend-layout-editor.png")
        } finally {
            instrumentation.runOnMainSync { editor?.finish(); main.finish() }
            if (previous.isNotBlank() && previous != "null") shell("ime set $previous")
            if (!enabled) shell("ime disable $component")
        }
    }
    /** Real IME view: mode changes are ordered data, and splitting belongs to the hold gesture. */
    @Test fun candidateDeliveryAndCharacterGestureKeepTheirDisplayedBinding(): Unit = runBlocking {
        val component = "${context.packageName}/org.fcitx.fcitx5.android.input.FcitxInputMethodService"
        val previous = shell("settings get secure default_input_method")
        val previousHardKeyboard = shell("settings get secure show_ime_with_hard_keyboard")
        val enabled = component in shell("ime list -s")
        val prefs = AppPrefs.getInstance()
        val oldFloating = prefs.candidates.mode.getValue()
        val oldLayout = prefs.keyboard.textKeyboardLayoutProfile.getValue()
        val oldHold = prefs.keyboard.longPressDelay.getValue()
        var activity: RimeImportActivity? = null
        var view: InputView? = null
        fun descendants(root: View): Sequence<View> = sequence {
            yield(root)
            if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(descendants(root.getChildAt(i)))
        }
        try {
            shell("settings put secure show_ime_with_hard_keyboard 1")
            instrumentation.runOnMainSync {
                prefs.candidates.mode.setValue(FloatingCandidatesMode.Disabled)
                prefs.keyboard.textKeyboardLayoutProfile.setValue("default")
                prefs.keyboard.longPressDelay.setValue(300)
            }
            shell("ime enable $component"); shell("ime set $component")
            activity = instrumentation.startActivitySync(Intent(context, RimeImportActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as RimeImportActivity
            val editor = activity!!.findViewById<EditText>(R.id.direct_rime_test_editor)
            instrumentation.runOnMainSync {
                editor.inputType = InputType.TYPE_CLASS_TEXT
                editor.requestFocus()
                (context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
            await("Visible input view") {
                instrumentation.runOnMainSync {
                    view = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::descendants)
                        .filterIsInstance<InputView>().firstOrNull { it.isShown && it.service.isInputViewShown }
                }
                view != null
            }
            connection.runOnReady { sendKey('n'); sendKey('i') }
            val horizontalField = InputView::class.java.getDeclaredField("horizontalCandidate").apply { isAccessible = true }
            fun horizontal() = horizontalField.get(view) as org.fcitx.fcitx5.android.input.candidates.horizontal.HorizontalCandidateComponent
            await("Visible Chinese candidate") {
                var found = false
                instrumentation.runOnMainSync { found = horizontal().adapter.candidates.any { it.text == "你" } }
                found
            }
            val fixtureSession = connection.runImmediately { inputSession }
            fun fixtureCandidate(version: Long) = CandidateWord("1", "输入é𠀀", "").apply {
                selectionTarget = CandidateSelectionTarget(CandidateActionContext(fixtureSession, version), 0, false)
            }
            instrumentation.runOnMainSync {
                val input = requireNotNull(view)
                input.handleEvents = false // No engine events may race these synthetic presentation fixtures.
                val deliver = InputView::class.java.getDeclaredMethod("handleFcitxEvent", FcitxEvent::class.java)
                    .apply { isAccessible = true }
                val page = FcitxEvent.PagedCandidateEvent.Data(
                    arrayOf(fixtureCandidate(1)), 0,
                    FcitxEvent.PagedCandidateEvent.LayoutHint.NotSet, false, false)
                deliver.invoke(input, FcitxEvent.PagedCandidateEvent(page))
                val list = FcitxEvent.CandidateListEvent.Data(-1, arrayOf(CandidateWord("1", "列表", "")))
                deliver.invoke(input, FcitxEvent.CandidateListEvent(list))
                assertSame("A true list event must not be suppressed within 500 ms", list.candidates, horizontal().adapter.candidates)
                deliver.invoke(input, FcitxEvent.PagedCandidateEvent(page))
                assertSame(page.candidates, horizontal().adapter.candidates)
            }
            instrumentation.waitForIdleSync()
            val afterTouch = arrayOf(fixtureCandidate(2))
            instrumentation.runOnMainSync {
                val strip = horizontal().view
                val beforeTouch = horizontal().adapter.candidates
                val down = SystemClock.uptimeMillis()
                fun dispatch(action: Int) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        strip.width / 2f, strip.height / 2f, 0)
                    try { strip.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                dispatch(MotionEvent.ACTION_DOWN)
                horizontal().onCandidateUpdate(FcitxEvent.CandidateListEvent.Data(-1,
                    arrayOf(CandidateWord("1", "中间更新", ""))))
                assertSame("Keep displayed candidates while pressed", beforeTouch, horizontal().adapter.candidates)
                dispatch(MotionEvent.ACTION_CANCEL)
                horizontal().onPagedCandidateUpdate(FcitxEvent.PagedCandidateEvent.Data(afterTouch, 0,
                    FcitxEvent.PagedCandidateEvent.LayoutHint.NotSet, false, false))
                assertSame("Drain after dispatch and keep the latest update", beforeTouch, horizontal().adapter.candidates)
            }
            instrumentation.waitForIdleSync()
            instrumentation.runOnMainSync {
                assertSame(afterTouch, horizontal().adapter.candidates)
                assertEquals("Identical text must acquire the latest selection version after touch",
                    afterTouch[0].selectionTarget, horizontal().adapter.candidates[0].selectionTarget)
            }
            var root: org.fcitx.fcitx5.android.input.keyboard.CustomGestureView? = null
            await("Displayed fixture holder") {
                instrumentation.runOnMainSync {
                    root = (horizontal().view.findViewHolderForAdapterPosition(0)
                        as? org.fcitx.fcitx5.android.input.candidates.CandidateViewHolder)?.ui?.root
                }
                root != null
            }
            val popupField = org.fcitx.fcitx5.android.input.BaseInputView::class.java
                .getDeclaredField("candidateCharacterPopup").apply { isAccessible = true }
            fun touch(action: Int, y: Float, down: Long) = instrumentation.runOnMainSync {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, root!!.width / 2f, y, 0)
                try { root!!.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            val down = SystemClock.uptimeMillis()
            touch(MotionEvent.ACTION_DOWN, root!!.height / 2f, down)
            delay(350)
            touch(MotionEvent.ACTION_MOVE, -40f, down)
            instrumentation.runOnMainSync {
                val popup = requireNotNull(popupField.get(view))
                val characters = popup.javaClass.getDeclaredField("characters").apply { isAccessible = true }.get(popup)
                assertEquals(listOf("输", "入", "é", "𠀀"), characters)
                assertTrue((popup as org.fcitx.fcitx5.android.input.candidates.CandidateCharacterPopup).isShowing)
            }
            touch(MotionEvent.ACTION_CANCEL, -40f, down)
            instrumentation.runOnMainSync {
                assertNull(popupField.get(view))
                assertEquals("Cancelling a picker must not commit a character", "", editor.text.toString())
                view!!.unbindCandidateGesture(root!!)
                assertNull(root!!.onGestureListener)
            }
        } finally {
            instrumentation.runOnMainSync {
                view?.handleEvents = true
                activity?.finish()
                prefs.keyboard.longPressDelay.setValue(oldHold)
                prefs.keyboard.textKeyboardLayoutProfile.setValue(oldLayout)
                prefs.candidates.mode.setValue(oldFloating)
            }
            if (previous.isNotBlank() && previous != "null") shell("ime set $previous")
            if (previousHardKeyboard == "null") shell("settings delete secure show_ime_with_hard_keyboard")
            else shell("settings put secure show_ime_with_hard_keyboard $previousHardKeyboard")
            if (!enabled) shell("ime disable $component")
        }
    }

}
