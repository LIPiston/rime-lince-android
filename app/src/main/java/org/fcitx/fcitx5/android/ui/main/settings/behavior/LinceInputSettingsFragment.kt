/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.os.Bundle
import android.view.View
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import androidx.work.WorkManager
import androidx.work.WorkInfo
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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
    private var schema = "lince"
    private var snapshot: RimeAssistantFiles.Snapshot? = null
    private var busy = false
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

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        schema = savedInstanceState?.getString("schema") ?: "lince"
        render()
    }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("schema", schema)
        super.onSaveInstanceState(outState)
    }
    override fun onResume() { super.onResume(); if (!busy) load() }
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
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
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            addPreference(Preference(ctx).apply {
                title = getString(R.string.lince_input_scope)
                summary = status.ifBlank { getString(R.string.lince_input_scope_summary, target?.profile.orEmpty()) }
                isIconSpaceReserved = false
                isSelectable = false
            })
            val source = snapshot
            val available = LinceInputSettings.schemas.filterKeys { source?.files?.containsKey("$it.schema.yaml") == true }
            addPreference(ListPreference(ctx).apply {
                key = "lince_schema"
                isPersistent = false
                setTitle(R.string.lince_input_schema)
                entries = available.values.toTypedArray()
                entryValues = available.keys.toTypedArray()
                value = schema
                summary = available[schema].orEmpty()
                isEnabled = !busy && available.isNotEmpty()
                isIconSpaceReserved = false
                setOnPreferenceChangeListener { _, next -> schema = next as String; render(); true }
            })
            val document = source?.let { runCatching { LinceInputSettings.document(it, schema) }.getOrNull() }
            if (args.section == "grammar") {
                addPreference(Preference(ctx).apply {
                    setTitle(R.string.lince_model_download)
                    isIconSpaceReserved = false
                    modelDownloadPreference = this
                    setOnPreferenceClickListener { chooseDownload(); true }
                })
                addPreference(Preference(ctx).apply {
                    setTitle(R.string.lince_model_cancel)
                    isIconSpaceReserved = false
                    isVisible = downloading
                    modelCancelPreference = this
                    setOnPreferenceClickListener {
                        modelWorkId?.let { WorkManager.getInstance(ctx).cancelWorkById(it) }
                        true
                    }
                })
                addPreference(SwitchPreferenceCompat(ctx).apply {
                    key = "lince_model_enabled"
                    isPersistent = false
                    setTitle(R.string.lince_model_enabled)
                    setSummary(if (downloaded) R.string.lince_model_enabled_summary else R.string.lince_model_missing)
                    isChecked = document?.modelEnabled() == true
                    isIconSpaceReserved = false
                    modelEnabledPreference = this
                    setOnPreferenceChangeListener { _, enabled ->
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
                        save({ it.model(turningOn, baseline) }) {
                            if (!turningOn) preferences.edit().remove(key).commit()
                        }
                        false
                    }
                })
                addPreference(Preference(ctx).apply {
                    setTitle(R.string.lince_model_license)
                    setSummary(R.string.lince_model_license_summary)
                    isIconSpaceReserved = false
                    setOnPreferenceClickListener { LicenseNoticeViewer(ctx).showAsset(LinceInputSettings.NOTICE); true }
                })
            } else LinceInputSettings.groups[args.section].orEmpty().forEach { rule ->
                val checked = document?.let { runCatching { it.enabled(rule) }.getOrNull() }
                addPreference(SwitchPreferenceCompat(ctx).apply {
                    key = "lince_fuzzy_${rule.id}"
                    isPersistent = false
                    title = rule.title
                    setSummary(R.string.lince_fuzzy_direction)
                    isChecked = checked == true
                    isEnabled = !busy && checked != null
                    isIconSpaceReserved = false
                    setOnPreferenceChangeListener { _, enabled ->
                        save({ doc -> doc.toggle(rule, enabled as Boolean) })
                        false
                    }
                })
            }
        }
        updateDownloadUi()
    }
    private fun updateDownloadUi() {
        if (!isAdded) return
        modelDownloadPreference?.apply {
            summary = when {
                downloadStatus.isNotBlank() -> downloadStatus
                updateQueueBusy && !downloading -> getString(R.string.lince_model_waiting_other_download)
                else -> getString(R.string.lince_model_download_summary)
            }
            isEnabled = !busy && !updateQueueBusy && target != null
        }
        modelCancelPreference?.isVisible = downloading
        modelEnabledPreference?.apply {
            setSummary(if (downloaded) R.string.lince_model_enabled_summary else R.string.lince_model_missing)
            val currentSnapshot = snapshot
            isChecked = currentSnapshot?.let {
                runCatching { LinceInputSettings.document(it, schema).modelEnabled() }.getOrDefault(false)
            } == true
            isEnabled = !busy && !updateQueueBusy && currentSnapshot != null && (downloaded || isChecked)
        }
    }
    private fun load() {
        if (busy) return
        busy = true
        lifecycleScope.launch {
            try {
                val ctx = requireContext().applicationContext
                val raw = connection.runOnReady { getAddonSubConfig("rime", "profile-manager") }
                val next = withContext(Dispatchers.IO) {
                    FcitxDaemon.requireUserDataAvailable()
                    val actual = WanxiangTarget.from(ctx, raw)
                    val captured = RimeAssistantFiles.capture(RimeAssistantFiles.Target(actual.profile, actual.path))
                    val model = WanxiangPayload.child(File(actual.path), LinceInputSettings.MODEL_FILE)
                    Triple(actual, captured, model.isFile && model.length() == LinceInputSettings.MODEL_SIZE &&
                        DownloadFiles.digest(model) == LinceInputSettings.MODEL_SHA256)
                }
                target = next.first; snapshot = next.second; downloaded = next.third
                val available = LinceInputSettings.schemas.keys.filter { "$it.schema.yaml" in next.second.files }
                if (schema !in available) schema = available.firstOrNull() ?: "lince"
                status = if (available.isEmpty()) getString(R.string.lince_input_no_schemas) else ""
                // Report unsupported custom patch syntax instead of silently guessing its state.
                if (available.isNotEmpty()) LinceInputSettings.document(next.second, schema)
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { snapshot = null; target = null; status = error.message.orEmpty() }
            finally { busy = false; if (isAdded) render() }
        }
    }
    private fun save(change: (LinceInputSettings.Document) -> String, onSaved: () -> Unit = {}) {
        val source = snapshot ?: return
        val selected = schema
        val ctx = requireContext().applicationContext
        busy = true; status = getString(R.string.lince_input_saving); render()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    FcitxDaemon.requireUserDataAvailable()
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
                busy = false
                if (isAdded) {
                    val message = status
                    load()
                    // Keep errors visible while permitting a fresh capture and retry.
                    if (message != getString(R.string.lince_input_saved))
                        MaterialAlertDialogBuilder(requireContext()).setMessage(message)
                            .setPositiveButton(android.R.string.ok, null).show()
                }
            }
        }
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
