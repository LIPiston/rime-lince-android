/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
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
import org.fcitx.fcitx5.android.ui.main.settings.search.scrollToPendingPreference

/**
 * Dedicated settings page for the optional on-device ONNX neural context reranker.
 * Mirrors [LinceInputSettingsFragment] ("grammar") so model management lives on its own page.
 */
class NeuralRerankSettingsFragment : PaddingPreferenceFragment() {

    private val viewModel: MainViewModel by activityViewModels()
    private var modelPref: Preference? = null
    private var downloadPref: Preference? = null
    private var deletePref: Preference? = null
    private var sourcePref: Preference? = null
    private var downloading = false

    private val importModelLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val ctx = context ?: return@registerForActivityResult
        if (uri == null) return@registerForActivityResult
        Toast.makeText(ctx, R.string.neural_rerank_importing, Toast.LENGTH_SHORT).show()
        val appCtx = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val expectedId = AppPrefs.getInstance().internal.neuralRerankModel.getValue()
                appCtx.contentResolver.openInputStream(uri)?.use { stream ->
                    NeuralRerankModelStore.get(appCtx).importBundleZip(stream, expectedModelId = expectedId)
                } ?: NeuralRerankModelStore.InstallResult.Failure("无法读取所选文件")
            }
            val uiCtx = context ?: appCtx
            when (result) {
                is NeuralRerankModelStore.InstallResult.Success -> {
                    val spec = result.installed.spec
                    AppPrefs.getInstance().internal.neuralRerankModel.setValue(spec.id)
                    NeuralContextReranker.get(appCtx).unload()
                    refreshSummaries(uiCtx)
                    Toast.makeText(
                        uiCtx,
                        uiCtx.getString(R.string.neural_rerank_import_ok, spec.displayName),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                is NeuralRerankModelStore.InstallResult.Failure -> {
                    Toast.makeText(
                        uiCtx,
                        uiCtx.getString(R.string.neural_rerank_import_fail, result.reason),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx).apply {
            if (!NeuralContextReranker.isRuntimeSupported()) {
                addPreference(Preference(ctx).apply {
                    key = "neural_rerank_unsupported"
                    isPersistent = false
                    isIconSpaceReserved = false
                    isSingleLineTitle = false
                    isSelectable = false
                    setTitle(R.string.neural_rerank_page_title)
                    setSummary(R.string.neural_rerank_unsupported)
                })
                return@apply
            }

            val internal = AppPrefs.getInstance().internal
            // Let attachment read the persisted value; a non-persistent switch would reset on visit.
            addPreference(ManagedPreferenceUi.Switch(
                R.string.neural_rerank_enabled,
                internal.neuralRerankEnabled.key,
                internal.neuralRerankEnabled.defaultValue,
                R.string.neural_rerank_summary,
            ).createUi(ctx))

            addPreference(PreferenceCategory(ctx).apply {
                key = "neural_rerank_model_category"
                setTitle(R.string.neural_rerank_model_category)
                isIconSpaceReserved = false
            })

            modelPref = Preference(ctx).apply {
                key = "neural_rerank_model_selector"
                isPersistent = false
                isIconSpaceReserved = false
                isSingleLineTitle = false
                setTitle(R.string.neural_rerank_model)
                setOnPreferenceClickListener {
                    val store = NeuralRerankModelStore.get(ctx)
                    val models = NeuralRerankModelCatalog.ALL
                    val labels = models.map { spec ->
                        val status = if (store.isInstalled(spec.id)) {
                            getString(R.string.neural_rerank_model_installed)
                        } else {
                            getString(R.string.neural_rerank_model_missing)
                        }
                        "${spec.displayName} · $status"
                    }.toTypedArray()
                    val checked = models
                        .indexOfFirst { it.id == internal.neuralRerankModel.getValue() }
                        .coerceAtLeast(0)
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle(R.string.neural_rerank_model)
                        .setSingleChoiceItems(labels, checked) { dialog, which ->
                            val chosen = models[which]
                            internal.neuralRerankModel.setValue(chosen.id)
                            NeuralContextReranker.get(ctx).unload()
                            refreshSummaries(ctx)
                            dialog.dismiss()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    true
                }
            }.also { addPreference(it) }

            downloadPref = Preference(ctx).apply {
                key = "neural_rerank_download"
                isPersistent = false
                isIconSpaceReserved = false
                isSingleLineTitle = false
                setTitle(R.string.neural_rerank_download)
                setOnPreferenceClickListener {
                    startDownload(ctx)
                    true
                }
            }.also { addPreference(it) }

            addPreference(Preference(ctx).apply {
                key = "neural_rerank_import"
                isPersistent = false
                isIconSpaceReserved = false
                isSingleLineTitle = false
                setTitle(R.string.neural_rerank_import)
                setSummary(R.string.neural_rerank_import_summary)
                setOnPreferenceClickListener {
                    importModelLauncher.launch(arrayOf("application/zip", "application/octet-stream"))
                    true
                }
            })

            deletePref = Preference(ctx).apply {
                key = "neural_rerank_delete"
                isPersistent = false
                isIconSpaceReserved = false
                isSingleLineTitle = false
                setTitle(R.string.neural_rerank_delete)
                setSummary(R.string.neural_rerank_delete_summary)
                setOnPreferenceClickListener {
                    NeuralRerankModelStore.get(ctx).deleteAll()
                    NeuralContextReranker.get(ctx).unload()
                    refreshSummaries(ctx)
                    Toast.makeText(ctx, R.string.neural_rerank_deleted, Toast.LENGTH_SHORT).show()
                    true
                }
            }.also { addPreference(it) }

            addPreference(PreferenceCategory(ctx).apply {
                key = "neural_rerank_info_category"
                setTitle(R.string.neural_rerank_info_category)
                isIconSpaceReserved = false
            })

            sourcePref = Preference(ctx).apply {
                key = "neural_rerank_source"
                isPersistent = false
                isIconSpaceReserved = false
                isSingleLineTitle = false
                setTitle(R.string.neural_rerank_source)
                setOnPreferenceClickListener {
                    val releaseUrl =
                        "https://github.com/LIPiston/chinese-ime-tiny-rerank/releases/tag/${NeuralRerankModelCatalog.RELEASE_TAG}"
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(releaseUrl)))
                    }
                    true
                }
            }.also { addPreference(it) }

            refreshSummaries(ctx)
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        scrollToPendingPreference(viewModel)
    }

    override fun onDestroyView() {
        modelPref = null
        downloadPref = null
        deletePref = null
        sourcePref = null
        super.onDestroyView()
    }

    private fun refreshSummaries(ctx: Context) {
        val store = NeuralRerankModelStore.get(ctx)
        val current = NeuralRerankModelCatalog.byId(AppPrefs.getInstance().internal.neuralRerankModel.getValue())
        val installed = store.isInstalled(current.id)
        val status = if (installed) {
            ctx.getString(R.string.neural_rerank_model_installed)
        } else {
            ctx.getString(R.string.neural_rerank_model_missing)
        }
        modelPref?.summary = "${current.displayName} · $status"
        downloadPref?.apply {
            isEnabled = !downloading && !installed && current.downloadUrl.isNotBlank()
            summary = when {
                downloading -> ctx.getString(R.string.neural_rerank_downloading)
                installed -> ctx.getString(R.string.neural_rerank_download_installed_summary)
                else -> ctx.getString(R.string.neural_rerank_download_summary)
            }
        }
        val anyInstalled = NeuralRerankModelCatalog.ALL.any { store.isInstalled(it.id) }
        deletePref?.isEnabled = !downloading && anyInstalled
        sourcePref?.summary = ctx.getString(
            R.string.neural_rerank_source_summary,
            NeuralRerankModelCatalog.RELEASE_TAG,
            current.license,
        )
    }

    private fun startDownload(ctx: Context) {
        if (downloading) return
        val spec = NeuralRerankModelCatalog.byId(AppPrefs.getInstance().internal.neuralRerankModel.getValue())
        downloading = true
        refreshSummaries(ctx)
        Toast.makeText(ctx, R.string.neural_rerank_downloading, Toast.LENGTH_SHORT).show()
        val appCtx = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                NeuralRerankModelStore.get(appCtx).downloadModel(spec)
            }
            downloading = false
            val uiCtx = context ?: appCtx
            when (result) {
                is NeuralRerankModelStore.InstallResult.Success -> {
                    NeuralContextReranker.get(appCtx).unload()
                    refreshSummaries(uiCtx)
                    Toast.makeText(
                        uiCtx,
                        uiCtx.getString(R.string.neural_rerank_download_ok, result.installed.spec.displayName),
                        Toast.LENGTH_LONG,
                    ).show()
                }
                is NeuralRerankModelStore.InstallResult.Failure -> {
                    refreshSummaries(uiCtx)
                    Toast.makeText(
                        uiCtx,
                        uiCtx.getString(R.string.neural_rerank_download_fail, result.reason),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }
}
