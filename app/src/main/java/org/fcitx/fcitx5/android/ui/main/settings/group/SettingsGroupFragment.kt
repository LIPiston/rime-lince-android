/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */

package org.fcitx.fcitx5.android.ui.main.settings.group

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.TextUtils
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.NeuralContextReranker
import org.fcitx.fcitx5.android.core.NeuralRerankModelCatalog
import org.fcitx.fcitx5.android.core.NeuralRerankModelStore
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.prefs.ManagedPreferenceUi
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.search.scrollToPendingPreference
import org.fcitx.fcitx5.android.utils.lazyRoute
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import org.fcitx.fcitx5.android.utils.setup

/**
 * 通用分组页：按 [SettingsGroupSpec] 渲染一组带图标的跳转入口。
 *
 * 找不到分组规格时（例如规格表被改而路由仍指向旧 id）只显示空页，不崩溃——
 * 设置页因为一个过期路由而闪退的代价远大于空白页。
 */
class SettingsGroupFragment : PaddingPreferenceFragment() {

    private class EntryPreference(
        context: Context,
        private val singleLineSummary: Boolean
    ) : Preference(context) {
        override fun onBindViewHolder(holder: PreferenceViewHolder) {
            super.onBindViewHolder(holder)
            if (!singleLineSummary) return
            (holder.findViewById(android.R.id.summary) as? TextView)?.apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
        }
    }

    private val args by lazyRoute<SettingsRoute.SettingsGroup>()
    private val viewModel: MainViewModel by activityViewModels()

    private val spec: SettingsGroupSpec? get() = SettingsGroupSpecs.find(args.id)
    private var schemeSelection: SchemeSelectionPreferences? = null
    private var rimeSwitches: RimeSwitchPreferences? = null
    private var neuralModelPref: Preference? = null
    private var neuralDownloadPref: Preference? = null
    private var neuralDeletePref: Preference? = null
    private var neuralDownloading = false

