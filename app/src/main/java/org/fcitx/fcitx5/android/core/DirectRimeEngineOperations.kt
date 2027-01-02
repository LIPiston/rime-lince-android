/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.widget.Toast
import org.fcitx.fcitx5.android.data.LinceBundleInstaller
import org.fcitx.fcitx5.android.data.DeploymentProgress
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.data.WanxiangAdvancedFiles
import org.fcitx.fcitx5.android.data.RimeUserDictionaryRestore
import org.fcitx.directrime.Native
import org.fcitx.fcitx5.android.core.engine.ResolvedRimeEngine
import org.fcitx.fcitx5.android.core.engine.RimeEngineKind
import org.fcitx.fcitx5.android.core.engine.RimeEnginePlugins
import org.fcitx.fcitx5.android.core.engine.RimeEngineRepository
import org.fcitx.fcitx5.android.core.engine.RimeEngineSelection
import org.fcitx.fcitx5.android.utils.LogTag
import org.fcitx.fcitx5.android.utils.Logx
import java.io.File

private const val EXTERNAL_STOP_TIMEOUT_MS = 10_000L
private const val EXTERNAL_START_TIMEOUT_MS = 180_000L

/** Engine selection and slot operations run synchronously on the existing native owner. */
internal class DirectRimeEngineOperations(
    private val context: Context,
    private val directBootMode: Boolean,
    private val config: DirectRimeConfig,
    private val repository: () -> RimeEngineRepository,
    private val shared: () -> File,
    private val versionName: String,
    private val owner: Owner,
) {
    /** The backend keeps the only running flag, snapshot and presentation state. */
    interface Owner {
        var started: Boolean
        var configuredEvoFamily: Boolean
        fun clearSnapshot()
        fun clearStartupError()
        fun refreshSchemas()
        fun resetSlotPresentationCaches()
        fun configureScoredLm()
    }

    var activeSelection = RimeEngineSelection.Builtin
        private set
    var newActivation = false
        private set
    private var maintenanceActivationSelection: RimeEngineSelection? = null
    private val processHandler = Handler(Looper.getMainLooper())
    private var externalOperationWatchdog: Runnable? = null

    /** The requested engine failed, but the persisted fallback is already running again. */
    class EngineSwitchRecoveredException(message: String, cause: Exception) :
        IllegalStateException(message, cause)

    fun resetStartupState() {
        owner.configuredEvoFamily = false
        newActivation = false
        activeSelection = RimeEngineSelection.Builtin
    }

    fun startupSucceeded() {
        if (!directBootMode) repository().activationSucceeded(activeSelection)
        cancelExternalOperationWatchdog()
    }

    fun startupFailed(error: Exception) {
        owner.configuredEvoFamily = false
        val failedSelection = activeSelection
        cancelExternalOperationWatchdog()
        // A stable builtin failure stays visible. A selected external or explicit transition
        // must leave the persisted fallback for a fresh process, never load it in this one.
        if (!directBootMode &&
            (failedSelection.kind != RimeEngineKind.BUILTIN || newActivation)) {
            repository().activationFailed(failedSelection,
                "${if (failedSelection.kind == RimeEngineKind.BUILTIN) "内置" else "外部"}引擎启动失败：${error.message ?: error.javaClass.simpleName}")
            scheduleProcessRestart()
        }
    }

    fun completeMaintenanceActivation() {
        maintenanceActivationSelection?.let { selection ->
            repository().activationSucceeded(selection)
            maintenanceActivationSelection = null
            cancelExternalOperationWatchdog()
        }
    }

    fun failMaintenanceActivation(error: Exception): Boolean {
        val failedExternal = maintenanceActivationSelection
        if (failedExternal != null) {
            owner.configuredEvoFamily = false
            maintenanceActivationSelection = null
            repository().activationFailed(failedExternal,
                "外部引擎重新启动失败：${error.message ?: error.javaClass.simpleName}")
            // Setup may have partially run; the persisted fallback starts in the next process.
            owner.started = false
            cancelExternalOperationWatchdog()
            scheduleProcessRestart()
        }
        return failedExternal != null
    }

    fun configureSelectedEngine(): Boolean {
        owner.configuredEvoFamily = false
        if (directBootMode) {
            activeSelection = RimeEngineSelection.Builtin
            return false
        }
        val (state, forceFullCheck) = repository().beginActivation()
        newActivation = forceFullCheck
        // Set this before payload publication, provider revalidation or profile checks. Any of
        // those can fail and must roll back the persisted external selection, not blame builtin.
        activeSelection = state.active
        if (state.active.kind != RimeEngineKind.BUILTIN) {
            armExternalOperationWatchdog(EXTERNAL_START_TIMEOUT_MS)
        }
        val plugins = if (state.active.kind == RimeEngineKind.PLUGIN) {
            RimeEnginePlugins.discover(context, state.active.id)
        } else emptyList()
        val resolved = repository().resolveActive(plugins)
        require(resolved.selection == state.active) {
            "已选择的外部引擎文件、签名或安装状态发生变化"
        }
        // resolveActive snapshots a provider payload by authorized hash. Re-query package
        // certificate and metadata after that copy so an update race cannot inherit consent.
        if (state.active.kind == RimeEngineKind.PLUGIN) {
            RimeEnginePlugins.requireCurrent(context,
                plugins.singleOrNull() ?: error("引擎提供 APK 不可用"))
        }
        val profiles = config.directoryState().findByName("Profiles")?.value.orEmpty()
            .lineSequence().filter(String::isNotBlank).toSet()
        val targetProfile = when (resolved) {
            ResolvedRimeEngine.Builtin -> state.builtinProfile
                ?.takeIf { (forceFullCheck || state.restoreBuiltinProfile) && it in profiles }
            is ResolvedRimeEngine.External -> resolved.profile.also {
                require(it in profiles) { "引擎绑定的方案工作目录不存在：$it" }
                config.requireExternalEngineProfile(it)
            }
        }
        if (targetProfile != null && targetProfile != config.current) config.switch(targetProfile)
        when (resolved) {
            ResolvedRimeEngine.Builtin -> Native.selectBuiltin()
            is ResolvedRimeEngine.External -> {
                val file = File(resolved.filePath)
                require(file.isFile) { "外部引擎文件不存在" }
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                    Native.configureExternal(descriptor.fd, resolved.entrySymbol, resolved.payloadSha256)
                }
                owner.configuredEvoFamily = resolved.evoFamily
            }
        }
        return forceFullCheck
    }

    fun switchVariantOnOwner() {
        require(!directBootMode) { "首次解锁前不能切换 Rime 引擎" }
        val requested = repository().state()
        if (requested.active == activeSelection && requested.activation == null) return
        val requestedSelection = requested.active

        // Keep this outside the recoverable target-load block. If the current engine cannot
        // finalize cleanly, starting any other slot in the contaminated process is unsafe; an
        // armed external watchdog remains responsible for the process-level fallback.
        stopNativeForEngineSwitch()
        try {
            val fullCheck = configureSelectedEngine()
            require(activeSelection == requestedSelection) { "待切换引擎状态已变化" }
            startConfiguredEngine(fullCheck)
            owner.refreshSchemas()
            owner.resetSlotPresentationCaches()
            repository().activationSucceeded(activeSelection)
            cancelExternalOperationWatchdog()
            owner.clearStartupError()
        } catch (targetError: Exception) {
            owner.configuredEvoFamily = false
            cancelExternalOperationWatchdog()
            // start() can fail after selecting the target slot. stop() is idempotent and clears
            // any session/notification handler that was installed before the failure surfaced.
            owner.started = false
            armExternalOperationWatchdog(EXTERNAL_STOP_TIMEOUT_MS)
            try {
                Native.stop()
                cancelExternalOperationWatchdog()
            } catch (stopError: Exception) {
                targetError.addSuppressed(stopError)
                // The target slot could still own sessions, callbacks or partly initialized
                // module state. Never load the fallback into this contaminated process.
                scheduleProcessRestart()
                throw targetError
            }

            try {
                repository().activationFailed(requestedSelection,
                    "引擎切换失败，已恢复先前引擎：${targetError.message ?: targetError.javaClass.simpleName}")
                val fallbackFullCheck = configureSelectedEngine()
                check(activeSelection != requestedSelection) { "没有可用的回退引擎" }
                startConfiguredEngine(fallbackFullCheck)
                owner.refreshSchemas()
                owner.resetSlotPresentationCaches()
                repository().activationSucceeded(activeSelection)
                cancelExternalOperationWatchdog()
                owner.clearStartupError()
            } catch (recoveryError: Exception) {
                owner.configuredEvoFamily = false
                if (recoveryError !== targetError) targetError.addSuppressed(recoveryError)
                owner.started = false
                cancelExternalOperationWatchdog()
                // The activation record is deliberately left attempted. A fresh process will
                // reject the incomplete fallback and continue to the built-in safety net.
                scheduleProcessRestart()
                throw targetError
            }
            throw EngineSwitchRecoveredException(
                "目标引擎加载失败，已恢复先前引擎：${targetError.message ?: targetError.javaClass.simpleName}",
                targetError)
        }
    }

    /** Stop only the current native slot; unlike [stopForRestart], selection may differ. */
    private fun stopNativeForEngineSwitch() {
        owner.configuredEvoFamily = false
        if (!owner.started) return
        // Even the trusted built-in slot must not leave the visible switch UI waiting forever.
        // The watchdog is a last-resort crash-consistent fallback, never the normal switch path.
        armExternalOperationWatchdog(EXTERNAL_STOP_TIMEOUT_MS)
        // A throwing finalize leaves this slot unusable. Keep the watchdog armed and prevent the
        // maintenance recovery path from re-opening input before the guarded process exits.
        owner.started = false
        owner.clearSnapshot()
        Native.stop()
        cancelExternalOperationWatchdog()
    }

    private fun startConfiguredEngine(fullCheck: Boolean) {
        armExternalOperationWatchdog(EXTERNAL_START_TIMEOUT_MS)
        startProfile(fullCheck)
    }

    private fun prepareMaintenanceRestart() {
        if (!directBootMode) {
            val persisted = repository().state()
            if (persisted.active != activeSelection ||
                (activeSelection.kind == RimeEngineKind.BUILTIN && persisted.activation != null)) {
                scheduleProcessRestart()
                error("引擎选择已改变，正在用新进程应用设置")
            }
        }
        if (!directBootMode && activeSelection.kind != RimeEngineKind.BUILTIN &&
            maintenanceActivationSelection == null) {
            val (guarded, _) = repository().beginActivation()
            if (guarded.active != activeSelection) {
                // A previous restart never completed. beginActivation already persisted the
                // fallback; this process still owns the old DSO and must not initialize it again.
                scheduleProcessRestart()
                error("外部引擎上次重新启动未完成，正在恢复回退引擎")
            }
            maintenanceActivationSelection = activeSelection
            val boundProfile = repository().activeExternalProfile()
                ?: error("活动外部引擎没有绑定工作目录")
            config.requireExternalEngineProfile(boundProfile)
            if (config.current != boundProfile) config.switch(boundProfile)
        }
    }

    fun stopForRestart() {
        prepareMaintenanceRestart()
        if (!owner.started) return
        if (activeSelection.kind != RimeEngineKind.BUILTIN) {
            armExternalOperationWatchdog(EXTERNAL_STOP_TIMEOUT_MS)
        }
        Native.stop()
        owner.started = false
        cancelExternalOperationWatchdog()
    }

    fun restart() {
        prepareMaintenanceRestart()
        if (owner.started) stopForRestart()
        if (activeSelection.kind != RimeEngineKind.BUILTIN) {
            armExternalOperationWatchdog(EXTERNAL_START_TIMEOUT_MS)
        }
        startProfile(fullCheck = true)
    }

    fun startInitial() = startProfile(newActivation || WanxiangAdvancedFiles.needsDeploymentRepair(config.user))

    private fun startProfile(fullCheck: Boolean) = DeploymentProgress.track { openProfile(fullCheck) }

    private fun openProfile(fullCheck: Boolean) {
        val start = {
            Native.start(shared().absolutePath, config.user.absolutePath, versionName,
                fullCheck = fullCheck, minLogLevel = DirectRimeEngineLog.minLevel())
            owner.started = true
            owner.configureScoredLm()
        }
        // No CE metadata or bundle IO before first unlock. External engines keep their own
        // profiles; only recover an interrupted local file transaction before opening one.
        if (directBootMode) { start(); return }
        val installer = LinceBundleInstaller(config.user, File(config.root, "config/lince-bundles"),
            appVersion = "${BuildConfig.VERSION_CODE}:$versionName", progress = DeploymentProgress::report) {
            context.assets.open("bundled/rime-lince/$it")
        }
        installer.recover()
        if (activeSelection.kind != RimeEngineKind.BUILTIN) { start(); restoreUserDictionaries(start); return }
        installer.activate(
            eligible = config.user.absoluteFile == File(config.dataRoot, config.current).absoluteFile,
            start = { changed ->
                Native.start(shared().absolutePath, config.user.absolutePath, versionName,
                    fullCheck = fullCheck || changed, minLogLevel = DirectRimeEngineLog.minLevel())
                owner.started = true
                owner.configureScoredLm()
            },
            stop = { Native.stop(); owner.started = false },
            verify = { manifest, firstInstall ->
                check(Native.deploymentSucceeded()) { "猞猁方案部署失败，资源已回滚；请检查日志后重新部署" }
                val available = Native.schemaEntries().toList().chunked(2).map { it[0] }
                val current = Native.currentSchema()
                check(available.isNotEmpty() && current in available) {
                    "猞猁方案部署后不可用，请检查个人配置并重新部署"
                }
                check(File(config.user, "build/$current.schema.yaml").let { it.isFile && it.length() > 0 }) {
                    "猞猁方案编译文件缺失，请重新部署"
                }
                check(manifest.defaultSchema == "lince")
                if (firstInstall) {
                    check(current == manifest.defaultSchema && available.containsAll(manifest.schemas)) {
                        "猞猁默认方案或双拼方案不完整，请重新部署"
                    }
                    manifest.schemas.forEach { schema ->
                        check(File(config.user, "build/$schema.schema.yaml").let { it.isFile && it.length() > 0 }) {
                            "猞猁方案未编译：$schema"
                        }
                    }
                    listOf("lince.table.bin", "lince.prism.bin", "melt_eng.table.bin", "radical_pinyin.table.bin").forEach {
                        check(File(config.user, "build/$it").let { file -> file.isFile && file.length() > 0 }) {
                            "猞猁词典编译文件缺失：$it"
                        }
                    }
                }
            },
            recovered = { error ->
                Logx.e(LogTag.RimeLifecycle, "bundled resource update rolled back: ${error.message}")
                processHandler.post {
                    Toast.makeText(context, "猞猁资源更新失败，已恢复旧版：${error.message}", Toast.LENGTH_LONG).show()
                }
            },
        )
        restoreUserDictionaries(start)
    }

    private fun restoreUserDictionaries(start: () -> Unit) {
        val profile = config.current
        val target = config.user.canonicalFile
        try {
            RimeUserDictionaryRestore.applyPending(config.root, profile, target, context.cacheDir) { file ->
                config.requireUpdateTarget(profile, target.path)
                Native.restoreUserDictionary(file.absolutePath)
            }
        } catch (error: Exception) {
            // A failed merge retains unapplied snapshots. Reopen native before allowing input;
            // restore_user_dict may have finalized the previous instance before failing.
            Native.stop()
            owner.started = false
            start()
            Logx.e(LogTag.RimeLifecycle, "backup user dictionary restore failed: ${error.javaClass.simpleName}")
            processHandler.post {
                Toast.makeText(context, "备份词库尚未合并，将在下次启用此工作目录时重试：${error.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun scheduleProcessRestart() {
        cancelExternalOperationWatchdog()
        processHandler.postDelayed({
            android.os.Process.killProcess(android.os.Process.myPid())
        }, 500)
    }

    private fun armExternalOperationWatchdog(delayMillis: Long) {
        cancelExternalOperationWatchdog()
        val watchdog = Runnable {
            Logx.e(LogTag.RimeLifecycle, "engine operation timed out; killing guarded process")
            android.os.Process.killProcess(android.os.Process.myPid())
        }
        externalOperationWatchdog = watchdog
        processHandler.postDelayed(watchdog, delayMillis)
    }

    private fun cancelExternalOperationWatchdog() {
        externalOperationWatchdog?.let(processHandler::removeCallbacks)
        externalOperationWatchdog = null
    }
}
