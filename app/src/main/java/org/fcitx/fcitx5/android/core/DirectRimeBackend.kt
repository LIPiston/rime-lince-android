/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.fcitx.fcitx5.android.data.DeploymentProgress
import org.fcitx.fcitx5.android.data.DeploymentStage

import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.tracing.trace
import kotlinx.coroutines.*
import android.os.UserManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.fcitx.fcitx5.android.data.spatial.SpatialModelStore
import org.fcitx.fcitx5.android.input.keyboard.spatial.KeyHitGeometry
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialProfileKey
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialKeyId
import org.fcitx.fcitx5.android.input.keyboard.spatial.TouchOrigin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import org.fcitx.directrime.Native
import org.fcitx.directrime.Snapshot
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.data.DataManager
import org.fcitx.fcitx5.android.core.engine.RimeEngineStore
import org.fcitx.fcitx5.android.data.WanxiangAdvancedFiles
import org.fcitx.fcitx5.android.data.RimeProfileImportTransaction
import org.fcitx.fcitx5.android.data.RimeProfileUpdateInstaller
import org.fcitx.fcitx5.android.data.usage.CorrectionUsageRecorder
import org.fcitx.fcitx5.android.data.usage.ShortSessionCaptureRecorder
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreference
import org.fcitx.fcitx5.android.utils.LogTag
import org.fcitx.fcitx5.android.utils.Logx
import timber.log.Timber
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** Original frontend contract implemented directly on librime's single owner thread. */
class DirectRimeBackend(context: Context) : InputEngine, FrontendPublicationSnapshotSource {
    private val context = FcitxApplication.getInstance().directBootAwareContext
    private val directBootMode = FcitxApplication.getInstance().isDirectBootMode
    private val owner = Executors.newSingleThreadExecutor { Thread(it, "rime-main") }.asCoroutineDispatcher()
    // Ready is published while the lifecycle lock is held. Resume waiting keys
    // through the owner queue, after the current callback publishes ReadyEvent.
    override val interactiveDispatcher: CoroutineDispatcher get() = owner
    private val interactivePriority = InteractiveThreadPriority()
    private val engineScope = CoroutineScope(SupervisorJob() + owner)
    private var correctionJob: Job? = null
    private val correctionSearch = PinyinCorrectionSearch(
        openPrior = { this.context.assets.open("bundled/rime-lince/data/lince-correction-prior.bin") },
        onUnavailable = { Timber.w("Correction prior unavailable: %s", it.javaClass.simpleName) },
    )
    @Volatile private var correctionLayout: CorrectionKeyLayout? = null
    internal fun updateCorrectionLayout(layout: CorrectionKeyLayout?) {
        correctionLayout = layout
    }
    private val correctionPreferenceListener = ManagedPreference.OnChangeListener<Boolean> { _, _ ->
        engineScope.launch {
            correctionJob?.cancel()
            configureScoredLmOnOwner()
            if (started && !maintenance) act(20)
        }
    }
    private var lastScoredLmQueries = -1L
    private fun scoredLmPath() = File(context.filesDir, "scored-lm/u1-lm.bin")
    /** Numeric-only; never logs the model path, candidate text or raw input. */
    private fun scoredLmLog(event: String, stats: LongArray): String {
        if (stats.size < 16) return "scored_lm event=$event stats=absent"
        return "scored_lm event=$event enabled=${stats[0]} loaded=${stats[1]} reason=${stats[2]} " +
            "bytes=${stats[3]} load_us=${stats[4]} rss_before_kb=${stats[5]} rss_after_kb=${stats[6]} " +
            "queries=${stats[7]} applied=${stats[8]} fallbacks=${stats[9]} budget=${stats[10]} " +
            "invalid=${stats[11]} query_us=${stats[12]} infer_us=${stats[13]} texts=${stats[14]} nodes=${stats[15]}"
    }
    private fun configureScoredLmOnOwner() {
        if (!started) return
        val enabled = !directBootMode && AppPrefs.isInitialized() &&
            AppPrefs.getInstance().internal.scoredLatticeEnabled.getValue()
        val stats = try {
            Native.configureScoredLm(enabled, if (enabled) scoredLmPath().absolutePath else "")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
        lastScoredLmQueries = stats.getOrElse(7) { 0L }
        if (BuildConfig.DEBUG) Logx.i(LogTag.RimeInputTiming, scoredLmLog("configure", stats))
    }
    private fun logScoredLmQuery() {
        if (!BuildConfig.DEBUG) return
        val stats = try { Native.scoredLmStats() } catch (_: Exception) { return }
        val queries = stats.getOrElse(7) { 0L }
        if (queries <= 0L || queries == lastScoredLmQueries) return
        lastScoredLmQueries = queries
        Logx.i(LogTag.RimeInputTiming, scoredLmLog("query", stats))
    }
    override suspend fun supportsScoredCorrection(): Boolean = onOwner {
        if (directBootMode || !started || maintenance) return@onOwner false
        try { Native.supportsScoredCorrection() }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { false }
    }
    private val predictionLearningPreferenceListener = ManagedPreference.OnChangeListener<Boolean> { _, _ ->
        engineScope.launch {
            syncPredictionLearning()
            if (started && !maintenance && snapshot?.generation == inputSession)
                refreshPresentation(forceCandidates = true)
        }
    }
    private val spatialPreferenceListener = ManagedPreference.OnChangeListener<Boolean> { _, _ ->
        revokeSpatialLearning()
        engineScope.launch { syncSpatialLearning() }
    }
    private val assetPrewarmer = DirectRimeAssetPrewarmer(this.context, engineScope)
    private val correctionUsage by lazy { CorrectionUsageRecorder.get(this.context) }
    private val shortSessionCapture by lazy { ShortSessionCaptureRecorder.get(this.context) }
    private val personalContextPrefs by lazy { PersonalContextPreferenceStore.get(this.context) }
    @Volatile private var internalPanelActive = false
    private val registry = FcitxLifecycleRegistry()
    override val lifecycle: FcitxLifecycle get() = registry
    override val isReady get() = registry.currentState == FcitxLifecycle.State.READY && started
    private val epoch = AtomicLong()
    private val bindingLock = Any()
    private val keyGate = InputKeyGate()
    private val spatialConsent = AtomicLong(1)
    private val spatialPermit = MutableStateFlow(SpatialLearningPermit.DENIED)
    override val spatialLearningPermit = spatialPermit.asStateFlow()
    private val spatialLearning = DirectRimeSpatialLearning(
        engineScope, { spatialPermit.value }, ::spatialStorageAvailable,
        { model ->
            check(spatialStorageAvailable()) { "Spatial storage unavailable" }
            val store = SpatialModelStore(this.context, model)
            object : DirectRimeSpatialLearning.Storage {
                override fun load() = store.load()
                override fun save(permit: SpatialLearningPermit, identity: SpatialSessionIdentity) = store.save(permit, identity)
                override fun clear() = store.clear()
            }
        },
    )
    override val spatialModel get() = spatialLearning.model

    private fun spatialStorageAvailable(): Boolean = !directBootMode &&
        (Build.VERSION.SDK_INT < 24 || (!context.isDeviceProtectedStorage &&
            runCatching { context.getSystemService(UserManager::class.java)?.isUserUnlocked == true }.getOrDefault(false)))

    /** May be invoked by lifecycle/settings threads; grants are exclusively issued on the owner. */
    private fun revokeSpatialLearning() = synchronized(bindingLock) {
        spatialPermit.value = SpatialLearningPermit.DENIED
        spatialConsent.incrementAndGet()
        spatialLearning.invalidate()
    }

    private fun syncSpatialLearning(value: Snapshot? = snapshot) = synchronized(bindingLock) {
        val allowed = spatialStorageAvailable() && started && !maintenance && !internalPanelActive &&
            !bypassesRime() && appliedNoLearning != true &&
            flags.flags and CapabilityFlag.PasswordOrSensitive.flag == 0UL &&
            binding?.let { it.generation == inputSession && it.needsRime &&
                it.flags.flags and CapabilityFlag.PasswordOrSensitive.flag == 0UL } == true &&
            value?.ready == true && value.generation == inputSession && value.hostContextAllowed &&
            !value.ascii && AppPrefs.isInitialized() && AppPrefs.getInstance().internal.spatialTouchEnabled.getValue() &&
            !spatialLearning.clearing
        if (!allowed) {
            if (spatialPermit.value.allowed) revokeSpatialLearning()
            return@synchronized
        }
        val permit = SpatialLearningPermit(true, inputSession, epoch.get(),
            value.hostContextPolicyRevision, spatialConsent.get())
        if (spatialPermit.value != permit) {
            revokeSpatialLearning()
            spatialPermit.value = permit.copy(inputEpoch = epoch.get(), consentToken = spatialConsent.get())
        }
        spatialLearning.synchronizePermission(spatialPermit.value)
    }

    override suspend fun recordSpatialTouch(
        origin: TouchOrigin, profile: SpatialProfileKey, neighbors: List<SpatialKeyId>,
        keyWidth: Float, keyHeight: Float, centerX: Float, centerY: Float, permit: SpatialLearningPermit,
    ) = onOwner {
        syncSpatialLearning()
        if (!permit.allowed || spatialPermit.value != permit) return@onOwner
        val geometry = try { KeyHitGeometry(origin.physicalKeyId, origin.resolvedChar,
            centerX, centerY, keyWidth, keyHeight, true, neighbors.toList()) }
        catch (_: IllegalArgumentException) { spatialLearning.clearTransient(); return@onOwner }
        spatialLearning.record(origin, profile, geometry, permit)
    }

    override fun clearSpatialModel() {
        revokeSpatialLearning()
        spatialLearning.clear()
    }
    override suspend fun clearSpatialModelAndAwait(): Boolean {
        revokeSpatialLearning()
        val result = spatialLearning.clear().await()
        onOwner { syncSpatialLearning() }
        return result
    }
    private data class Binding(val generation: Long, val program: String, val flags: CapabilityFlags, val needsRime: Boolean)
    private class ImportProfilePreparation(
        val archivePath: String,
        val destinationPath: String,
        val registeredProfiles: Set<String>,
    ) {
        var transaction: RimeProfileImportTransaction? = null
    }
    @Volatile private var binding: Binding? = null
    override val inputSession get() = epoch.get()
    override fun invalidateInputSession(): Long {
        revokeSpatialLearning()
        val generation = synchronized(bindingLock) {
            epoch.incrementAndGet().also { binding = null; keyGate.invalidate(it) }
        }
        assetPrewarmer.invalidate()
        hostContext = null
        activePersonalOrderMap = null
        publicationState.invalidateHostContext(generation)
        return generation
    }
    override fun prepareInputSession(generation: Long, program: String, flags: CapabilityFlags, needsRime: Boolean) {
        synchronized(bindingLock) {
            if (generation != inputSession) return
            // A ReadyEvent can re-apply TYPE_NULL metadata after the first real
            // key promoted this binding. Demand is monotonic within an editor
            // generation; only invalidating that generation may revoke it.
            val requested = needsRime || binding?.let { it.generation == generation && it.needsRime } == true
            val next = Binding(generation, program, flags, requested)
            if (next != binding) {
                revokeSpatialLearning()
                binding = next
                keyGate.prepare(generation, requested)
                publicationState.invalidateHostContext(generation)
            }
        }
    }
    override fun requireInputSession(generation: Long): Boolean = synchronized(bindingLock) {
        val previous = binding ?: return false
        if (generation != inputSession || previous.generation != generation || previous.needsRime) return false
        binding = previous.copy(needsRime = true)
        keyGate.prepare(generation, true)
        true
    }
    override fun setKeyboardWindowVisible(visible: Boolean) {
        if (!directBootMode && assetPrewarmer.setVisible(visible)) engineScope.launch { requestAssetPrewarm() }
    }
    override fun setInternalPanelActive(active: Boolean) {
        internalPanelActive = active
        if (active) revokeSpatialLearning() else engineScope.launch { syncSpatialLearning() }
    }
    override fun onKeyboardTouchStarted() {
        if (!directBootMode) assetPrewarmer.inputStarted()
    }
    override fun captureInputKey(): InputKeyGate.Ticket? {
        assetPrewarmer.inputStarted()
        return keyGate.capture { reason ->
            Logx.w(LogTag.RimeInputQueue, "key_rejected generation=$inputSession reason=$reason")
        }
    }
    override fun canDeliverInputKey(ticket: InputKeyGate.Ticket): Boolean {
        val deliver = keyGate.canDeliver(ticket)
        if (ticket.waitedForBinding) Logx.i(LogTag.RimeInputQueue,
            "binding_key generation=${ticket.generation} wait_ms=${(System.nanoTime() - ticket.capturedNanos) / 1_000_000} delivered=$deliver")
        return deliver
    }
    override fun releaseInputKey(ticket: InputKeyGate.Ticket) = keyGate.release(ticket)
    private val events = InputEventQueue()
    // Owner-only sequence, deliberately independent of input/session and native revisions.
    private var inputEventBarrierId = 0L
    private val flow = MutableSharedFlow<FcitxEvent<*>>(extraBufferCapacity = 64)
    override val eventFlow = flow.asSharedFlow()
    private val config = DirectRimeConfig(this.context)
    private val engineRepository by lazy { RimeEngineStore.repository(this.context) }
    private val profileOperations by lazy {
        DirectRimeProfileOperations(config, { engineRepository }, ::stopNativeForRestart, ::restartNative)
    }
    private val inputTypeOperations by lazy {
        DirectRimeInputTypeOperations(object : DirectRimeInputTypeOperations.Owner {
            override val started get() = this@DirectRimeBackend.started
            override val maintenance get() = this@DirectRimeBackend.maintenance
            override val evo get() = configuredEvoFamily
            override val generation get() = inputSession
            override val profile get() = config.current
            override val user get() = config.user
            override val engineIdentity get() = engineOperations.activeSelection.toString()
            override fun requireAvailable() {
                org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
                require(!directBootMode && started && !maintenance) { "引擎正在维护或不可用" }
                require(engineRepository.state().active == engineOperations.activeSelection) { "输入引擎选择已改变" }
            }
            override fun requireProfile(profile: String, path: String) = config.requireUpdateTarget(profile, path)
            override fun refresh() = refreshPresentation(forceCandidates = true)
        })
    }
    private val engineOperations = DirectRimeEngineOperations(
        this.context, directBootMode, config, { engineRepository }, { shared }, BuildConfig.VERSION_NAME,
        object : DirectRimeEngineOperations.Owner {
            override var started: Boolean
                get() = this@DirectRimeBackend.started
                set(value) { this@DirectRimeBackend.started = value }
            override var configuredEvoFamily: Boolean
                get() = this@DirectRimeBackend.configuredEvoFamily
                set(value) { this@DirectRimeBackend.configuredEvoFamily = value }
            override fun clearSnapshot() { revokeSpatialLearning(); snapshot = null }
            override fun clearStartupError() { startupError = "" }
            override fun refreshSchemas() = this@DirectRimeBackend.refreshSchemas()
            override fun resetSlotPresentationCaches() = this@DirectRimeBackend.resetEngineSlotPresentationCaches()
            override fun configureScoredLm() = this@DirectRimeBackend.configureScoredLmOnOwner()
        },
    )
    @Volatile private var started = false
    // Successful configuration of the selected native slot; maintenance stop/start retains that slot.
    private var configuredEvoFamily = false
    @Volatile private var snapshot: Snapshot? = null
    private var program = ""
    private var activeUid = -1
    private var flags = CapabilityFlags.DefaultFlags
    private var appliedNoLearning: Boolean? = null
    // Host text is transient owner state and is read only after the native privacy permission check.
    @Volatile private var hostContext: HostContextSnapshot? = null
    private data class ActivePersonalOrderMap(
        val generation: Long,
        val candidateVersion: Long,
        val page: Int,
        val schema: String,
        val nativeIndices: IntArray,
    )
    @Volatile private var activePersonalOrderMap: ActivePersonalOrderMap? = null
    // Personal same-code candidate ordering is always enabled after unlock; there is no UI toggle.
    private fun personalContextPreferenceEnabled(): Boolean =
        !directBootMode
    private var predictionGrantGeneration = Long.MIN_VALUE
    private var predictionGrant = ""
    private fun predictionLearningEnabled(): Boolean =
        !directBootMode && !internalPanelActive && !forwardsKeysDirectly() && appliedNoLearning != true &&
            flags.flags and CapabilityFlag.PasswordOrSensitive.flag == 0UL &&
            AppPrefs.isInitialized() && AppPrefs.getInstance().internal.predictionLearningEnabled.getValue()

    private fun syncPredictionLearning(value: Snapshot? = snapshot) {
        if (!started || maintenance || value?.ready != true || value.generation != inputSession) return
        if (predictionGrantGeneration != value.generation) {
            predictionGrantGeneration = value.generation
            predictionGrant = java.util.UUID.randomUUID().toString()
        }
        Native.configurePredictionLearning(value.generation, if (predictionLearningEnabled()) predictionGrant else "")
    }
    override suspend fun acknowledgePredictionCommit(generation: Long, token: String, accepted: Boolean) = onOwner {
        if (generation != inputSession || !predictionLearningEnabled()) return@onOwner
        syncPredictionLearning()
        Native.acknowledgePredictionLearning(generation, token, accepted)
        if (!accepted) refreshPresentation(forceCandidates = true)
    }
    override suspend fun resetPredictionLearning(generation: Long) = onOwner {
        if (started && !maintenance && generation == inputSession) {
            Native.resetPredictionLearning(generation)
            refreshPresentation(forceCandidates = true)
        }
    }
    override suspend fun clearPredictionLearning(): Boolean = onOwner {
        if (directBootMode || internalPanelActive || flags.flags and CapabilityFlag.PasswordOrSensitive.flag != 0UL)
            return@onOwner false
        withSwitchSession { current, idle ->
            // A confirmed delete may run with the preference off. Native and Lua still enforce privacy.
            Native.configurePredictionLearning(current.generation, java.util.UUID.randomUUID().toString())
            try { Native.clearPredictionLearning(current.generation) }
            finally {
                Native.configurePredictionLearning(current.generation, "")
                if (!idle) refreshPresentation(forceCandidates = true)
            }
        } ?: false
    }
    private fun activeHostContextFor(value: Snapshot): HostContextSnapshot? {
        val ctx = hostContext ?: return null
        if (!value.hostContextAllowed || ctx.clearing ||
            ctx.inputSession != value.generation ||
            ctx.permissionRevision != value.hostContextPolicyRevision
        ) return null
        return ctx
    }
    private fun computeActivePersonalOrder(value: Snapshot, candidates: Array<String>): IntArray? {
        if (!personalContextPreferenceEnabled() || !value.ready || value.ascii || value.page != 0 ||
            value.schema != "lince" || value.preedit.isEmpty() || candidates.size < 2 ||
            value.strokeSequence.isNotEmpty() || forwardsKeysDirectly() ||
            appliedNoLearning == true ||
            flags.flags and CapabilityFlag.PasswordOrSensitive.flag != 0UL ||
            value.comments.any { it.startsWith("纠错 · ") }
        ) return null
        val ctx = activeHostContextFor(value) ?: return null
        return personalContextPrefs.computeTopKPermutation(ctx.text, candidates)
    }
    private var bindingKeys = 0
    private var bindingSelections = 0
    // Written on the owner, read on the caller's dispatcher (select() evaluates its argument
    // before entering the owner).
    @Volatile
    private var pagingMode = 1
    private var schemas = emptyList<Pair<String, String>>()
    private var optionRows = emptyList<List<String>>()
    private var optionsRevision = Long.MIN_VALUE
    override val candidateActionContext get() = CandidateActionContext(inputSession, publicationState.candidateVersion)
    override val candidateTabActionContext get() = snapshot?.let {
        CandidateTabActionContext(it.generation, it.tabsRevision)
    } ?: CandidateTabActionContext(inputSession, 0)
    private data class ForwardedKey(val sym: Int, val scanCode: Int, val virtual: Boolean)
    private val forwardedKeys = mutableSetOf<ForwardedKey>()
    private var startupError = ""
    private val inputMethodEntryCache = DirectRimeInputMethodEntryCache()
    private val publicationState = DirectRimePublicationState(
        entry(null), ::buildStatusActions, SystemClock::elapsedRealtimeNanos,
    )
    private val statusHints = DirectRimeStatusHintScheduler(
        engineScope, SystemClock::uptimeMillis, { started && it == inputSession },
        { generation ->
            val batch = publicationState.expireStatusHint(generation)
            if (batch.isNotEmpty()) events.offer(batch)
        },
    )
    @Volatile private var maintenance = false
    private val maintenanceCoordinator = DirectRimeMaintenanceCoordinator(
        object : DirectRimeMaintenanceCoordinator.Owner<Binding> {
            override val started get() = this@DirectRimeBackend.started
            override val inputSession get() = this@DirectRimeBackend.inputSession
            override fun enterMaintenance(): Pair<Long, Binding?> {
                maintenance = true
                revokeSpatialLearning()
                assetPrewarmer.invalidate()
                keyGate.block()
                return synchronized(bindingLock) {
                    val previous = binding
                    val next = epoch.incrementAndGet()
                    binding = null
                    keyGate.invalidate(next)
                    next to previous
                }
            }
            override fun leaveMaintenance() {
                maintenance = false
                keyGate.running(started)
                events.offer(listOf(FcitxEvent.RimeSettingsEvent(started)))
            }
            override suspend fun <T> onOwner(operation: () -> T) = this@DirectRimeBackend.onOwner(operation)
            override fun clearBinding(generation: Long) = this@DirectRimeBackend.clearBinding(generation)
            override fun publishMaintenanceStatus(generation: Long) {
                publicationState.clearStatusActions()
                events.offer(listOf(FcitxEvent.RimeSettingsEvent(false)))
                events.offer(listOf(FcitxEvent.StatusAreaEvent(
                    FcitxEvent.StatusAreaEvent.Data(statusAreaActionsCached, inputMethodEntryCached)
                ).apply { inputSession = generation }))
            }
            override fun showUnavailable(message: String) = this@DirectRimeBackend.showUnavailable(message)
            override fun refreshSchemas() = this@DirectRimeBackend.refreshSchemas()
            override fun completeActivation() = engineOperations.completeMaintenanceActivation()
            override fun failActivation(error: Exception) = engineOperations.failMaintenanceActivation(error)
            override fun hasUsableBinding(generation: Long) = this@DirectRimeBackend.hasUsableBinding(generation)
            override fun currentBinding(generation: Long) = synchronized(bindingLock) {
                binding?.takeIf { it.generation == generation }
            }
            override fun prepareBinding(generation: Long, previous: Binding) = prepareInputSession(
                generation, previous.program, previous.flags, previous.needsRime,
            )
            override fun beginBinding(generation: Long) = begin(generation)
        },
    )
    private val interactionTargets = DirectRimeInteractionTargets(
        object : DirectRimeInteractionTargets.Owner {
            override val acceptsInput get() = this@DirectRimeBackend.acceptsInput
            override val inputSession get() = this@DirectRimeBackend.inputSession
            override val snapshot get() = this@DirectRimeBackend.snapshot
            override val candidateActionContext get() = this@DirectRimeBackend.candidateActionContext
            override val candidateTabActionContext get() = this@DirectRimeBackend.candidateTabActionContext
            override val started get() = this@DirectRimeBackend.started
            override val maintenance get() = this@DirectRimeBackend.maintenance
            override val candidateVersion get() = publicationState.candidateVersion
            override val preeditMode get() = config.preeditMode
            override val clientPreeditText get() = clientPreeditCached.toString()
            override fun rawInput(value: Snapshot) = Native.rawInput(value.generation, value.revision)
            override fun restoreClientCursor(generation: Long) {
                events.offer(listOf(FcitxEvent.ClientPreeditEvent(clientPreeditCached).apply { inputSession = generation }))
            }
            override fun moveRawCursor(target: Int) = act(9, target)?.ready == true
        },
    )
    override val acceptsInput get() = keyGate.canProcess()
    override val inputMethodEntryCached get() = publicationState.inputMethodEntryCached
    override val statusAreaActionsCached get() = publicationState.statusAreaActionsCached
    override val clientPreeditCached get() = publicationState.clientPreeditCached
    override val inputPanelCached get() = publicationState.inputPanelCached
    override val candidateEventCached get() = publicationState.lastCandidateEvent
    override val hostContextPermission get() = publicationState.hostContextPermissionCached

    override fun frontendPublicationFrame() = publicationState.publicationFrame()

    init {
        if (AppPrefs.isInitialized()) {
            AppPrefs.getInstance().keyboard.autoCorrection.registerOnChangeListener(correctionPreferenceListener)
            AppPrefs.getInstance().internal.scoredLatticeEnabled.registerOnChangeListener(correctionPreferenceListener)
            AppPrefs.getInstance().internal.predictionLearningEnabled.registerOnChangeListener(predictionLearningPreferenceListener)
            AppPrefs.getInstance().internal.spatialTouchEnabled.registerOnChangeListener(spatialPreferenceListener)
        }
        // Emission is independent of the native owner. A slow UI never drops commits
        // and cannot deadlock the owner by requesting a candidate page while collecting.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            while (true) for (event in events.receive()) {
                InputDiagnostics.emitting(event)
                flow.emit(event)
            }
        }
    }

    private val runtime = EngineLifecycleController(
        scope = engineScope,
        registry = registry,
        onStarting = {
            keyGate.starting()
            showUnavailable("正在准备／部署猞猁方案，请稍候…")
        },
        initialize = {
            // EngineLifecycleController may start this Backend more than once. Never attribute an
            // assets/config failure in this run to the prior run's external selection or guard.
            engineOperations.resetStartupState()
            try {
                startupStage("assets") { DataManager.sync() }
                startupStage("config") { config.load() }
                startupStage("engine-selection") { engineOperations.configureSelectedEngine() }
                startupStage("native") {
                    Native.engineLogSink = DirectRimeEngineLog::persist
                    engineOperations.startInitial()
                }
                started = true
                startupError = ""
                refreshSchemas()
                engineOperations.startupSucceeded()
            } catch (e: Exception) {
                engineOperations.startupFailed(e)
                startupError = e.message ?: "引擎启动失败"
                Timber.e(e, "Direct Rime startup failed")
                showUnavailable(startupError)
            }
        },
        onReady = {
            keyGate.running(started)
        },
        afterReady = {
            events.offer(listOf(FcitxEvent.ReadyEvent()))
            if (Build.VERSION.SDK_INT >= 34) engineScope.launch { SubtypeManager.syncWith(enabledIme()) }
        },
        onStopping = {
            invalidateInputSession()
            keyGate.stop()
            events.offer(listOf(FcitxEvent.RimeSettingsEvent(false)))
        },
        finalize = {
            statusHints.clear()
            try { if (started) Native.stop() }
            finally { started = false; configuredEvoFamily = false; snapshot = null }
        },
    )

    override fun start() = runtime.start()
    override fun requestStop() {
        val shutdown = runtime.stopAsync()
        engineScope.launch {
            try { shutdown.await() }
            catch (e: Exception) { Timber.e(e, "Direct Rime shutdown failed") }
        }
    }

    // Backup/restore callers need a completed close before touching Rime's files.
    override fun stop() { runBlocking { runtime.stopAsync().await() } }

    private val shared get() = File(DataManager.dataDir, "usr/share/rime-data")
    private inline fun <T> startupStage(name: String, crossinline block: () -> T): T {
        val start = SystemClock.elapsedRealtime()
        return try { trace("rime.direct.startup.$name") { block() } }
        finally { Logx.i(LogTag.RimeLifecycle, "startup phase=$name duration_ms=${SystemClock.elapsedRealtime() - start}") }
    }
    private suspend fun <T> onOwner(block: () -> T): T = withContext(owner) { block() }

    override suspend fun enqueueInputEventBarrier(): Long = coroutineScope {
        check(registry.currentState == FcitxLifecycle.State.READY) { "Input event barrier requires a running backend" }
        val request = currentCoroutineContext()
        // Wake capacity waiters on shutdown even if the Main collector has already detached.
        val stopping = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            registry.stateFlow.first { it != FcitxLifecycle.State.READY }
            request.cancel(CancellationException("Input event barrier backend stopped"))
        }
        try {
            // As with key admission, backpressure must suspend before entering onOwner.
            events.awaitCapacity()
            onOwner {
                request.ensureActive()
                check(registry.currentState == FcitxLifecycle.State.READY) { "Input event barrier backend stopped" }
                check(inputEventBarrierId < Long.MAX_VALUE) { "Input event barrier IDs exhausted" }
                val id = ++inputEventBarrierId
                events.offer(listOf(FcitxEvent.InputBarrierEvent(id).apply {
                    inputSession = this@DirectRimeBackend.inputSession
                }))
                id
            }
        } finally {
            stopping.cancel()
        }
    }
    private fun nativeTiming(values: LongArray = Native.operationTiming()): String =
        "core_us=${values[0] / 1000} read_commit_us=${values[1] / 1000} read_context_us=${values[2] / 1000} read_status_us=${values[3] / 1000} input_tabs_us=${values[4] / 1000} core_cpu_us=${if (values[5] < 0) -1 else values[5] / 1000} core_minflt=${values[6]} core_majflt=${values[7]} core_nvcsw=${values[8]} core_nivcsw=${values[9]} io_open_us=${values[10] / 1000} io_read_us=${values[11] / 1000} io_write_us=${values[12] / 1000} io_sync_us=${values[13] / 1000} io_stat_us=${values[14] / 1000} io_calls=${values[15]} input_priority=${interactivePriority.lastPriority}"
    private fun refreshSchemas() {
        schemas = Native.schemaEntries().toList().chunked(2).map { it[0] to it[1] }
        inputTypeOperations.restorePreferences(schemas.map { it.first })
    }
    /**
     * Password fields are a direct-input editor unless the user explicitly allows the input
     * method there (see [allowImeInPasswordFields]); learning, statistics and asset prewarm
     * stay excluded by [CapabilityFlag.PasswordOrSensitive] either way.
     */
    private fun allowImeInPasswordFields(): Boolean =
        AppPrefs.isInitialized() && AppPrefs.getInstance().keyboard.allowImeInPasswordFields.getValue()

    private fun passwordBlocksIme(): Boolean =
        flags.flags and CapabilityFlag.Password.flag != 0UL && !allowImeInPasswordFields()

    /**
     * Ordinary editors share one native Rime session by default; sensitive/direct-boot
     * boundaries still force a fresh isolated native session in the engine itself.
     * Tests and very early startup paths keep that production default before preferences
     * are initialized.
     */
    private fun useSingleRimeSession(): Boolean =
        !AppPrefs.isInitialized() || AppPrefs.getInstance().keyboard.useSingleRimeSession.getValue()

    private fun startInChineseMode(): Boolean =
        AppPrefs.isInitialized() && AppPrefs.getInstance().keyboard.startInChineseMode.getValue()

    private fun forwardsKeysDirectly(): Boolean = directBootMode ||
        flags.flags and CapabilityFlag.Disable.flag != 0UL || passwordBlocksIme()

    /**
     * A workspace with no schema at all never gets a Rime session, so Rime cannot answer a
     * single key. The package ships no schema and the first-run instructions promise that
     * skipping the import step still types English (see README), so forward keys to the editor
     * instead of binding a session that can only refuse them. Chinese, candidates and the
     * candidate menu stay unavailable, which is what "English only" means here.
     */
    private fun schemaAbsent(): Boolean = started && schemas.isEmpty()

    /** Whether this binding hands keys to the editor instead of feeding them to Rime. */
    private fun bypassesRime(): Boolean = forwardsKeysDirectly() || schemaAbsent()

    private fun bindingUsable(value: Snapshot): Boolean = value.ready ||
        // No Chinese schema is expected before first unlock, and a workspace with no schema
        // never creates a session at all. Direct input still needs the same generation/ticket/
        // maintenance fences, but does not need a native session.
        (value.gate == 2 && bypassesRime())

    private fun hasUsableBinding(generation: Long): Boolean =
        snapshot?.let { it.generation == generation && bindingUsable(it) } == true

    private fun begin(generation: Long) {
        if (!started || generation != inputSession) return
        revokeSpatialLearning()
        hostContext = null
        val request = binding?.takeIf { it.generation == generation }
        if (request?.needsRime == false) { clearBinding(generation); return }
        if (request == null) prepareInputSession(generation, program, flags, true)
        val target = binding?.takeIf { it.generation == generation } ?: return
        program = target.program
        flags = target.flags
        val startedAt = SystemClock.elapsedRealtime()
        val noLearning = directBootMode || flags.flags and CapabilityFlag.PasswordOrSensitive.flag != 0UL
        // Native binding restores Rime's schema/options and can do synchronous I/O.
        // Keep it and the first status read at interactive priority, including failure paths.
        val details = interactivePriority.run {
            val before = Native.sessionStats()
            val beginAt = SystemClock.elapsedRealtimeNanos()
            val result = Native.beginInput(
                generation, program, noLearning, useSingleRimeSession(), startInChineseMode()
            )
            val beginDone = SystemClock.elapsedRealtimeNanos()
            val beginTiming = if (BuildConfig.INPUT_DIAGNOSTICS) Native.operationTiming() else null
            // Rime already applies saved options, schema resets and its schema-selection
            // policy. Replaying an earlier editor's snapshot would override that result.
            if (result.ready) appliedNoLearning = noLearning
            syncPredictionLearning(result)
            val publishAt = SystemClock.elapsedRealtimeNanos()
            publish(result)
            bindingKeys = 0
            bindingSelections = 0
            val usable = bindingUsable(result)
            keyGate.resolve(generation, usable)
            val publishDone = SystemClock.elapsedRealtimeNanos()
            val after = Native.sessionStats()
            // A few clocks/counters per binding remain enabled in ordinary builds. Per-key
            // CPU/fault/I/O instrumentation is still restricted to INPUT_DIAGNOSTICS builds.
            "ready=${result.ready} usable=$usable direct=${forwardsKeysDirectly()} no_schema=${schemaAbsent()} no_learning=$noLearning" +
                " created=${after[0] - before[0]} reused=${after[1] - before[1]}" +
                " native_begin_us=${(beginDone - beginAt) / 1000}" +
                " publish_us=${(publishDone - publishAt) / 1000}" +
                if (beginTiming != null) " ${nativeTiming(beginTiming)}" else ""
        }
        Logx.i(LogTag.RimeLifecycle, "bind generation=$generation duration_ms=${SystemClock.elapsedRealtime() - startedAt} $details")
    }
    override suspend fun startInputSession(generation: Long, program: String) = onOwner {
        if (generation != inputSession) return@onOwner
        if (binding?.generation != generation) prepareInputSession(generation, program, flags, true)
        if (hasUsableBinding(generation) && binding?.needsRime == true) {
            keyGate.resolve(generation, true)
            return@onOwner
        }
        forwardedKeys.clear()
        begin(generation)
    }

    override suspend fun setHostContext(snapshot: HostContextSnapshot?) = onOwner {
        val current = this.snapshot
        val permission = current?.let {
            HostContextPermission(it.generation, it.hostContextPolicyRevision, it.hostContextAllowed)
        }
        when {
            snapshot == null -> { hostContext = null; activePersonalOrderMap = null }
            snapshot.clearing -> {
                val existing = hostContext
                if (existing != null && existing.inputSession == snapshot.inputSession &&
                    existing.composition <= snapshot.composition
                ) { hostContext = null; activePersonalOrderMap = null }
            }
            else -> {
                hostContext = snapshot.takeIf {
                    permission?.allowed == true &&
                        permission.inputSession == inputSession &&
                        it.inputSession == inputSession &&
                        it.permissionRevision == permission.policyRevision
                }
                if (hostContext == null) { activePersonalOrderMap = null }
            }
        }
    }

    private fun clearBinding(generation: Long) {
        revokeSpatialLearning()
        correctionJob?.cancel()
        assetPrewarmer.invalidate()
        hostContext = null
        activePersonalOrderMap = null
        snapshot?.let { if (started) Native.end(it.generation) }
        snapshot = null
        appliedNoLearning = null
        forwardedKeys.clear()
        statusHints.clear()
        val batch = publicationState.clearBinding(generation)
        keyGate.resolve(generation, false)
        events.offer(batch)
        Logx.i(LogTag.RimeLifecycle, "binding_inactive generation=$generation native_create=false")
    }
    private fun act(action: Int, index: Int = 0, value: String = "", forceCandidates: Boolean = false): Snapshot? {
        if (action != 19) spatialLearning.clearTransient()
        if (action != 19) {
            correctionJob?.cancel()
            publicationState.clearCorrectionTransition()
        }
        val previous = snapshot ?: return null
        if (!started || maintenance || previous.generation != inputSession) return null
        syncPredictionLearning(previous)
        val before = CandidateActionContext(previous.generation, publicationState.candidateVersion)
        return interactivePriority.run {
            Native.action(previous.generation, previous.revision, action, index, value).also {
                publish(it, forceCandidates = forceCandidates)
                if (action == 19 && it.ready && it.generation == inputSession)
                    publicationState.recordCorrectionTransition(before, it.generation)
            }
        }
    }

    private fun actScored(payload: String): Snapshot? {
        val previous = snapshot ?: return null
        if (!started || maintenance || previous.generation != inputSession) return null
        syncPredictionLearning(previous)
        val before = CandidateActionContext(previous.generation, publicationState.candidateVersion)
        return interactivePriority.run {
            Native.scoredCorrection(previous.generation, previous.revision, payload).also {
                logScoredLmQuery()
                publish(it, forceCandidates = false)
                if (it.ready && it.generation == inputSession)
                    publicationState.recordCorrectionTransition(before, it.generation)
            }
        }
    }

    private fun publish(
        value: Snapshot,
        release: Boolean = false,
        forceCandidates: Boolean = false,
        includeCommit: Boolean = true,
    ) {
        if (value.generation != inputSession || value.gate == 3) return
        val previous = snapshot
        val previousPermission = previous?.let {
            HostContextPermission(it.generation, it.hostContextPolicyRevision, it.hostContextAllowed)
        }
        snapshot = value
        syncSpatialLearning(value)
        val currentPermission = HostContextPermission(
            value.generation, value.hostContextPolicyRevision, value.hostContextAllowed,
        )
        if (previousPermission != currentPermission) { hostContext = null; activePersonalOrderMap = null }
        if (!value.hostContextAllowed) { hostContext = null; activePersonalOrderMap = null }
        // Deliberately not bypassesRime(): an editor with no schema types through the editor but
        // still needs the panel to explain why Chinese and candidates are missing.
        val directInput = forwardsKeysDirectly()
        // Keep the new revision for subsequent selection, but avoid repacking unchanged UI arrays.
        // A handled release can invalidate lazy candidate tails even if the visible page is equal.
        // The native presentation may be identical for two different command prefixes.
        val symbolMode = t9SymbolMode(value)
        if (release && value.isUnchangedRelease(previous) && symbolMode == inputPanelCached.wanxiangSymbolMode) return
        val newSession = publicationState.isNewSession(value.generation)
        val modeChanged = !newSession && previous?.ready == true && value.ready &&
            (previous.schema != value.schema || previous.ascii != value.ascii)
        if (modeChanged && !directInput) {
            statusHints.show(value.generation, if (previous!!.schema != value.schema) value.schemaName.ifEmpty { value.schema } else
                context.getString(if (value.ascii) R.string.direct_rime_ascii_mode else R.string.direct_rime_chinese_mode))
        } else if (newSession || !value.ready || value.preedit.isNotEmpty() || value.commit.isNotEmpty()) {
            statusHints.clear()
        }
        val optionsChanged = value.ready && value.optionsRevision != optionsRevision
        if (value.ready) {
            if (optionsChanged) {
                optionRows = Native.options().toList().chunked(4)
                optionsRevision = value.optionsRevision
            }
        }
        val client = DirectRimePresentation.clientPreedit(value, config.preeditMode)
        val panel = DirectRimePresentation.inputPanel(
            value,
            config.preeditMode,
            directInput,
            bindingUsable(value),
            statusHints.text,
            startupError,
            statusHints.id,
            wanxiangSymbolMode = symbolMode,
            correctionRawInput = if (value.ready && !directInput && appliedNoLearning != true &&
                value.comments.any { it.startsWith("纠错 · ") })
                Native.rawInput(value.generation, value.revision)?.text else null,
        )
        val personalOrder = if (directInput) null else computeActivePersonalOrder(value, value.candidates)
        val batch = publicationState.buildBatch(
            value, previous, client, panel, entry(value), pagingMode, optionsChanged,
            forceCandidates, includeCommit, candidatePermutation = personalOrder,
        )
        // Bind to candidateVersion (not snapshot revision), because unhandled key-up
        // releases advance revision without changing the displayed candidates.
        activePersonalOrderMap = personalOrder?.let {
            ActivePersonalOrderMap(value.generation, publicationState.candidateVersion, value.page, value.schema, it)
        }
        if (includeCommit && value.commit.isNotEmpty() && predictionLearningEnabled()) {
            val token = Native.predictionLearningEvent(value.generation)
            batch.filterIsInstance<FcitxEvent.CommitStringEvent>().forEach { it.predictionLearningToken = token }
        }
        if (batch.isNotEmpty()) events.offer(batch)
        if (previous == null || previous.ready != value.ready || previous.schema != value.schema || previous.ascii != value.ascii) {
            assetPrewarmer.invalidate()
            requestAssetPrewarm()
        }
    }

    private fun requestAssetPrewarm() {
        if (directBootMode) return
        assetPrewarmer.request {
            val value = snapshot
            if (!started || maintenance || value?.ready != true || value.generation != inputSession ||
                value.ascii || value.preedit.isNotEmpty() || forwardsKeysDirectly() ||
                flags.flags and CapabilityFlag.PasswordOrSensitive.flag != 0UL) null
            else DirectRimeAssetPrewarmer.Assets(config.user, shared, Native.prewarmAssets())
        }
    }

    private fun buildStatusActions(value: Snapshot, rows: List<List<String>> = optionRows): Array<Action> = DirectRimeStatusMenu.build(
        DirectRimeStatusMenu.State(value.schema, value.schemaName, value.ascii),
        schemas,
        rows,
        DirectRimeStatusMenu.Labels(
            context.getString(R.string.direct_rime_ascii_mode),
            context.getString(R.string.direct_rime_chinese_mode),
            context.getString(R.string.direct_rime_ime_name),
        ),
    )

    override suspend fun statusHintPresented(hintId: Long, frameUptimeMillis: Long) {
        onOwner { statusHints.presented(hintId, frameUptimeMillis) }
    }
    private fun entry(value: Snapshot?): InputMethodEntry {
        val ascii = value?.ascii == true || bypassesRime()
        return inputMethodEntryCache.get(ascii, value?.schema.orEmpty(), value?.schemaName.orEmpty(),
            context.getString(R.string.direct_rime_ime_name))
    }
    private fun showUnavailable(message: String) {
        events.offer(publicationState.showUnavailable(message, inputSession))
    }

    override suspend fun sendKey(sym: Int, states: UInt, code: Int, up: Boolean, timestamp: Int) {
        assetPrewarmer.inputStarted()
        val expected = inputSession
        val diagnosticTask = if (BuildConfig.INPUT_DIAGNOSTICS)
            currentCoroutineContext()[InputDiagnostics.ServiceTask] else null
        if (maintenance) return
        val queuedAt = if (BuildConfig.INPUT_DIAGNOSTICS) SystemClock.elapsedRealtimeNanos() else 0L
        events.awaitCapacity()
        val admittedAt = if (BuildConfig.INPUT_DIAGNOSTICS) SystemClock.elapsedRealtimeNanos() else 0L
        onOwner {
            if (expected != inputSession || maintenance || !started) return@onOwner
            // Stop obsolete spelling work before a new composition is published.
            if (!up) correctionJob?.cancel()
            val ownerAt = if (BuildConfig.INPUT_DIAGNOSTICS) SystemClock.elapsedRealtimeNanos() else 0L
            val bypass = bypassesRime()
            if (!up) statusHints.clear()
            val previous = snapshot
            if (!up) publicationState.clearCorrectionTransition()
            val enter = sym == 0xff0d || sym == 0xff8d || sym == 0xff0a
            val selectionKey = sym == 32 || sym == 0xff80 || sym in 48..57 || sym in 0xffb0..0xffb9
            // Match engine.cpp rimeMask bits (Shift|CapsLock|Ctrl|Alt|Super); ignore NumLock/Virtual.
            val rimeSignificantModifiers = (1U shl 0) or (1U shl 1) or (1U shl 2) or (1U shl 3) or (1U shl 6)
            val noModifierStates = (states and rimeSignificantModifiers) == 0U
            syncSpatialLearning(previous)
            val touchPermit = spatialPermit.value
            val observeTouch = !bypass && touchPermit.allowed && previous?.ready == true &&
                spatialLearning.needsObservation(sym, up)
            val prepareCleanCommit = !up && !bypass && touchPermit.allowed && previous?.ready == true &&
                noModifierStates && spatialLearning.hasCleanComposition(touchPermit)
            val rawBefore = if (!up && noModifierStates && previous != null &&
                (prepareCleanCommit || (observeTouch && (sym in 'a'.code..'z'.code || sym == 0xff08))))
                Native.rawInput(previous.generation, previous.revision) else null
            val personalOrderTargetNative = if (!up && !bypass && noModifierStates && previous != null) {
                val map = activePersonalOrderMap
                if (map != null && expected == map.generation &&
                    publicationState.candidateVersion == map.candidateVersion &&
                    previous.page == map.page && !previous.ascii && previous.schema == map.schema
                ) {
                    val displayIdx = when (sym) {
                        32, 0xff80 -> previous.highlighted.coerceAtLeast(0)
                        in '1'.code..'5'.code -> sym - '1'.code
                        in 0xffb1..0xffb5 -> sym - 0xffb1
                        else -> -1
                    }
                    if (displayIdx in map.nativeIndices.indices) map.nativeIndices[displayIdx] else null
                } else null
            } else null
            val usage = if (up || bypass || (!enter && !selectionKey)) null else if (enter)
                candidateUsageObservation("enter") { Native.candidateUsageEnter(it.generation, it.revision, states.toInt()) }
            else if (personalOrderTargetNative != null)
                candidateUsageObservation(if (sym == 32 || sym == 0xff80) "space" else "number_key") {
                    Native.candidateUsage(it.generation, it.revision, personalOrderTargetNative, pageLocal = false)
                }
            else candidateUsageObservation(if (sym == 32 || sym == 0xff80) "space" else "number_key") {
                Native.candidateUsageKey(it.generation, it.revision, sym, states.toInt())
            }
            if (!bypass) syncPredictionLearning(previous)
            val result = if (bypass) null else interactivePriority.run {
                if (personalOrderTargetNative != null)
                    Native.action(expected, previous!!.revision, 11, personalOrderTargetNative, "")
                else Native.key(expected, sym, states.toInt(), up)
            }
            recordCandidateUsage(usage, result)
            val nativeAt = if (BuildConfig.INPUT_DIAGNOSTICS) SystemClock.elapsedRealtimeNanos() else 0L
            if (result != null) {
                if (!up) scheduleCorrection(result)
                publish(result, release = up)
            }
            if (observeTouch && result?.ready == true && result.generation == expected &&
                result.gate != 3 && spatialPermit.value == touchPermit && result.commit.isEmpty()) {
                val rawAfter = if (!up && rawBefore != null && result.handled) Native.rawInput(result.generation, result.revision) else null
                spatialLearning.observeKey(sym, up, noModifierStates, result.handled,
                    rawBefore?.text, rawAfter?.text, rawBefore?.caretBytes ?: -1, rawAfter?.caretBytes ?: -1,
                    SystemClock.uptimeMillis(), touchPermit)
            } else if (!up) {
                val cleanCommit = result?.ready == true && result.generation == expected &&
                    result.gate != 3 && result.commit.isNotEmpty() && !bypass &&
                    touchPermit.allowed && spatialPermit.value == touchPermit && rawBefore != null &&
                    rawBefore.caretBytes == rawBefore.text.length &&
                    previous?.comments?.none { it.startsWith("纠错 · ") } == true &&
                    result.comments.none { it.startsWith("纠错 · ") }
                if (cleanCommit) spatialLearning.observeCleanCommit(rawBefore.text, touchPermit)
                else spatialLearning.clearTransient()
            }
            if (!up && result?.ready == true) {
                bindingKeys++
                if (BuildConfig.INPUT_DIAGNOSTICS && (bindingKeys <= 3 || nativeAt - queuedAt >= 100_000_000L))
                    Logx.i(LogTag.RimeInputTiming, "key generation=$expected ordinal=$bindingKeys service_task=${diagnosticTask?.id ?: 0} service_category=${diagnosticTask?.category ?: "none"} admission_wait_us=${(admittedAt - queuedAt) / 1000} owner_wait_us=${(ownerAt - admittedAt) / 1000} native_us=${(nativeAt - ownerAt) / 1000} publish_us=${(SystemClock.elapsedRealtimeNanos() - nativeAt) / 1000} ${nativeTiming()}")
            }
            val keyStates = KeyStates(states)
            // A virtual tap can overlap a physical press of the same key.
            val keyId = ForwardedKey(sym, code, keyStates.virtual)
            val forward = if (up) forwardedKeys.remove(keyId) else
                (bypass || (result?.ready == true && !result.handled)).also { if (it) forwardedKeys.add(keyId) }
            if (forward) {
                // Preserve hardware down/up pairing and the frontend's virtual key fallback.
                val unicode = KeySym(sym).editorUnicode
                val event = FcitxEvent.KeyEvent(FcitxEvent.KeyEvent.Data(KeySym(sym), keyStates, unicode, up, timestamp))
                event.inputSession = expected
                events.offer(listOf(event))
            }
        }
    }
    private fun correctionAllowed(value: Snapshot): Boolean =
        !directBootMode && started && !maintenance && value.ready && !value.ascii &&
            value.generation == inputSession && !bypassesRime() && appliedNoLearning != true &&
            flags.flags and CapabilityFlag.PasswordOrSensitive.flag == 0UL &&
            value.strokeSequence.isEmpty() && value.page == 0 && value.highlighted <= 0 &&
            value.preedit.isNotEmpty() && PinyinCorrection.supports(value.schema) &&
            AppPrefs.isInitialized() && AppPrefs.getInstance().keyboard.autoCorrection.getValue()

    /** Start for every edit, without an idle timer. Only pure spelling work leaves the owner. */
    private fun scheduleCorrection(current: Snapshot) {
        correctionJob?.cancel()
        if (!correctionAllowed(current)) return
        val generation = inputSession
        correctionJob = engineScope.launch {
            try {
                val latest = snapshot ?: return@launch
                if (generation != inputSession || !correctionAllowed(latest)) return@launch
                val raw = Native.rawInput(latest.generation, latest.revision)
                if (raw == null || raw.caretBytes != raw.text.length) {
                    // ASCII codes only; middle edits stay manual.
                    return@launch
                }
                val modelActive = try {
                    Native.contextualModelActive(latest.schema)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    false
                }
                val diagonalSlope = if (modelActive) PinyinCorrection.MODEL_DIAGONAL_SLOPE
                    else PinyinCorrection.DEFAULT_DIAGONAL_SLOPE
                val touchPermit = spatialPermit.value
                val tapResiduals = if (touchPermit.allowed)
                    spatialLearning.currentBaselineResiduals(raw.text, touchPermit) else null
                val lince = latest.schema == "lince"
                val variants = if (lince) correctionSearch.rankedVariants(
                    raw.text, latest.schema, correctionLayout, '\'' in raw.text, tapResiduals,
                    diagonalSlope,
                    maxEdits = CorrectionVariantPolicy.RELAXED_MAX_EDITS,
                    maxFullVariants = CorrectionVariantPolicy.RELAXED_MAX_FULL_VARIANTS,
                    priorInDp = true,
                    priorWeight = CorrectionVariantPolicy.PRIOR_WEIGHT,
                ) else correctionSearch.rankedVariants(
                    raw.text, latest.schema, correctionLayout, '\'' in raw.text, tapResiduals,
                    diagonalSlope,
                )
                // Search resumes cancellably on the same native owner. Releases may
                // advance revision; revalidate the live input instead of using the old one.
                val live = snapshot ?: return@launch
                if (variants.isEmpty() || generation != inputSession || !correctionAllowed(live) ||
                    live.schema != latest.schema) return@launch
                val liveRaw = Native.rawInput(live.generation, live.revision) ?: return@launch
                if (liveRaw.text != raw.text || liveRaw.caretBytes != raw.caretBytes) return@launch
                val relaxed = CorrectionVariantPolicy.shouldRelax(
                    modelActive, latest.schema, raw.text,
                    PinyinCorrection.isFullySegmentable(raw.text),
                )
                val payload = CorrectionVariantPolicy.formatPayload(latest.schema, variants, relaxed)
                if (payload.isEmpty()) return@launch
                if (AppPrefs.isInitialized() &&
                    AppPrefs.getInstance().internal.scoredLatticeEnabled.getValue() &&
                    ScoredCorrection.eligible(latest.schema, raw.text) && Native.supportsScoredCorrection()) {
                    val keys = PinyinCorrection.keyCandidates(
                        raw.text, correctionLayout, tapResiduals, diagonalSlope)
                    val scored = ScoredCorrection.formatPayload(raw.text, keys, payload, modelActive)
                    if (scored != null) {
                        actScored(scored)
                        return@launch
                    }
                }
                act(19, value = payload)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.w("Automatic correction lookup unavailable: %s", error.javaClass.simpleName)
            }
        }
    }
    override suspend fun sendKey(c: Char, states: UInt, code: Int, up: Boolean, timestamp: Int) =
        sendKey(KeyCodec.fromUnicode(c.code), states, code, up, timestamp)
    override suspend fun sendKey(key: String, states: UInt, code: Int, up: Boolean, timestamp: Int) {
        val parsed = Key.parse(key)
        sendKey(parsed.sym, states or parsed.states.toUInt(), code, up, timestamp)
    }
    override suspend fun sendKey(sym: KeySym, states: KeyStates, code: Int, up: Boolean, timestamp: Int) = sendKey(sym.sym, states.states, code, up, timestamp)
    private suspend fun performAction(
        action: Int,
        index: Int,
        candidateContext: CandidateActionContext? = null,
        tabContext: CandidateTabActionContext? = null,
        /** Resolved on the owner only after the target was revalidated; null rejects the action. */
        value: (() -> String?)? = null,
    ): Snapshot? {
        val expected = snapshot ?: return null
        val selection = candidateContext != null && (action == 1 || action == 11)
        val diagnosticTask = if (BuildConfig.INPUT_DIAGNOSTICS)
            currentCoroutineContext()[InputDiagnostics.ServiceTask] else null
        if (!interactionTargets.admitsAction(expected, if (selection) null else candidateContext, tabContext)) return null
        val queuedAt = if (BuildConfig.INPUT_DIAGNOSTICS) SystemClock.elapsedRealtimeNanos() else 0L
        events.awaitCapacity()
        val admittedAt = if (BuildConfig.INPUT_DIAGNOSTICS) SystemClock.elapsedRealtimeNanos() else 0L
        return onOwner {
            // Correction may finish while this click is waiting for the owner. Resolve the
            // transition here, together with the live snapshot and both version checks.
            val restoreOriginalMenu = selection &&
                publicationState.isBeforeCorrection(candidateContext!!, inputSession)
            val actionExpected = if (restoreOriginalMenu) snapshot ?: return@onOwner null else expected
            val validationContext = if (restoreOriginalMenu) candidateActionContext else candidateContext
            if (expected.generation != inputSession ||
                !interactionTargets.actionStillCurrent(actionExpected, validationContext, tabContext)) {
                if (action == 1 || action == 11)
                    Logx.i(LogTag.RimeInputTiming, "select_rejected generation=${expected.generation} service_task=${diagnosticTask?.id ?: 0} reason=stale_snapshot")
                null
            } else {
                val argument = if (value == null) "" else value() ?: return@onOwner null
                val ownerAt = if (BuildConfig.INPUT_DIAGNOSTICS) SystemClock.elapsedRealtimeNanos() else 0L
                if (restoreOriginalMenu) {
                    // The user tapped the menu displayed before correction arrived. Remove
                    // only its overlay on this owner, then select the original native index.
                    // Do not publish the intermediate menu or weaken normal stale-target checks.
                    correctionJob?.cancel()
                    val cleared = Native.action(actionExpected.generation, actionExpected.revision, 20, 0, "")
                    if (!cleared.ready || cleared.generation != inputSession) {
                        publicationState.clearCorrectionTransition()
                        publish(cleared)
                        return@onOwner null
                    }
                    snapshot = cleared
                }
                val usage = if (action != 1 && action != 11) null else candidateUsageObservation("candidate") {
                    Native.candidateUsage(it.generation, it.revision, index, action == 1)
                }
                val result = act(action, index, argument)
                recordCandidateUsage(usage, result)
                if (action == 1 || action == 11) {
                    bindingSelections++
                    if (BuildConfig.INPUT_DIAGNOSTICS && (bindingSelections <= 2 || SystemClock.elapsedRealtimeNanos() - ownerAt >= 100_000_000L))
                        Logx.i(LogTag.RimeInputTiming, "select generation=${expected.generation} ordinal=$bindingSelections service_task=${diagnosticTask?.id ?: 0} service_category=${diagnosticTask?.category ?: "none"} admission_wait_us=${(admittedAt - queuedAt) / 1000} owner_wait_us=${(ownerAt - admittedAt) / 1000} native_publish_us=${(SystemClock.elapsedRealtimeNanos() - ownerAt) / 1000} ${nativeTiming()}")
                }
                result
            }
        }
    }
    private data class PendingCapture(
        val chosen: String,
        val usage: CorrectionUsageRecorder.Observation?,
        val shortSession: ShortSessionCaptureRecorder.Observation?,
        val personalContext: String?,
        /** One-based position in the menu the user actually saw, after any personal ordering. */
        val personalDisplayedRank: Int?,
        val personalCompetingTop1: String?,
    )

    private fun isCaptureForbidden(): Boolean =
        directBootMode || internalPanelActive || appliedNoLearning != false || bypassesRime() || maintenance ||
            flags.flags and CapabilityFlag.PasswordOrSensitive.flag != 0UL

    private fun candidateUsageObservation(
        method: String, read: (Snapshot) -> Array<String>,
    ): PendingCapture? {
        if (isCaptureForbidden()) return null
        val current = snapshot ?: return null
        if (!current.ready || current.ascii || current.generation != inputSession || !PinyinCorrection.supports(current.schema)) return null
        val usageState = correctionUsage.consent.value
        val shortToken = shortSessionCapture.activeTokenOrNull()
        val personalCtx = if (personalContextPreferenceEnabled() && current.schema == "lince" &&
            current.comments.none { it.startsWith("纠错 · ") }) {
            activeHostContextFor(current)?.text
        } else null
        if (!usageState.enabled && shortToken == null && personalCtx == null) return null
        // Optional diagnostics must not prevent an input operation or log its contents on failure.
        return try {
            val data = read(current)
            if (data.size != 8 || data[0].length !in 1..64 ||
                data[0].any { it !in 'a'..'z' && it != '\'' && it != ';' } ||
                data[1].isEmpty() || data[1].length > 128 ||
                data[2].length > 128 || data[5].length > 128 || data[6].length > 512 || data[7].length > 512) null
            else {
                val corrected = data[2]
                val offered = data[4] == "1"
                val rank = data[3].toIntOrNull() ?: return null
                val usage = if (!usageState.enabled) null else {
                    CorrectionUsageRecorder.Observation(usageState.token, current.schema, data[0], data[1], corrected,
                        rank, method,
                        AppPrefs.isInitialized() && AppPrefs.getInstance().keyboard.autoCorrection.getValue(),
                        correctionOffered = offered,
                        topCorrectionPinyin = data[5], topCorrectionText = data[6], originalTopText = data[7],
                        exactRawMatch = data[1].equals(data[0], ignoreCase = true),
                        firstCorrectionPosition = if (current.page == 0) {
                            current.comments.indexOfFirst { it.startsWith("纠错 · ") }
                        } else -1)
                }
                val shortSession = shortToken?.let { token ->
                    ShortSessionCaptureRecorder.Observation(
                        token = token,
                        schema = current.schema,
                        rawPinyin = data[0],
                        chosenText = data[1],
                        selectionMethod = method,
                        candidateIndex = rank,
                    )
                }
                val personalRank = if (personalCtx == null || rank < 0) null
                    else displayedPersonalRank(current, rank)
                val competitor = if (personalRank != null && personalRank >= 2)
                    displayedPersonalTop1(current) else null
                PendingCapture(data[1], usage, shortSession, personalCtx, personalRank, competitor)
            }
        } catch (_: Exception) { null }
    }

    private fun recordCandidateUsage(pending: PendingCapture?, result: Snapshot?) {
        // Count only a matching Rime commit delivered to this editor. A non-empty preedit is a
        // valid partial segment commit; stale targets, failed recomposition and releases fail the
        // exact text check and are discarded. Enter is separately marked by its observation.
        if (pending == null || isCaptureForbidden() || result?.ready != true ||
            result.generation != inputSession || result.commit != pending.chosen || result.commit.isEmpty()) return
        pending.usage?.let {
            correctionUsage.offer(it.copy(commitScope = if (result.preedit.isEmpty()) "whole" else "partial"))
        }
        pending.shortSession?.let {
            shortSessionCapture.offer(it)
        }
        pending.personalContext?.let { ctx ->
            if (result.preedit.isEmpty() && personalContextPreferenceEnabled() && pending.personalDisplayedRank != null) {
                personalContextPrefs.recordSelection(
                    context = ctx,
                    candidate = result.commit,
                    displayedRank = pending.personalDisplayedRank,
                    competingTop1 = pending.personalCompetingTop1,
                )
            }
        }
    }

    private fun currentPersonalOrder(value: Snapshot): ActivePersonalOrderMap? = activePersonalOrderMap?.takeIf {
        it.generation == value.generation && it.candidateVersion == publicationState.candidateVersion &&
            it.page == value.page && it.schema == value.schema && !value.ascii
    }

    private fun displayedPersonalRank(value: Snapshot, nativeRank: Int): Int {
        val order = currentPersonalOrder(value)?.nativeIndices
        val displayIndex = order?.indexOf(nativeRank)?.takeIf { it >= 0 } ?: nativeRank
        return displayIndex + 1
    }

    private fun displayedPersonalTop1(value: Snapshot): String? {
        val nativeIndex = currentPersonalOrder(value)?.nativeIndices?.firstOrNull() ?: 0
        return value.candidates.getOrNull(nativeIndex)
    }

    override suspend fun select(idx: Int): Boolean {
        if (idx < 0) return false
        val map = activePersonalOrderMap
        val current = snapshot
        if (map != null && current != null && current.generation == map.generation &&
            publicationState.candidateVersion == map.candidateVersion && current.page == map.page &&
            !current.ascii && current.schema == map.schema && idx in map.nativeIndices.indices
        ) {
            return performAction(11, map.nativeIndices[idx])?.ready == true
        }
        return performAction(if (pagingMode == 0) 11 else 1, idx)?.ready == true
    }
    override suspend fun selectGlobal(idx: Int) = idx >= 0 && performAction(11, idx)?.ready == true
    override suspend fun selectCandidateIfCurrent(idx: Int, global: Boolean, expected: CandidateActionContext) =
        idx >= 0 && performAction(if (global) 11 else 1, idx, expected)?.ready == true
    // Confined to the Rime owner. Do not retain the raw input or send it to the UI.
    private var trackingT9Symbols = false

    // The panel and a symbol tap are independent consumers of the same private input.
    private fun canReadT9Input(value: Snapshot): Boolean =
        started && !maintenance && value.generation == inputSession && value.ready &&
            !value.ascii && !bypassesRime() && appliedNoLearning != true &&
            flags.flags and CapabilityFlag.PasswordOrSensitive.flag == 0UL &&
            (DirectRimeCandidateSequence.isWanxiangSchema(value.schema) || value.schema == "lince_9")

    private fun t9SymbolMode(value: Snapshot): Boolean {
        if (!trackingT9Symbols || (value.preedit.isEmpty() && value.tabs.isEmpty()) ||
            !canReadT9Input(value)) return false
        return DirectRimePresentation.isSymbolCommand(Native.rawInput(value.generation, value.revision)?.text)
    }

    override suspend fun setT9SymbolTracking(enabled: Boolean) {
        onOwner {
            if (trackingT9Symbols == enabled) return@onOwner
            trackingT9Symbols = enabled
            // Re-evaluate an existing composition on layout switches. Never republish commits.
            val value = snapshot ?: return@onOwner
            if (value.generation != inputSession || publicationState.isNewSession(value.generation)) return@onOwner
            val batch = publicationState.updateT9SymbolMode(value.generation, t9SymbolMode(value))
            if (batch.isNotEmpty()) events.offer(batch)
        }
    }

    override suspend fun isCalculatorInput(): Boolean = onOwner {
        val value = snapshot ?: return@onOwner false
        if (!canReadT9Input(value)) return@onOwner false
        // Wanxiang matches ^V.*$ on raw input; its displayed preedit may be reformatted.
        Native.rawInput(value.generation, value.revision)?.text?.startsWith('V') == true
    }

    override suspend fun isEmpty() = onOwner { snapshot?.preedit.isNullOrEmpty() }
    override suspend fun reset() { onOwner { act(0) } }
    override suspend fun dismissSuggestions(expected: CandidateActionContext) = onOwner {
        val current = snapshot ?: return@onOwner false
        if (!acceptsInput || !started || maintenance || !current.ready || current.ascii || bypassesRime() ||
            current.generation != inputSession || candidateActionContext != expected || current.preedit.isNotEmpty() ||
            current.strokeSequence.isNotEmpty() || current.candidates.isEmpty()) return@onOwner false
        act(0)?.ready == true
    }

    override suspend fun movePanelCursor(position: Int, panel: FcitxEvent.InputPanelEvent.Data) = onOwner {
        val current = snapshot ?: return@onOwner false
        if (!acceptsInput || !started || maintenance || !current.ready || current.ascii || bypassesRime() ||
            directBootMode || appliedNoLearning == true || flags.flags and CapabilityFlag.PasswordOrSensitive.flag != 0UL ||
            config.preeditMode != "No" || current.generation != inputSession || inputPanelCached != panel ||
            panel.stroke.context.inputSession != current.generation || panel.stroke.sequence.isNotEmpty() ||
            panel.auxUp.isNotEmpty() || panel.preedit.isEmpty() || panel.preedit.toString() != current.preedit) return@onOwner false
        val raw = Native.rawInput(current.generation, current.revision) ?: return@onOwner false
        val target = preeditCursorToRawBytes(current.preedit, current.cursorUtf16, raw.text, raw.caretBytes, position)
            ?: return@onOwner false
        target == raw.caretBytes || act(9, target)?.ready == true
    }
    override suspend fun moveCursor(position: Int) { onOwner { interactionTargets.moveCursor(position, inputSession, null) } }
    override suspend fun moveCursorIfCurrent(position: Int, expectedSession: Long, expectedPreedit: String) =
        onOwner { interactionTargets.moveCursor(position, expectedSession, expectedPreedit) }
    override suspend fun getCandidates(offset: Int, limit: Int): Array<CandidateWord> {
        val expected = snapshot ?: return emptyArray()
        // Snapshot revisions also advance on unhandled key-up. Only cancel a
        // page when a candidate invalidation was actually published, otherwise
        // Paging would lose its load without receiving a replacement refresh.
        val expectedVersion = publicationState.candidateVersion
        val selectionContext = CandidateActionContext(expected.generation, expectedVersion)
        val count = limit.coerceIn(1, 256)
        if (offset < 0 || offset > Int.MAX_VALUE - count) return emptyArray()
        // Fast path for single-item or small page-0 reads when personal ordering is active:
        // reuse activePersonalOrderMap directly without an extra onOwner hop or Native.candidates call.
        val activeMap = activePersonalOrderMap
        if (activeMap != null && offset == 0 && count <= activeMap.nativeIndices.size &&
            expected.page == activeMap.page && expected.generation == activeMap.generation &&
            expectedVersion == activeMap.candidateVersion && !expected.ascii &&
            expected.schema == activeMap.schema
        ) {
            val perm = activeMap.nativeIndices
            val fastItems = onOwner {
                if (!interactionTargets.candidatePageStillCurrent(expected, expectedVersion)) return@onOwner null
                val out = ArrayList<CandidateWord>(count)
                val hide = DirectRimePresentation.hideCandidateComments(expected.schema)
                for (displayIdx in 0 until count) {
                    val nativeIdx = perm[displayIdx]
                    val raw = Native.candidates(expected.generation, nativeIdx, 1)
                    if (raw.size >= 2) {
                        out.add(CandidateWord("", raw[0], raw[1], hideComment = hide).apply {
                            selectionTarget = CandidateSelectionTarget(selectionContext, nativeIdx, global = true)
                        })
                    }
                }
                out.toTypedArray()
            }
            if (fastItems != null) return fastItems
        }
        val page = readCandidatePage(offset, count, batchSize = 24) { start, size ->
            onOwner {
                if (!interactionTargets.candidatePageStillCurrent(expected, expectedVersion)) return@onOwner null
                trace("rime.direct.candidate_batch") {
                    Native.candidates(expected.generation, start, size).toList().chunked(2)
                        .mapIndexed { index, word ->
                            CandidateWord(
                                "", word[0], word[1],
                                hideComment = DirectRimePresentation.hideCandidateComments(expected.schema),
                            ).apply {
                                selectionTarget = CandidateSelectionTarget(selectionContext, start + index, global = true)
                            }
                        }
                }
            }
        }
        // Reuse the activePersonalOrderMap already computed by publish() — zero extra onOwner hop,
        // zero extra Native.candidates JNI call, and zero work when no personal order is active.
        val map = activePersonalOrderMap
        if (map != null && offset < map.nativeIndices.size && expected.page == map.page &&
            expected.generation == map.generation && expectedVersion == map.candidateVersion &&
            !expected.ascii && expected.schema == map.schema && page.isNotEmpty()
        ) {
            val perm = map.nativeIndices
            if (offset == 0 && page.size >= perm.size) {
                val merged = page.toMutableList()
                for (displayIdx in perm.indices) merged[displayIdx] = page[perm[displayIdx]]
                return merged.toTypedArray()
            }
            val reorderedPrefix = onOwner {
                if (!interactionTargets.candidatePageStillCurrent(expected, expectedVersion)) return@onOwner null
                val raw = Native.candidates(expected.generation, 0, perm.size).toList().chunked(2)
                if (raw.size < perm.size) return@onOwner null
                perm.map { nativeIdx ->
                    val word = raw[nativeIdx]
                    CandidateWord(
                        "", word[0], word[1],
                        hideComment = DirectRimePresentation.hideCandidateComments(expected.schema),
                    ).apply {
                        selectionTarget = CandidateSelectionTarget(selectionContext, nativeIdx, global = true)
                    }
                }
            }
            if (reorderedPrefix != null) {
                val merged = page.toMutableList()
                for (i in merged.indices) {
                    val globalPos = offset + i
                    if (globalPos in reorderedPrefix.indices) merged[i] = reorderedPrefix[globalPos]
                }
                return merged.toTypedArray()
            }
        }
        return page.toTypedArray()
    }

    override suspend fun getCandidateActions(idx: Int): Array<CandidateAction> {
        val sequence = if (idx < 0) emptyList<CandidateAction>() else onOwner {
            DirectRimeCandidateSequence.actions(sequenceKeys(), configuredEvoFamily)
        }
        // EVO auto_delete already deletes this selected candidate's automatic learning.
        val forget = if (sequence.any { it.id == DirectRimeCandidateSequence.Operation.AutoDelete.id })
            emptyList() else listOf(DirectRimeCandidateSequence.forgetAction)
        return (forget + sequence).toTypedArray()
    }
    override suspend fun triggerCandidateAction(idx: Int, actionIdx: Int) { candidateAction(idx, actionIdx, false, null) }
    override suspend fun triggerGlobalCandidateAction(idx: Int, actionIdx: Int) { candidateAction(idx, actionIdx, true, null) }
    override suspend fun triggerCandidateActionIfCurrent(
        idx: Int, actionIdx: Int, global: Boolean, expected: CandidateActionContext
    ): Boolean = candidateAction(idx, actionIdx, global, expected)

    private suspend fun candidateAction(
        idx: Int, actionIdx: Int, global: Boolean, expected: CandidateActionContext?
    ): Boolean {
        if (actionIdx == DirectRimeCandidateSequence.FORGET_ID) {
            // The guarded entry point rejects a negative target before touching JNI; the legacy
            // entry points still reach native, where delete_candidate(_on_current_page) validates it.
            if (expected != null && idx < 0) return false
            return performAction(if (global) 12 else 5, idx, expected)?.ready == true
        }
        if (idx < 0) return false
        if (DirectRimeCandidateSequence.operation(actionIdx) == null) return false
        // The schema's key is read on the owner after admission, so a stale target never reaches JNI.
        return performAction(if (global) 15 else 14, idx, expected, value = {
            DirectRimeCandidateSequence.keyArgument(sequenceKeys(), actionIdx, configuredEvoFamily)
        })?.ready == true
    }

    /** Owner only. Native validates Wanxiang Lua or the configured EVO editor's declared bindings. */
    private fun sequenceKeys(): Array<String> {
        val value = snapshot
        if (!started || maintenance || value?.ready != true || value.generation != inputSession ||
            (!configuredEvoFamily && !DirectRimeCandidateSequence.isWanxiangSchema(value.schema))) return emptyArray()
        return try {
            DirectRimeCandidateSequence.resolveKeys(Native.sequenceKeys(configuredEvoFamily), configuredEvoFamily)
        } catch (e: Exception) {
            Timber.w(e, "Cannot read manual candidate ordering keys")
            emptyArray()
        }
    }

    override suspend fun activateSchemaActionIfCurrent(id: Int, expectedInputSession: Long): Boolean = onOwner {
        val index = DirectRimeStatusMenu.schemaIndex(id, schemas.size)
        if (inputSession != expectedInputSession || index == null) false
        else {
            demandSessionForAction()
            act(3, value = schemas[index].first)?.ready == true
        }
    }
    override suspend fun setCandidatePagingMode(mode: Int) { onOwner { pagingMode = mode; refreshPresentation(forceCandidates = true) } }
    private fun refreshPresentation(forceCandidates: Boolean = false) {
        // Read fresh output; never move raw input or replay a commit-bearing cached snapshot.
        act(13, forceCandidates = forceCandidates)
    }
    override suspend fun offsetCandidatePage(delta: Int) { onOwner { repeat(kotlin.math.abs(delta).coerceAtMost(100)) { act(2, delta) } } }
    override suspend fun triggerStrokeActionIfCurrent(target: StrokeActionTarget): Boolean {
        // Do not bind to snapshot.revision: rapid strokes must compose on the same root input.
        if (target.context.inputSession != inputSession || maintenance) return false
        events.awaitCapacity()
        return onOwner {
            val current = snapshot ?: return@onOwner false
            val state = DirectRimePresentation.strokeState(current, bindingUsable(current) && !bypassesRime())
            if (!StrokeActionGuard.accepts(target, state, inputSession,
                    started && !maintenance && current.ready, acceptsInput)) return@onOwner false
            assetPrewarmer.inputStarted()
            statusHints.clear()
            val result = when (target.operation) {
                StrokeOperation.UNDO -> act(17, 1)
                StrokeOperation.CLEAR -> act(17, 0)
                else -> act(16, value = target.operation.code)
            }
            result?.ready == true && result.handled
        }
    }

    override suspend fun triggerCandidateListTabAction(id: Int) { performAction(if (id == -1) 7 else 4, id) }
    override suspend fun triggerCandidateListTabActionIfCurrent(target: CandidateTabActionTarget): Boolean =
        target.id >= -1 &&
            performAction(if (target.id == -1) 7 else 4, target.id, tabContext = target.context)?.ready == true

    override suspend fun availableIme() = arrayOf(inputMethodEntryCached)
    override suspend fun enabledIme() = availableIme()
    override suspend fun setEnabledIme(array: Array<String>) { require(array.contentEquals(arrayOf("rime"))) }
    override suspend fun currentIme() = inputMethodEntryCached
    private fun demandSessionForAction() {
        if (binding?.generation == inputSession && binding?.needsRime == false && requireInputSession(inputSession))
            begin(inputSession)
    }
    override suspend fun toggleIme() { onOwner { demandSessionForAction(); act(6) } }
    override suspend fun activateIme(ime: String) {
        // Android can bind its manifest/default subtype before syncWith replaces it.
        // This edition has one IM; a stale keyboard-us subtype must not crash the service.
        if (ime != "rime") Timber.d("Ignoring an unavailable input method subtype")
    }
    override suspend fun enumerateIme(forward: Boolean) = toggleIme()
    override suspend fun activate(uid: Int, pkgName: String) { onOwner { activeUid = uid; program = pkgName } }
    override suspend fun deactivate(uid: Int) { onOwner { if (uid == activeUid) {
        synchronized(bindingLock) { binding = null }
        clearBinding(inputSession)
        activeUid = -1
    } } }
    override suspend fun focus(focus: Boolean) { onOwner {
        if (!focus) {
            val generation = inputSession
            synchronized(bindingLock) { if (binding?.generation == generation) binding = null }
            clearBinding(generation)
        } else if (!hasUsableBinding(inputSession)) {
            // A focus/show callback must not override an explicitly inactive
            // binding. Actual keys and schema/mode actions promote it first.
            if (binding?.generation == inputSession && binding?.needsRime == false) return@onOwner
            if (binding?.generation == inputSession && binding?.needsRime == true) begin(inputSession)
            else {
                val generation = invalidateInputSession()
                prepareInputSession(generation, program, flags, true)
                begin(generation)
            }
        }
    } }
    override suspend fun focusOutIn() = reset()
    override suspend fun setCapFlags(flags: CapabilityFlags) { onOwner {
        revokeSpatialLearning()
        this.flags = flags
        val noLearning = directBootMode || flags.flags and CapabilityFlag.PasswordOrSensitive.flag != 0UL
        if (noLearning) assetPrewarmer.invalidate()
        if (snapshot?.ready == true && appliedNoLearning != noLearning) {
            if (act(18, if (noLearning) 1 else 0)?.ready == true) appliedNoLearning = noLearning
        }
        syncSpatialLearning()
    } }
    override suspend fun statusArea() = statusAreaActionsCached
    override suspend fun activateAction(id: Int) {
        when {
            id == DirectRimeStatusMenu.DEPLOY_ID -> redeploy()
            id == DirectRimeStatusMenu.SYNC_ID -> synchronize()
            else -> onOwner {
                demandSessionForAction()
                when (val command = DirectRimeStatusMenu.resolveOwnerCommand(id, schemas, optionRows)) {
                    DirectRimeStatusMenu.OwnerCommand.ToggleMode -> act(6)
                    is DirectRimeStatusMenu.OwnerCommand.SelectSchema -> act(3, value = command.schema)
                    is DirectRimeStatusMenu.OwnerCommand.SetOptions -> command.changes.forEach { change ->
                        act(8, if (change.enabled) 1 else 0, change.name)
                    }
                    null -> Unit
                }
            }
        }
    }

    override suspend fun setRimeOption(name: String, enabled: Boolean): Boolean = onOwner {
        demandSessionForAction()
        act(8, if (enabled) 1 else 0, name)?.ready == true
    }

    /** No editor is fabricated for settings: the owner opens and closes an idle native session. */
    private fun <T> withSwitchSession(expectedSession: Long? = null, block: (Snapshot, Boolean) -> T): T? {
        if (!started || maintenance || directBootMode) return null
        if (expectedSession != null && expectedSession != inputSession) return null
        val current = snapshot
        if (current != null) {
            if (!current.ready || current.generation != inputSession) return null
            return block(current, false)
        }
        // TYPE_NULL windows are not pending editors. Keep their binding and key gate intact,
        // so the first actual key can promote them even if it arrives during this owner read.
        val generation = synchronized(bindingLock) {
            if (binding?.needsRime == true || expectedSession != null && expectedSession != inputSession) return null
            inputSession
        }
        try {
            val idle = Native.beginSettings()
            if (!idle.ready || generation != inputSession) return null
            return block(idle, true)
        } finally {
            Native.endSettings()
        }
    }

    override suspend fun rimeSwitchSettings(): RimeSwitchSettings? = onOwner {
        val generation = inputSession
        withSwitchSession(generation) { current, _ ->
            readSwitchSettings(current, generation)
        }
    }

    private fun readSwitchSettings(current: Snapshot, generation: Long): RimeSwitchSettings? {
        if (generation != inputSession) return null
        val rows = Native.options().toList().chunked(4)
        return RimeSwitchSettings(generation, buildStatusActions(current, rows),
            publicationState.nextSettingsDisplayRevision()).takeIf { generation == inputSession }
    }

    override suspend fun setRimeSwitchIfCurrent(target: RimeSwitchTarget, enabled: Boolean): Boolean =
        updateRimeSwitch(target, enabled).applied

    override suspend fun updateRimeSwitch(target: RimeSwitchTarget, enabled: Boolean): RimeSwitchUpdate = onOwner {
        if (target.inputSession != inputSession) return@onOwner RimeSwitchUpdate(false, null)
        withSwitchSession(target.inputSession) { current, idle ->
            if (target.schema != current.schema) return@withSwitchSession RimeSwitchUpdate(false, readSwitchSettings(current, target.inputSession))
            val rows = if (idle) Native.options().toList().chunked(4) else optionRows
            val changes = RimeSwitches.changes(target, enabled, rows)
                ?: return@withSwitchSession RimeSwitchUpdate(false, readSwitchSettings(current, target.inputSession))
            var updated = current
            val applied = changes.all {
                if (target.inputSession != inputSession) return@all false
                val result = if (idle) Native.action(current.generation, updated.revision, 8,
                    if (it.enabled) 1 else 0, it.name) else act(8, if (it.enabled) 1 else 0, it.name)
                if (result != null) updated = result
                result?.ready == true
            }
            RimeSwitchUpdate(applied, if (updated.ready && target.inputSession == inputSession)
                readSwitchSettings(updated, target.inputSession) else null)
        } ?: RimeSwitchUpdate(false, null)
    }

    override suspend fun selectRimeSchemaIfCurrent(schema: String, expectedSession: Long): Boolean =
        updateRimeSchema(schema, expectedSession).applied

    override suspend fun updateRimeSchema(schema: String, expectedSession: Long): RimeSwitchUpdate = onOwner {
        if (expectedSession != inputSession || schemas.none { it.first == schema })
            return@onOwner RimeSwitchUpdate(false, null)
        withSwitchSession(expectedSession) { current, idle ->
            if (expectedSession != inputSession) return@withSwitchSession RimeSwitchUpdate(false, null)
            val updated = if (idle) Native.action(current.generation, current.revision, 3, 0, schema)
                else act(3, value = schema)
            RimeSwitchUpdate(updated?.ready == true, if (updated?.ready == true && expectedSession == inputSession)
                readSwitchSettings(updated, expectedSession) else null)
        } ?: RimeSwitchUpdate(false, null)
    }

    private suspend fun maintain(refreshAfterOperation: Boolean = true, operation: () -> Unit) =
        maintenanceCoordinator.run(refreshAfterOperation, operation)
    private fun deployOnOwner() = DeploymentProgress.track {
        DeploymentProgress.report(DeploymentStage.COMPILE)
        check(Native.deploy()) { "部署失败，请检查方案文件后重新部署" }
    }
    private suspend fun redeploy() = maintain {
        if (started) deployOnOwner() else restartNative()
    }
    private suspend fun synchronize() = maintain {
        check(Native.sync()) { "用户词典同步失败" }
        org.fcitx.fcitx5.android.data.sync.RimeUserSyncScheduler.recordSuccess()
    }

    override suspend fun synchronizeUserDataIfAllowed(allowed: () -> Boolean): Boolean {
        if (!allowed()) return false
        var completed = false
        maintain {
            if (started && !directBootMode && allowed()) {
                check(Native.sync()) { "用户词典同步失败" }
                org.fcitx.fcitx5.android.data.sync.RimeUserSyncScheduler.recordSuccess()
                completed = true
            }
        }
        return completed
    }

    /**
     * Apply the selection already committed by [RimeEngineRepository] without restarting Android.
     *
     * Native owns one stopped/started slot per engine identity. Keeping the previous slot stopped
     * until the target has completed its full deployment makes a recoverable load failure an
     * ordinary in-process rollback; the persisted activation guard still handles a native crash or
     * watchdog timeout on the next process start.
     */
    private suspend fun switchEngineVariant() = withContext(NonCancellable) {
        maintain(refreshAfterOperation = false, operation = engineOperations::switchVariantOnOwner)
    }

    /** Native option revisions are local to an Engine slot and can collide across identities. */
    private fun resetEngineSlotPresentationCaches() {
        optionRows = emptyList()
        optionsRevision = Long.MIN_VALUE
        inputMethodEntryCache.clear()
        publicationState.clearStatusActions()
    }
    private fun stopNativeForRestart() = engineOperations.stopForRestart()
    private fun restartNative() = engineOperations.restart()

    override fun setLogRule(verbose: Boolean) {}
    override fun translate(str: String, domain: String) = str
    override fun getAddonReverseDependencies(addon: String) = emptyList<Pair<String, FcitxAPI.AddonDep>>()
    override suspend fun save() {
        // An unavailable engine must not prevent exporting existing user files.
        // When running, sync destroys native sessions and needs the maintenance gate.
        if (onOwner { started }) synchronize()
    }
    override suspend fun userDataSyncDirectory(): String? = onOwner {
        if (started && !directBootMode) Native.syncDir() else null
    }
    override suspend fun synchronizeUserDataAndGetDirectory(): String {
        var syncDirectory: String? = null
        maintain {
            check(started && !directBootMode) { "Rime engine is unavailable" }
            check(Native.sync()) { "用户词典同步失败" }
            org.fcitx.fcitx5.android.data.sync.RimeUserSyncScheduler.recordSuccess()
            syncDirectory = Native.syncDir()
        }
        return checkNotNull(syncDirectory)
    }
    override suspend fun saveNonRimeState() {}
    override suspend fun reloadConfig() = maintain {
        config.load()
        if (!directBootMode) {
            engineRepository.activeExternalProfile()?.let { bound ->
                config.requireExternalEngineProfile(bound)
                if (config.current != bound) config.switch(bound)
            }
        }
        restartNative()
    }
    override suspend fun getGlobalConfig() = getImConfig("rime")
    override suspend fun setGlobalConfig(config: RawConfig) = setImConfig("rime", config)
    override suspend fun getAddonConfig(addon: String) = getImConfig(addon)
    override suspend fun setAddonConfig(addon: String, config: RawConfig) = setImConfig(addon, config)
    override suspend fun getImConfig(key: String) = onOwner { config.describe() }
    override suspend fun setImConfig(key: String, config: RawConfig) {
        onOwner {
            org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
            this.config.setOptions(config)
            refreshPresentation()
        }
    }
    override suspend fun addons() = arrayOf(
        AddonInfo("rime", context.getString(R.string.direct_rime_ime_name),
            context.getString(R.string.rime_settings), AddonCategory.InputMethod, true, true, true, false)
    )
    override suspend fun setAddonState(name: Array<String>, state: BooleanArray) { require(state.all { it }) { "Rime 引擎不可关闭" } }
    override suspend fun getAddonSubConfig(addon: String, path: String): RawConfig {
        if (addon == "rime" && path == "userdb-import") return onOwner {
            org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
            check(started && !directBootMode) { "Rime 引擎不可用" }
            RawConfig(arrayOf(RawConfig("Profile", config.current), RawConfig("Path", config.user.canonicalPath)))
        }
        if (addon == "rime" && path == "lince-statistics") return onOwner {
            org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
            check(started && !directBootMode) { "Rime engine is unavailable" }
            RawConfig(arrayOf(RawConfig("Snapshot", Native.uvvStatistics()),
                RawConfig("Profile", config.current)))
        }
        if (path.startsWith("input-types/")) return onOwner { inputTypeOperations.read(path.removePrefix("input-types/")) }
        if (path.startsWith("wanxiang-settings/")) {
            val file = path.removePrefix("wanxiang-settings/")
            return onOwner {
                org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
                require(WanxiangAdvancedFiles.source(file))
                config.requireUpdateTarget(config.current, config.user.canonicalPath)
                val snapshot = kotlinx.serialization.json.Json.encodeToString(WanxiangAdvancedFiles.snapshot(config.user, file, shared))
                RawConfig(arrayOf(RawConfig("Snapshot", snapshot)))
            }
        }
        return onOwner { when(path) {
            "profile-manager" -> config.directoryState()
            "schema-selector" -> RawConfig(arrayOf(RawConfig("Items", if (started) Native.schemaSelection() else "")))
            // The schema a new session would use; settings pages must read the scheme files
            // belonging to it instead of assuming the fixed Wanxiang file names.
            "current-schema" -> RawConfig(arrayOf(RawConfig("Schema", if (started) Native.currentSchema() else "")))
            else -> RawConfig()
        } }
    }
    override suspend fun setAddonSubConfig(addon: String, path: String, config: RawConfig) {
        when(path) {
            "input-type" -> {
                val request = currentCoroutineContext()
                onOwner { inputTypeOperations.select(config) { request.ensureActive() } }
            }
            "engine-variant-switch" -> switchEngineVariant()
            "wanxiang-settings-repair" -> withContext(NonCancellable) { maintain {
                org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
                this@DirectRimeBackend.config.requireUpdateTarget(config.findByName("Profile")!!.value, config.findByName("Path")!!.value)
                restartNative()
            } }
            "wanxiang-settings-save" -> withContext(NonCancellable) { maintain {
                org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
                val plan = DirectRimeMaintenanceFiles.prepareSettings(
                    context,
                    this@DirectRimeBackend.config,
                    config,
                )
                RimeProfileUpdateInstaller.install(plan, ::stopNativeForRestart, ::restartNative)
            } }
            "rime-assistant-save" -> withContext(NonCancellable) { maintain {
                org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
                val plan = DirectRimeMaintenanceFiles.prepareAssistant(
                    context,
                    this@DirectRimeBackend.config,
                    config,
                )
                RimeProfileUpdateInstaller.install(plan, ::stopNativeForRestart, ::restartNative)
            } }
            "rime-assistant-undo" -> withContext(NonCancellable) { maintain {
                org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
                val plan = DirectRimeMaintenanceFiles.prepareAssistantUndo(
                    context,
                    this@DirectRimeBackend.config,
                    config,
                )
                RimeProfileUpdateInstaller.install(plan, ::stopNativeForRestart, ::restartNative)
            } }
            "rime-custom-update" -> withContext(NonCancellable) { maintain {
                org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
                DirectRimeMaintenanceFiles.prepareCustomUpdate(
                    context,
                    this@DirectRimeBackend.config,
                    config,
                )?.let { RimeProfileUpdateInstaller.install(it, ::stopNativeForRestart, ::restartNative) }
            } }
            "wanxiang-update" -> withContext(NonCancellable) { maintain {
                org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
                DirectRimeMaintenanceFiles.prepareWanxiangUpdate(
                    context,
                    this@DirectRimeBackend.config,
                    config,
                )?.let { RimeProfileUpdateInstaller.install(it, ::stopNativeForRestart, ::restartNative) }
            } }
            "deploy" -> redeploy()
            "sync" -> synchronize()
            "userdb-import" -> {
                val profile = config.findByName("Profile")?.value.orEmpty()
                val target = config.findByName("Path")?.value.orEmpty()
                fun requireTarget() {
                    org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireNotShuttingDown()
                    org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
                    check(started && !directBootMode) { "Rime 引擎不可用" }
                    require(this.config.current == profile && this.config.user.canonicalPath == target) {
                        "当前 Rime 工作目录已改变，请重新选择词库文件"
                    }
                }
                maintenanceCoordinator.runStaged(
                    controlPlaneLease = { org.fcitx.fcitx5.android.daemon.FcitxDaemon.controlPlaneLease() },
                    prologue = {
                        requireTarget()
                        org.fcitx.fcitx5.android.data.RimeUserDictionarySnapshot.cachedFile(
                            context.cacheDir, config.findByName("Snapshot")?.value.orEmpty())
                    },
                    stage = { file ->
                        org.fcitx.fcitx5.android.data.RimeUserDictionarySnapshot.inspect(file) {
                            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                        }
                    },
                    revalidate = { _, _ -> requireTarget() },
                    commit = { file, _ ->
                        check(Native.restoreUserDictionary(file.absolutePath)) { "用户词库导入失败，请检查文件格式及词库是否可用" }
                    },
                )
            }
            "schema-selector" -> maintain {
                val command = DirectRimeManagementCommands.schemaSelection(config)
                check(Native.selectSchemas(command.ids.toTypedArray())) { "无法保存输入方案选择" }
                deployOnOwner()
            }
            "profile-manager" -> maintain {
                require(!directBootMode) { "首次解锁前不能管理 Rime 工作目录" }
                val command = DirectRimeManagementCommands.profileManager(config)
                profileOperations.manage(command,
                    { DirectRimeManagementCommands.externalPath(config) },
                    { DirectRimeManagementCommands.newName(config) })
            }
            "import-profile" -> maintenanceCoordinator.runStaged(
                controlPlaneLease = { org.fcitx.fcitx5.android.daemon.FcitxDaemon.controlPlaneLease() },
                prologue = {
                    require(!directBootMode) { "首次解锁前不能导入 Rime 工作目录" }
                    engineRepository.requireProfileMutationIdle()
                    engineRepository.requireBuiltinForProfileSwitch()
                    val command = DirectRimeManagementCommands.importProfile(config)
                    val profiles = this.config.directoryState().findByName("Profiles")?.value
                        .orEmpty().lineSequence().filter(String::isNotBlank).toSet()
                    ImportProfilePreparation(command.archivePath, command.destinationPath, profiles)
                },
                stage = { preparation ->
                    val parent = if (preparation.destinationPath.isBlank()) {
                        this.config.dataRoot.canonicalFile
                    } else {
                        File(preparation.destinationPath).canonicalFile
                    }
                    val transaction = RimeProfileImportTransaction.prepare(
                        preparation.archivePath,
                        File(context.cacheDir, "rime-import"),
                        parent,
                        preparation.registeredProfiles,
                    )
                    preparation.transaction = transaction
                    profileOperations.stageImported(transaction)
                    transaction
                },
                revalidate = { _, _ ->
                    require(started) { "输入引擎已停止，导入已取消" }
                    org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireNotShuttingDown()
                    org.fcitx.fcitx5.android.daemon.FcitxDaemon.requireUserDataAvailable()
                    engineRepository.requireProfileMutationIdle()
                    engineRepository.requireBuiltinForProfileSwitch()
                },
                commit = { _, transaction -> profileOperations.commitImported(transaction) },
                abandon = { preparation -> preparation.transaction?.recoverAfterFailure() ?: Unit },
            )
        }
    }
}