    private val importNeuralModelLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val ctx = context ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        Toast.makeText(ctx, R.string.neural_rerank_importing, Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val expectedId = AppPrefs.getInstance().internal.neuralRerankModel.getValue()
                ctx.contentResolver.openInputStream(uri)?.use { stream ->
                    NeuralRerankModelStore.get(ctx).importBundleZip(stream, expectedModelId = expectedId)
                } ?: NeuralRerankModelStore.InstallResult.Failure("无法读取所选文件")
            }
            when (result) {
                is NeuralRerankModelStore.InstallResult.Success -> {
                    val spec = result.installed.spec
                    AppPrefs.getInstance().internal.neuralRerankModel.setValue(spec.id)
                    NeuralContextReranker.get(ctx).unload()
                    refreshNeuralRerankSummaries(ctx)
                    Toast.makeText(
                        ctx,
                        ctx.getString(R.string.neural_rerank_import_ok, spec.displayName),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                is NeuralRerankModelStore.InstallResult.Failure -> {
                    Toast.makeText(
                        ctx,
                        ctx.getString(R.string.neural_rerank_import_fail, result.reason),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    private fun refreshNeuralRerankSummaries(ctx: Context) {
        val store = NeuralRerankModelStore.get(ctx)
        val current = NeuralRerankModelCatalog.byId(AppPrefs.getInstance().internal.neuralRerankModel.getValue())
        val installed = store.isInstalled(current.id)
        val status = if (installed) {
            ctx.getString(R.string.neural_rerank_model_installed)
        } else {
            ctx.getString(R.string.neural_rerank_model_missing)
        }
        neuralModelPref?.summary = "${current.displayName} · $status"
        neuralDownloadPref?.apply {
            isEnabled = !neuralDownloading && !installed && current.downloadUrl.isNotBlank()
            summary = when {
                neuralDownloading -> ctx.getString(R.string.neural_rerank_downloading)
                installed -> ctx.getString(R.string.neural_rerank_download_installed_summary)
                else -> ctx.getString(R.string.neural_rerank_download_summary)
            }
        }
        val anyInstalled = NeuralRerankModelCatalog.ALL.any { store.isInstalled(it.id) }
        neuralDeletePref?.isEnabled = !neuralDownloading && anyInstalled
    }

    private fun startNeuralModelDownload(ctx: Context) {
        if (neuralDownloading) return
        val spec = NeuralRerankModelCatalog.byId(AppPrefs.getInstance().internal.neuralRerankModel.getValue())
        neuralDownloading = true
        refreshNeuralRerankSummaries(ctx)
        Toast.makeText(ctx, R.string.neural_rerank_downloading, Toast.LENGTH_SHORT).show()
        val appCtx = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                NeuralRerankModelStore.get(appCtx).downloadModel(spec)
            }
            neuralDownloading = false
            val uiCtx = context ?: appCtx
            when (result) {
                is NeuralRerankModelStore.InstallResult.Success -> {
                    NeuralContextReranker.get(appCtx).unload()
                    refreshNeuralRerankSummaries(uiCtx)
                    Toast.makeText(
                        uiCtx,
                        uiCtx.getString(R.string.neural_rerank_download_ok, result.installed.spec.displayName),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                is NeuralRerankModelStore.InstallResult.Failure -> {
                    refreshNeuralRerankSummaries(uiCtx)
                    Toast.makeText(
                        uiCtx,
                        uiCtx.getString(R.string.neural_rerank_download_fail, result.reason),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            val spec = this@SettingsGroupFragment.spec ?: return@apply
            var activeSection: Int? = null
            spec.entries(requireContext()).forEach { entry ->
                if (entry.sectionTitle != null && entry.sectionTitle != activeSection) {
                    if (spec.id == SettingsGroupSpecs.ID_INPUT && entry.sectionTitle == R.string.lince_input_correction) {
                        val switches = PreferenceCategory(context).apply {
                            key = "rime_switches"
                            setTitle(R.string.rime_switches_title)
                            isIconSpaceReserved = false
                        }
                        addPreference(switches)
                    }
                    addPreference(PreferenceCategory(context).apply {
                        title = getString(entry.sectionTitle)
                        isIconSpaceReserved = false
                    })
                    if (spec.id == SettingsGroupSpecs.ID_INPUT && entry.sectionTitle == R.string.lince_input_correction) {
                        val keyboard = AppPrefs.getInstance().keyboard
                        addPreference(keyboard.managedPreferencesUi.single {
                            it.key == keyboard.autoCorrection.key
                        }.createUi(context))
                    }
                    activeSection = entry.sectionTitle
                }
                addPreference(EntryPreference(context, entry.singleLineSummary).apply {
                    setup(getString(entry.title), entry.summary?.let(::getString), entry.icon) {
                        launch(entry.action)
                    }
                    widgetLayoutResource = R.layout.preference_settings_navigation
                })
                if (spec.id == SettingsGroupSpecs.ID_INPUT && entry.title == R.string.lince_model_title) {
                    val internal = AppPrefs.getInstance().internal
                    // Let attachment read the persisted value; a non-persistent switch would
                    // replace a manually assigned isChecked with its default on every visit.
                    listOf(
                        Triple(internal.contextPairRerankEnabled,
                            R.string.context_pair_rerank_enabled, R.string.context_pair_rerank_summary),
                        Triple(internal.personalContextPreferenceEnabled,
                            R.string.personal_context_preference_enabled, R.string.personal_context_preference_summary),
                    ).forEach { (pref, title, summary) ->
                        addPreference(ManagedPreferenceUi.Switch(
                            title, pref.key, pref.defaultValue, summary
                        ).createUi(context))
                    }
                    addPreference(Preference(context).apply {
                        key = "personal_context_preference_clear"
                        isPersistent = false
                        isIconSpaceReserved = false
                        isSingleLineTitle = false
                        setTitle(R.string.personal_context_preference_clear)
                        setSummary(R.string.personal_context_preference_clear_summary)
                        setOnPreferenceClickListener {
                            org.fcitx.fcitx5.android.core.PersonalContextPreferenceStore.get(context).clear()
                            Toast.makeText(
                                context,
                                R.string.personal_context_preference_cleared,
                                Toast.LENGTH_SHORT,
                            ).show()
                            true
                        }
                    })
                    if (NeuralContextReranker.isRuntimeSupported()) {
                    addPreference(ManagedPreferenceUi.Switch(
                        R.string.neural_rerank_enabled,
                        internal.neuralRerankEnabled.key,
                        internal.neuralRerankEnabled.defaultValue,
                        R.string.neural_rerank_summary,
                    ).createUi(context))
                    neuralModelPref = Preference(context).apply {
                        key = "neural_rerank_model_selector"
                        isPersistent = false
                        isIconSpaceReserved = false
                        isSingleLineTitle = false
                        setTitle(R.string.neural_rerank_model)
                        setOnPreferenceClickListener {
                            val store = NeuralRerankModelStore.get(context)
                            val models = NeuralRerankModelCatalog.ALL
                            val labels = models.map { spec ->
                                val st = if (store.isInstalled(spec.id)) {
                                    getString(R.string.neural_rerank_model_installed)
                                } else {
                                    getString(R.string.neural_rerank_model_missing)
                                }
                                "${spec.displayName} · $st"
                            }.toTypedArray()
                            val checked = models.indexOfFirst { it.id == internal.neuralRerankModel.getValue() }.coerceAtLeast(0)
                            MaterialAlertDialogBuilder(context)
                                .setTitle(R.string.neural_rerank_model)
                                .setSingleChoiceItems(labels, checked) { dialog, which ->
                                    val chosen = models[which]
                                    internal.neuralRerankModel.setValue(chosen.id)
                                    NeuralContextReranker.get(context).unload()
                                    refreshNeuralRerankSummaries(context)
                                    dialog.dismiss()
                                }
                                .setNegativeButton(android.R.string.cancel, null)
                                .show()
                            true
                        }
                    }.also { addPreference(it) }
                    neuralDownloadPref = Preference(context).apply {
                        key = "neural_rerank_download"
                        isPersistent = false
                        isIconSpaceReserved = false
                        isSingleLineTitle = false
                        setTitle(R.string.neural_rerank_download)
                        setOnPreferenceClickListener {
                            startNeuralModelDownload(context)
                            true
                        }
                    }.also { addPreference(it) }
                    addPreference(Preference(context).apply {
                        key = "neural_rerank_import"
                        isPersistent = false
                        isIconSpaceReserved = false
                        isSingleLineTitle = false
                        setTitle(R.string.neural_rerank_import)
                        setSummary(R.string.neural_rerank_import_summary)
                        setOnPreferenceClickListener {
                            importNeuralModelLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                            true
                        }
                    })
                    neuralDeletePref = Preference(context).apply {
                        key = "neural_rerank_delete"
                        isPersistent = false
                        isIconSpaceReserved = false
                        isSingleLineTitle = false
                        setTitle(R.string.neural_rerank_delete)
                        setSummary(R.string.neural_rerank_delete_summary)
                        setOnPreferenceClickListener {
                            NeuralRerankModelStore.get(context).deleteAll()
                            NeuralContextReranker.get(context).unload()
                            refreshNeuralRerankSummaries(context)
                            Toast.makeText(context, R.string.neural_rerank_deleted, Toast.LENGTH_SHORT).show()
                            true
                        }
                    }.also { addPreference(it) }
                    refreshNeuralRerankSummaries(context)
                    }
                }
            }
        }
        if (args.id == SettingsGroupSpecs.ID_SCHEME) {
            schemeSelection = SchemeSelectionPreferences(preferenceScreen, viewModel.rimeSettings)
        } else {
            rimeSwitches = findPreference<PreferenceCategory>("rime_switches")?.let {
                RimeSwitchPreferences(it, viewModel.rimeSettings)
            }
        }
    }

    /**
     * 搜索跳转的滚动定位。
     *
     * 本页不是 `ManagedPreferenceFragment` 的子类（它不持有 provider），
     * 所以不会自动接入，需要像 `KeyboardModesFragment` 那样手工调用。
     * 放在 `onViewCreated`（super 之后）：`onCreatePreferences` 执行时 `listView`
     * 还可能为空。
     */
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // The preference screen survives a child-page round trip; reuse its existing widgets.
        if (rimeSwitches == null && args.id != SettingsGroupSpecs.ID_SCHEME) rimeSwitches = findPreference<PreferenceCategory>("rime_switches")?.let {
            RimeSwitchPreferences(it, viewModel.rimeSettings)
        }
        schemeSelection?.bind(viewLifecycleOwner)
        rimeSwitches?.bind(viewLifecycleOwner)
        scrollToPendingPreference(viewModel)
    }

    override fun onDestroyView() {
        schemeSelection?.dispose()
        rimeSwitches = null
        neuralModelPref = null
        neuralDownloadPref = null
        neuralDeletePref = null
        super.onDestroyView()
    }

    private fun launch(action: SettingsGroupAction) = when (action) {
        is SettingsGroupAction.Route -> navigateWithAnim(action.route)
        is SettingsGroupAction.Launch ->
            startActivity(Intent(requireContext(), action.activityClass))
    }
}
