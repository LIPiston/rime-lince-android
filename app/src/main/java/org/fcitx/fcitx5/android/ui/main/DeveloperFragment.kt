/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main

import com.google.android.material.dialog.MaterialAlertDialogBuilder

import android.os.Bundle
import android.os.Debug
import android.view.View
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts.CreateDocument
import androidx.preference.Preference
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.data.DataManager
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.clipboard.ClipboardManager
import org.fcitx.fcitx5.android.data.usage.CorrectionUsageRecorder
import org.fcitx.fcitx5.android.data.usage.ShortSessionCaptureRecorder
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.modified.MySwitchPreference
import org.fcitx.fcitx5.android.ui.main.settings.search.scrollToPendingPreference
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.iso8601UTCDateTime
import org.fcitx.fcitx5.android.utils.setupForest
import org.fcitx.fcitx5.android.utils.startActivity
import org.fcitx.fcitx5.android.utils.toast
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DeveloperFragment : PaddingPreferenceFragment() {

    private val viewModel: MainViewModel by activityViewModels()

    private var hprofFile: File? = null
    private lateinit var launcher: ActivityResultLauncher<String>
    private lateinit var usageExportLauncher: ActivityResultLauncher<String>
    private lateinit var shortCaptureExportLauncher: ActivityResultLauncher<String>
    private val usageRecorder get() = CorrectionUsageRecorder.get(requireContext())
    private val shortCaptureRecorder get() = ShortSessionCaptureRecorder.get(requireContext())
    private var usageBusy = false
    private var shortCaptureBusy = false
    private var pendingShortExportSessionId: Long? = null

    private fun usageOperation(operation: suspend (CorrectionUsageRecorder) -> Unit) {
        val recorder = usageRecorder
        if (usageBusy) return
        usageBusy = true
        updateUsagePreferences()
        lifecycleScope.launch {
            try {
                operation(recorder)
                context?.toast(R.string.done)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { context?.toast(R.string.correction_usage_failed) }
            finally {
                usageBusy = false
                if (isAdded) updateUsagePreferences()
            }
        }
    }

    private fun shortCaptureOperation(
        successToast: Int = R.string.done,
        operation: suspend (ShortSessionCaptureRecorder) -> Unit,
    ) {
        val recorder = shortCaptureRecorder
        if (shortCaptureBusy) return
        shortCaptureBusy = true
        updateShortCapturePreferences()
        lifecycleScope.launch {
            try {
                operation(recorder)
                context?.toast(successToast)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { context?.toast(R.string.short_session_capture_failed) }
            finally {
                shortCaptureBusy = false
                if (isAdded) updateShortCapturePreferences()
            }
        }
    }

    private fun formatWallTime(timestampMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(timestampMs))

    private fun formatByteSize(bytes: Long): String = when {
        bytes < 1024L -> "${bytes} B"
        else -> String.format(Locale.US, "%.1f KiB", bytes / 1024.0)
    }

    private fun confirmShortCaptureExport(sessionId: Long?) {
        val ctx = context ?: return
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.short_session_capture_export_warning_title)
            .setMessage(R.string.short_session_capture_export_warning_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                pendingShortExportSessionId = sessionId
                val name = if (sessionId == null) "lince-short-sessions.json"
                else "lince-short-session-$sessionId.json"
                shortCaptureExportLauncher.launch(name)
            }
            .show()
    }

    private fun showShortCaptureSessionsDialog() {
        val ctx = context ?: return
        lifecycleScope.launch {
            val sessions = try {
                shortCaptureRecorder.listSessions()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ctx.toast(R.string.short_session_capture_failed)
                return@launch
            }
            if (!isAdded) return@launch
            if (sessions.isEmpty()) {
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.short_session_capture_sessions)
                    .setMessage(R.string.short_session_capture_sessions_empty)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }
            val labels = sessions.map { session ->
                val badge = if (session.active) getString(R.string.short_session_capture_session_active_badge) else ""
                getString(
                    R.string.short_session_capture_session_item,
                    session.id,
                    formatWallTime(session.startedAtMs) + badge,
                    session.entryCount,
                    formatByteSize(session.byteCount),
                )
            }.toTypedArray()
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.short_session_capture_sessions)
                .setItems(labels) { _, which -> showShortCaptureSessionDetail(sessions[which].id) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun showShortCaptureSessionDetail(sessionId: Long) {
        val ctx = context ?: return
        lifecycleScope.launch {
            val detail = try {
                shortCaptureRecorder.readSession(sessionId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ctx.toast(R.string.short_session_capture_failed)
                return@launch
            } ?: return@launch
            if (!isAdded) return@launch
            val summary = detail.summary
            val header = getString(
                R.string.short_session_capture_session_meta,
                formatWallTime(summary.startedAtMs),
                formatWallTime(summary.endedAtMs),
                summary.entryCount,
                formatByteSize(summary.byteCount),
                summary.droppedCount,
            )
            val body = if (detail.entries.isEmpty()) {
                getString(R.string.short_session_capture_session_no_entries)
            } else {
                val preview = detail.entries.take(SHORT_SESSION_PREVIEW_LIMIT).joinToString("\n") { entry ->
                    "#${entry.seq} ${formatWallTime(entry.timestampMs)} [${entry.schema}] " +
                        "${entry.rawPinyin} -> ${entry.chosenText} (${entry.selectionMethod}:${entry.candidateIndex})"
                }
                if (detail.entries.size > SHORT_SESSION_PREVIEW_LIMIT) {
                    "$preview\n…（共 ${detail.entries.size} 条，导出可查看全部）"
                } else {
                    preview
                }
            }
            MaterialAlertDialogBuilder(ctx)
                .setTitle(getString(R.string.short_session_capture_session_title, summary.id))
                .setMessage("$header\n\n$body")
                .setPositiveButton(R.string.short_session_capture_export_action) { _, _ ->
                    confirmShortCaptureExport(summary.id)
                }
                .setNeutralButton(R.string.short_session_capture_delete_action) { _, _ ->
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle(R.string.short_session_capture_delete_action)
                        .setMessage(getString(R.string.short_session_capture_delete_session_confirm, summary.id))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            shortCaptureOperation { it.deleteSession(summary.id) }
                        }
                        .show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun updateShortCapturePreferences() {
        val state = shortCaptureRecorder.state.value
        findPreference<MySwitchPreference>("short_session_capture_enabled")?.apply {
            isChecked = state.active
            isEnabled = state.loaded && !shortCaptureBusy
            summary = if (state.active) {
                getString(R.string.short_session_capture_summary_active, state.entryCount)
            } else {
                getString(R.string.short_session_capture_summary)
            }
        }
        for (key in listOf(
            "short_session_capture_sessions",
            "short_session_capture_export_all",
            "short_session_capture_clear",
        )) {
            findPreference<Preference>(key)?.isEnabled = state.loaded && !shortCaptureBusy
        }
    }

    private fun updateUsagePreferences() {
        val state = usageRecorder.consent.value
        findPreference<MySwitchPreference>("correction_usage_enabled")?.apply {
            isChecked = state.enabled
            isEnabled = state.loaded && !usageBusy
        }
        for (key in listOf("correction_usage_export", "correction_usage_clear"))
            findPreference<Preference>(key)?.isEnabled = state.loaded && !usageBusy
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usageExportLauncher = registerForActivityResult(CreateDocument("application/json")) { uri ->
            if (uri != null) usageOperation { it.export(uri) }
        }
        shortCaptureExportLauncher = registerForActivityResult(CreateDocument("application/json")) { uri ->
            val sessionId = pendingShortExportSessionId
            pendingShortExportSessionId = null
            if (uri != null) shortCaptureOperation { it.export(uri, sessionId) }
        }
        pendingShortExportSessionId = savedInstanceState?.getLong(STATE_SHORT_EXPORT_SESSION_ID, -1L)
            ?.takeIf { it >= 0L }
        hprofFile = pendingHeapDump(requireContext().cacheDir, savedInstanceState?.getString(STATE_HEAP_DUMP))
        launcher = registerForActivityResult(CreateDocument("application/octet-stream")) { uri ->
            val dumpFile = hprofFile
            hprofFile = null
            if (dumpFile == null) return@registerForActivityResult
            if (uri == null) {
                dumpFile.delete()
                return@registerForActivityResult
            }
            val ctx = requireContext()
            lifecycleScope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        ctx.contentResolver.openOutputStream(uri)!!.use { o ->
                            dumpFile.inputStream().use { i -> i.copyTo(o) }
                        }
                    }
                } catch (e: Exception) {
                    ctx.toast(e)
                } finally {
                    withContext(NonCancellable) {
                        withContext(Dispatchers.IO) {
                            dumpFile.delete()
                        }
                    }
                }
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addCategory(R.string.development_assistance) {
                addPreference(MySwitchPreference(context).apply {
                    key = "correction_usage_enabled"
                    isPersistent = false
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setTitle(R.string.correction_usage_enabled)
                    setSummary(R.string.correction_usage_summary)
                    setOnPreferenceChangeListener { _, value ->
                        if (value == true) {
                            MaterialAlertDialogBuilder(context)
                                .setTitle(R.string.correction_usage_enabled)
                                .setMessage(R.string.correction_usage_consent)
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(android.R.string.ok) { _, _ -> usageOperation { it.setEnabled(true) } }
                                .show()
                        } else usageOperation { it.setEnabled(false) }
                        false // Reflect durable recorder state via its flow.
                    }
                })
                addPreference(Preference(context).apply {
                    key = "correction_usage_export"
                    setTitle(R.string.correction_usage_export)
                    setSummary(R.string.correction_usage_export_summary)
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setOnPreferenceClickListener {
                        usageExportLauncher.launch("lince-correction-usage.json")
                        true
                    }
                })
                addPreference(Preference(context).apply {
                    key = "correction_usage_clear"
                    setTitle(R.string.correction_usage_clear)
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setOnPreferenceClickListener {
                        MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.correction_usage_clear)
                            .setMessage(R.string.correction_usage_clear_confirm)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(android.R.string.ok) { _, _ -> usageOperation { it.clear() } }
                            .show()
                        true
                    }
                })
                addPreference(MySwitchPreference(context).apply {
                    key = "short_session_capture_enabled"
                    isPersistent = false
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setTitle(R.string.short_session_capture_enabled)
                    setSummary(R.string.short_session_capture_summary)
                    setOnPreferenceChangeListener { _, value ->
                        if (value == true) {
                            MaterialAlertDialogBuilder(context)
                                .setTitle(R.string.short_session_capture_enabled)
                                .setMessage(R.string.short_session_capture_consent)
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(android.R.string.ok) { _, _ ->
                                    shortCaptureOperation(R.string.short_session_capture_started) { it.start() }
                                }
                                .show()
                        } else {
                            shortCaptureOperation(R.string.short_session_capture_stopped) { it.stop() }
                        }
                        false
                    }
                })
                addPreference(Preference(context).apply {
                    key = "short_session_capture_sessions"
                    setTitle(R.string.short_session_capture_sessions)
                    setSummary(R.string.short_session_capture_sessions_summary)
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setOnPreferenceClickListener {
                        showShortCaptureSessionsDialog()
                        true
                    }
                })
                addPreference(Preference(context).apply {
                    key = "short_session_capture_export_all"
                    setTitle(R.string.short_session_capture_export_all)
                    setSummary(R.string.short_session_capture_export_all_summary)
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setOnPreferenceClickListener {
                        confirmShortCaptureExport(null)
                        true
                    }
                })
                addPreference(Preference(context).apply {
                    key = "short_session_capture_clear"
                    setTitle(R.string.short_session_capture_clear)
                    setSummary(R.string.short_session_capture_clear_summary)
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setOnPreferenceClickListener {
                        MaterialAlertDialogBuilder(context)
                            .setTitle(R.string.short_session_capture_clear)
                            .setMessage(R.string.short_session_capture_clear_confirm)
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(android.R.string.ok) { _, _ ->
                                shortCaptureOperation { it.clearAll() }
                            }
                            .show()
                        true
                    }
                })
            }
            addCategory(R.string.developer_diagnostics) {
                addPreference(R.string.real_time_logs) {
                    startActivity<LogActivity>()
                }
                addPreference(MySwitchPreference(context).apply {
                    key = AppPrefs.getInstance().internal.verboseLog.key
                    setTitle(R.string.verbose_log)
                    setDefaultValue(false)
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    setOnPreferenceChangeListener { _, newValue ->
                        val verbose = (newValue as? Boolean) == true
                        Timber.setupForest(verbose)
                        FcitxDaemon.getFirstConnectionOrNull()?.runIfReady {
                            setLogRule(verbose)
                        }
                        true
                    }
                })
                addPreference(MySwitchPreference(context).apply {
                    key = AppPrefs.getInstance().internal.rimeEngineLog.key
                    setTitle(R.string.rime_engine_log)
                    setSummary(R.string.rime_engine_log_summary)
                    setDefaultValue(false)
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                })
                addPreference(MySwitchPreference(context).apply {
                    key = AppPrefs.getInstance().internal.editorInfoInspector.key
                    setTitle(R.string.editor_info_inspector)
                    setDefaultValue(false)
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                })
                addPreference(R.string.direct_rime_restart_engine) {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.direct_rime_restart_engine)
                        .setMessage(R.string.direct_rime_restart_engine_confirm)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            lifecycleScope.launch {
                                FcitxDaemon.restartFcitx()
                                context.toast(R.string.done)
                            }
                        }
                        .show()
                }
            }
            addPreference(R.string.delete_and_sync_data) {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.delete_and_sync_data)
                    .setMessage(R.string.delete_and_sync_data_message)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) {
                                DataManager.deleteAndSync()
                            }
                            context.toast(R.string.synced)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            addPreference(R.string.clear_clb_db) {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.clear_clb_db)
                    .setMessage(R.string.clear_clp_db_confirm)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        lifecycleScope.launch {
                            withContext(Dispatchers.IO) {
                                ClipboardManager.nukeTable()
                            }
                            context.toast(R.string.done)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            addPreference(R.string.capture_heap_dump) {
                val fileName = "${context.packageName}_${iso8601UTCDateTime()}.hprof"
                val dumpFile = context.cacheDir.resolve(fileName)
                System.gc()
                Debug.dumpHprofData(dumpFile.absolutePath)
                hprofFile = dumpFile
                launcher.launch(fileName)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_HEAP_DUMP, hprofFile?.name)
        outState.putLong(STATE_SHORT_EXPORT_SESSION_ID, pendingShortExportSessionId ?: -1L)
    }

    internal companion object {
        private const val STATE_HEAP_DUMP = "pending_heap_dump"
        private const val STATE_SHORT_EXPORT_SESSION_ID = "pending_short_export_session_id"
        private const val SHORT_SESSION_PREVIEW_LIMIT = 40

        internal fun pendingHeapDump(cacheDir: File, name: String?): File? {
            if (name.isNullOrBlank() || File(name).name != name || !name.endsWith(".hprof")) return null
            return runCatching {
                File(cacheDir, name).takeIf {
                    it.isFile && it.canonicalFile.parentFile == cacheDir.canonicalFile
                }
            }.getOrNull()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // 本页是 PaddingPreferenceFragment（非 ManagedPreferenceFragment），
        // 滚动定位需要自己接一次。
        updateUsagePreferences()
        updateShortCapturePreferences()
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    usageRecorder.consent.collect { updateUsagePreferences() }
                }
                launch {
                    shortCaptureRecorder.state.collect { updateShortCapturePreferences() }
                }
            }
        }
        scrollToPendingPreference(viewModel)
    }
}