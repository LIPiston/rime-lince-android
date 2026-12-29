/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.Toast
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import androidx.preference.SwitchPreferenceCompat
import androidx.work.WorkManager
import androidx.work.WorkInfo
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.*
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.LicenseNoticeViewer
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.rimeupdate.RimeSchemeRequest
import org.fcitx.fcitx5.android.ui.main.rimeupdate.RimeSchemeUpdates
import org.fcitx.fcitx5.android.ui.main.rimeupdate.RimeSchemeUpdateWorker
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.wanxiang.WanxiangTarget
import org.fcitx.fcitx5.android.ui.main.update.DownloadFiles
import org.fcitx.fcitx5.android.utils.FileUtil
import org.fcitx.fcitx5.android.utils.lazyRoute
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Per-scheme settings use the existing owner-validated configuration save transaction. */
class LinceInputSettingsFragment : PaddingPreferenceFragment() {
    private val args by lazyRoute<SettingsRoute.LinceInputSettings>()
    private val connectionName = "LinceInputSettings-${UUID.randomUUID()}"
    private val connection by lazy { FcitxDaemon.connect(connectionName) }
    private val viewModel: MainViewModel by activityViewModels()
    private val widgets = linkedMapOf<String, Preference>()
    private var schema = "lince"
    private var snapshot: RimeAssistantFiles.Snapshot? = null
    private var busy = false
    private var validated = false
    private var reloadPending = false
    private var loadedVersion = -1L
    private var readingVersion = -1L
    private var validationJob: Job? = null
    private var status = ""
    private var downloadStatus = ""
    private var downloading = false
    private var updateQueueBusy = false
    private var modelWorkId: UUID? = null
    private var modelDownloadPreference: Preference? = null
    private var modelCancelPreference: Preference? = null
    private var modelEnabledPreference: SwitchPreferenceCompat? = null
    private var target: WanxiangTarget? = null
    private var downloaded = false
    private val modelOverwriteTapCounter = ModelOverwriteTapCounter()

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        schema = savedInstanceState?.getString("schema") ?: "lince"
        snapshot = viewModel.rimeFiles.peek()
        snapshot?.let {
            target = WanxiangTarget(it.target.profile, it.target.path)
            validated = true
            loadedVersion = viewModel.rimeFiles.invalidations.value.version
            if ("$schema.schema.yaml" !in it.files) {
                schema = LinceInputSettings.schemas.keys.firstOrNull { name -> "$name.schema.yaml" in it.files } ?: "lince"
            }
        }
        render()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("schema", schema)
        super.onSaveInstanceState(outState)
    }
    override fun onResume() {
        super.onResume()
        if (!busy && validationJob == null) load(showLoading = snapshot == null || !validated)
    }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.rimeFiles.invalidations.collect {
                if (!it.available) {
                    validated = false
                    render()
                } else if (isResumed && it.version != loadedVersion && it.version != readingVersion) {
                    validated = false
                    render()
                    load(showLoading = snapshot == null || !validated)
                }
            }
        }
        if (args.section == "grammar") viewLifecycleOwner.lifecycleScope.launch {
            RimeSchemeUpdates.observe(requireContext()).collectLatest { infos ->
                val requests = withContext(Dispatchers.IO) {
                    infos.associateWith { info -> runCatching { RimeSchemeUpdates.request(requireContext(), info.id) }.getOrNull() }
                }
                val modelInfos = infos.filter { info -> requests[info]?.tasks?.any {
                    it.id == LinceInputSettings.MODEL_TASK_ID && it.fileName == LinceInputSettings.MODEL_FILE &&
                        it.expectedSizeBytes == LinceInputSettings.MODEL_SIZE &&
                        it.expectedSha256 == LinceInputSettings.MODEL_SHA256
                } == true }
                val wasDownloading = downloading
                val info = modelInfos.lastOrNull { !it.state.isFinished } ?: modelInfos.lastOrNull()
                modelWorkId = modelInfos.firstOrNull { !it.state.isFinished }?.id
                downloading = modelWorkId != null
                updateQueueBusy = infos.any { !it.state.isFinished }
                downloadStatus = info?.let {
                    when {
                        !it.state.isFinished -> getString(RimeSchemeUpdateWorker.phaseLabel(it.progress.getString(RimeSchemeUpdateWorker.PHASE))) +
                            " · ${it.progress.getLong(RimeSchemeUpdateWorker.BYTES, 0) / 1024} KiB"
                        it.state == androidx.work.WorkInfo.State.FAILED -> it.outputData.getString(RimeSchemeUpdateWorker.ERROR).orEmpty()
                        it.state == WorkInfo.State.SUCCEEDED -> getString(R.string.lince_model_downloaded)
                        else -> ""
                    }
                }.orEmpty()
                if (wasDownloading && !downloading && info?.state == WorkInfo.State.SUCCEEDED && !busy) load()
                updateDownloadUi()
            }
        }
    }
    private fun render() {
        val ctx = requireContext()
        modelDownloadPreference = null
        modelCancelPreference = null
        modelEnabledPreference = null
        preferenceScreen = (preferenceScreen ?: preferenceManager.createPreferenceScreen(ctx)).apply {
            if (args.section != "grammar" || status.isNotBlank()) {
                addPreference(widget("lince_scope") { Preference(ctx) }.apply {
                    if (args.section == "grammar") {
                        title = status
                        summary = null
                    } else {
                        title = getString(R.string.lince_input_scope)
                        summary = status.ifBlank {
                            if (snapshot == null && busy) getString(R.string.loading)
                            else getString(R.string.lince_input_scope_summary, target?.profile.orEmpty())
                        }
                    }
                    isIconSpaceReserved = false
                    isSelectable = false
                })
            }
            val source = snapshot
            val available = LinceInputSettings.schemas.filterKeys { source?.files?.containsKey("$it.schema.yaml") == true }
            addPreference(widget("lince_schema") { ListPreference(ctx) }.apply {
                isPersistent = false
                setTitle(R.string.lince_input_schema)
                entries = available.values.toTypedArray()
                entryValues = available.keys.toTypedArray()
                value = schema
                summary = available[schema].orEmpty()
                isEnabled = !busy && validated && available.isNotEmpty()
                isIconSpaceReserved = false
                setOnPreferenceChangeListener { _, next -> schema = next as String; render(); true }
            })
            val document = source?.let { runCatching { LinceInputSettings.document(it, schema) }.getOrNull() }
            if (args.section == "grammar") {
                addPreference(widget("lince_model_download") {
                    object : Preference(ctx) {
                        override fun onBindViewHolder(holder: PreferenceViewHolder) {
                            super.onBindViewHolder(holder)
                            holder.itemView.alpha = if (downloaded) 0.55f else 1f
                        }
                    }
                }.apply {
                    setTitle(R.string.lince_model_download)
                    isIconSpaceReserved = false
                    modelDownloadPreference = this
                    setOnPreferenceClickListener {
                        when (modelOverwriteTapCounter.tap(downloaded, SystemClock.elapsedRealtime())) {
                            ModelOverwriteTapCounter.TapResult.DIRECT_DOWNLOAD,
                            ModelOverwriteTapCounter.TapResult.FORCE_DOWNLOAD -> chooseDownload()
                            ModelOverwriteTapCounter.TapResult.COUNTING -> {
                                val remaining = modelOverwriteTapCounter.remainingTaps
                                if (remaining < modelOverwriteTapCounter.requiredTaps - 1) {
                                    Toast.makeText(ctx,
                                        getString(R.string.lince_model_overwrite_remaining, remaining),
                                        Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                        true
                    }
                })
                addPreference(widget("lince_model_cancel") { Preference(ctx) }.apply {
                    setTitle(R.string.lince_model_cancel)
                    isIconSpaceReserved = false
                    isVisible = downloading
                    modelCancelPreference = this
                    setOnPreferenceClickListener {
                        modelWorkId?.let { WorkManager.getInstance(ctx).cancelWorkById(it) }
                        true
                    }
                })
                addPreference(widget("lince_model_enabled") { SwitchPreferenceCompat(ctx) }.apply {
                    isPersistent = false
                    setTitle(R.string.lince_model_enabled)
                    setSummary(if (downloaded) R.string.lince_model_enabled_summary else R.string.lince_model_missing)
                    if (!busy && validationJob == null && validated)
                        isChecked = document?.modelEnabled() == true
                    isIconSpaceReserved = false
                    modelEnabledPreference = this
                    setOnPreferenceChangeListener { _, enabled ->
                        if (busy || validationJob != null || !validated)
                            return@setOnPreferenceChangeListener false
                        val turningOn = enabled as Boolean
                        val currentTarget = target
                        val currentDocument = document
                        if (currentTarget == null || currentDocument == null) return@setOnPreferenceChangeListener false
                        val preferences = modelStatePreferences(ctx)
                        val key = modelStateKey(currentTarget, schema)
                        val baseline = try {
                            val savedBaseline = preferences.getString(key, null)?.let { saved ->
                                runCatching { Json.decodeFromString<Map<String, String?>>(saved) }.getOrNull()
                            }
                            if (turningOn && !currentDocument.modelEnabled()) {
                                currentDocument.captureModelBaseline(savedBaseline).also { values ->
                                    check(preferences.edit().putString(key, Json.encodeToString(values)).commit()) {
                                        "无法保存长句模型设置的恢复信息"
                                    }
                                }
                            } else if (!turningOn) {
                                savedBaseline
                            } else null
                        } catch (error: Exception) {
                            status = error.message.orEmpty()
                            render()
                            return@setOnPreferenceChangeListener false
                        }
                        save({ it.model(turningOn, baseline) }, requireModel = turningOn) {
                            if (!turningOn) preferences.edit().remove(key).commit()
                        }
                    }
                })
                addPreference(widget("lince_model_license") { Preference(ctx) }.apply {
                    setTitle(R.string.lince_model_license)
                    setSummary(R.string.lince_model_license_summary)
                    isIconSpaceReserved = false
                    setOnPreferenceClickListener { LicenseNoticeViewer(ctx).showAsset(LinceInputSettings.NOTICE); true }
                })
            } else LinceInputSettings.groups[args.section].orEmpty().forEach { rule ->
                val checked = document?.let { runCatching { it.enabled(rule) }.getOrNull() }
                addPreference(widget("lince_fuzzy_${rule.id}") { SwitchPreferenceCompat(ctx) }.apply {
                    isPersistent = false
                    title = rule.title
                    setSummary(R.string.lince_fuzzy_direction)
                    if (!busy && validationJob == null && validated && checked != null)
                        isChecked = checked == true
                    isEnabled = !busy && validationJob == null && validated && checked != null
                    isIconSpaceReserved = false
                    setOnPreferenceChangeListener { _, enabled ->
                        save({ doc -> doc.toggle(rule, enabled as Boolean) })
                    }
                })
            }
        }
        updateDownloadUi()
    }
    @Suppress("UNCHECKED_CAST")
    private fun <T : Preference> widget(key: String, create: () -> T): T =
        widgets.getOrPut(key) { create().apply { this.key = key } } as T

    private fun updateDownloadUi() {
        if (!isAdded) return
        modelDownloadPreference?.apply {
            summary = when {
                downloading -> downloadStatus.ifBlank { getString(R.string.lince_model_download_summary) }
                updateQueueBusy -> getString(R.string.lince_model_waiting_other_download)
                downloaded -> getString(R.string.lince_model_downloaded_summary)
                downloadStatus.isNotBlank() -> downloadStatus
                else -> getString(R.string.lince_model_download_summary)
            }
            isEnabled = !busy && validated && !updateQueueBusy && target != null
        }
        modelCancelPreference?.isVisible = downloading
        modelEnabledPreference?.apply {
            setSummary(if (downloaded) R.string.lince_model_enabled_summary else R.string.lince_model_missing)
            val currentSnapshot = snapshot
            if (!busy && validationJob == null && validated) {
                isChecked = currentSnapshot?.let {
                    runCatching { LinceInputSettings.document(it, schema).modelEnabled() }.getOrDefault(false)
                } == true
            }
            isEnabled = !busy && validationJob == null && validated && !updateQueueBusy &&
                currentSnapshot != null && (downloaded || isChecked)
        }
    }
    private fun load() {
        load(showLoading = snapshot == null || !validated)
    }
    private fun load(showLoading: Boolean) {
        if (busy || validationJob != null) { reloadPending = true; return }
        reloadPending = false
        val invalidation = viewModel.rimeFiles.invalidations.value
        if (!invalidation.available) {
            validated = false
            render()
            return
        }
        readingVersion = invalidation.version
        validated = false
        if (showLoading) {
            busy = true
        }
        render()
        validationJob = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            try {
                val ctx = requireContext().applicationContext
                val raw = connection.runOnReady { getAddonSubConfig("rime", "profile-manager") }
                val actual = withContext(Dispatchers.IO) {
                    FcitxDaemon.requireUserDataAvailable()
                    WanxiangTarget.from(ctx, raw)
                }
                val captured = viewModel.rimeFiles.snapshot(RimeAssistantFiles.Target(actual.profile, actual.path))
                val modelValid = args.section == "grammar" && withContext(Dispatchers.IO) {
                    FcitxDaemon.requireUserDataAvailable()
                    val model = WanxiangPayload.child(File(actual.path), LinceInputSettings.MODEL_FILE)
                    model.isFile && model.length() == LinceInputSettings.MODEL_SIZE &&
                        DownloadFiles.digest(model) == LinceInputSettings.MODEL_SHA256
                }
                if (invalidation != viewModel.rimeFiles.invalidations.value) {
                    validated = false
                    reloadPending = viewModel.rimeFiles.invalidations.value.available
                    return@launch
                }
                val next = Triple(actual, captured, modelValid)
                target = next.first; snapshot = next.second; downloaded = next.third
                validated = true
                loadedVersion = invalidation.version
                val available = LinceInputSettings.schemas.keys.filter { "$it.schema.yaml" in next.second.files }
                if (schema !in available) schema = available.firstOrNull() ?: "lince"
                status = if (available.isEmpty()) getString(R.string.lince_input_no_schemas) else ""
                // Report unsupported custom patch syntax instead of silently guessing its state.
                if (available.isNotEmpty()) LinceInputSettings.document(next.second, schema)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                validated = false
                if (invalidation != viewModel.rimeFiles.invalidations.value) {
                    reloadPending = viewModel.rimeFiles.invalidations.value.available
                } else {
                    snapshot = null; target = null; status = error.message.orEmpty()
                }
            }
            finally {
                if (validationJob === coroutineContext[Job]) {
                    readingVersion = -1L
                    validationJob = null
                    if (showLoading) busy = false
                    if (isAdded) {
                        render()
                        if (reloadPending) load(showLoading = snapshot == null || !validated)
                    }
                }
            }
        }
        validationJob?.start()
    }
    private fun save(change: (LinceInputSettings.Document) -> String, requireModel: Boolean = false, onSaved: () -> Unit = {}): Boolean {
        if (busy || validationJob != null || !validated) return false
        val source = snapshot ?: return false
        val selected = schema
        val ctx = requireContext().applicationContext
        busy = true; status = getString(R.string.lince_input_saving); render()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    FcitxDaemon.requireUserDataAvailable()
                    if (requireModel) {
                        val model = WanxiangPayload.child(File(source.target.path), LinceInputSettings.MODEL_FILE)
                        check(model.isFile && model.length() == LinceInputSettings.MODEL_SIZE &&
                            DownloadFiles.digest(model) == LinceInputSettings.MODEL_SHA256) {
                            ctx.getString(R.string.lince_model_missing)
                        }
                    }
                    val text = change(LinceInputSettings.document(source, selected))
                    val root = File(ctx.noBackupFilesDir, RimeAssistantFiles.DIRECTORY)
                    val id = RimeAssistantFiles.stage(root, source, mapOf("$selected.custom.yaml" to text))
                    // The existing maintenance transaction finishes or rolls back after handoff.
                    withContext(NonCancellable) {
                        val name = "LinceInputSave-$id"
                        val saveConnection = FcitxDaemon.connect(name)
                        try {
                            saveConnection.runOnReady { setAddonSubConfig("rime", "rime-assistant-save",
                                RawConfig(arrayOf(RawConfig("RequestId", id.toString())))) }
                        } finally {
                            FcitxDaemon.disconnect(name)
                            FileUtil.removeFile(WanxiangPayload.child(root.canonicalFile, id.toString()))
                        }
                    }
                }
                onSaved()
                status = getString(R.string.lince_input_saved)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { status = error.message.orEmpty() }
            finally {
                viewModel.rimeFiles.invalidate()
                // The previous snapshot is no longer editable while the installed YAML is
                // captured and validated again.
                validated = false
                busy = false
                if (isAdded) {
                    val message = status
                    load(showLoading = false)
                    // Keep errors visible while permitting a fresh capture and retry.
                    if (message != getString(R.string.lince_input_saved))
                        MaterialAlertDialogBuilder(requireContext()).setMessage(message)
                            .setPositiveButton(android.R.string.ok, null).show()
                }
            }
        }
        return true
    }
    private fun modelStatePreferences(context: android.content.Context) =
        context.getSharedPreferences("lince-input-model-state", android.content.Context.MODE_PRIVATE)

    private fun modelStateKey(target: WanxiangTarget, schema: String): String {
        val identity = "${target.profile}\u0000${target.path}\u0000$schema".toByteArray()
        val hash = MessageDigest.getInstance("SHA-256").digest(identity)
            .joinToString("") { "%02x".format(it) }
        return "baseline_$hash"
    }
    private fun chooseDownload() {
        val current = target ?: return
        MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.lince_model_download)
            .setMessage(R.string.lince_model_network_notice)
            .setPositiveButton(R.string.lince_model_github) { _, _ -> download(current, LinceInputSettings.MODEL_URL) }
            .setNeutralButton(R.string.lince_model_mirror) { _, _ -> download(current, "https://gh-proxy.org/${LinceInputSettings.MODEL_URL}") }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
    private fun download(current: WanxiangTarget, url: String) {
        val ctx = requireContext().applicationContext
        lifecycleScope.launch {
            try {
                RimeSchemeUpdates.enqueue(ctx, RimeSchemeRequest(current, listOf(RimeSchemeTask(
                    id = LinceInputSettings.MODEL_TASK_ID,
                    name = getString(R.string.lince_model_download), source = url,
                    fileName = LinceInputSettings.MODEL_FILE, unpack = false, excludes = "",
                    expectedSizeBytes = LinceInputSettings.MODEL_SIZE,
                    expectedSha256 = LinceInputSettings.MODEL_SHA256))))
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { status = error.message.orEmpty(); render() }
        }
    }
    override fun onDestroy() { FcitxDaemon.disconnect(connectionName); super.onDestroy() }

    companion object {
        fun title(section: String): Int = when (section) {
            "initials" -> R.string.lince_fuzzy_initials
            "finals" -> R.string.lince_fuzzy_finals
            "syllables" -> R.string.lince_fuzzy_syllables
            "legacy" -> R.string.lince_fuzzy_legacy
            "grammar" -> R.string.lince_model_title
            else -> error("Unknown input settings section")
        }
    }
}
