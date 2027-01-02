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
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onSubscription
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxEvent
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

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            val spec = this@SettingsGroupFragment.spec ?: return@apply
            var activeSection: Int? = null
            spec.entries(requireContext()).forEach { entry ->
                if (entry.sectionTitle != null && entry.sectionTitle != activeSection) {
                    addPreference(PreferenceCategory(context).apply {
                        title = getString(entry.sectionTitle)
                        isIconSpaceReserved = false
                    })
                    if (spec.id == SettingsGroupSpecs.ID_INPUT && entry.sectionTitle == R.string.lince_input_correction) {
                        val keyboard = AppPrefs.getInstance().keyboard
                        addPreference(keyboard.managedPreferencesUi.single {
                            it.key == keyboard.autoCorrection.key
                        }.createUi(context))
                        val scored = AppPrefs.getInstance().internal.scoredLatticeEnabled
                        addPreference(ManagedPreferenceUi.Switch(
                            R.string.scored_correction_enabled, scored.key, scored.defaultValue,
                            R.string.scored_correction_summary,
                        ).createUi(context).apply {
                            isVisible = false
                        })
                    }
                    activeSection = entry.sectionTitle
                }
                addPreference(EntryPreference(context, entry.singleLineSummary).apply {
                    if (entry.title == R.string.lince_fuzzy_settings) key = "lince_fuzzy_settings"
                    setup(getString(entry.title), entry.summary?.let(::getString), entry.icon) {
                        launch(entry.action)
                    }
                    widgetLayoutResource = R.layout.preference_settings_navigation
                })
                if (spec.id == SettingsGroupSpecs.ID_AI && entry.title == R.string.lince_model_title) {
                    addPreference(PreferenceCategory(context).apply {
                        setTitle(R.string.personal_context_preference_category)
                        isIconSpaceReserved = false
                    })
                    addPreference(Preference(context).apply {
                        key = "personal_context_preference_info"
                        isPersistent = false
                        isSelectable = false
                        isIconSpaceReserved = false
                        summary = getString(R.string.personal_context_preference_summary)
                    })
                    addPreference(Preference(context).apply {
                        key = "personal_context_preference_clear"
                        isPersistent = false
                        isIconSpaceReserved = false
                        isSingleLineTitle = false
                        setTitle(R.string.personal_context_preference_clear)
                        setSummary(R.string.personal_context_preference_clear_summary)
                        setOnPreferenceClickListener {
                            MaterialAlertDialogBuilder(requireContext())
                                .setTitle(R.string.personal_context_preference_clear)
                                .setMessage(R.string.personal_context_preference_clear_confirm)
                                .setNegativeButton(android.R.string.cancel, null)
                                .setPositiveButton(android.R.string.ok) { _, _ ->
                                    org.fcitx.fcitx5.android.core.PersonalContextPreferenceStore.get(context).clear()
                                    Toast.makeText(
                                        context,
                                        R.string.personal_context_preference_cleared,
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }.show()
                            true
                        }
                    })
                }
            }
        }
        if (args.id == SettingsGroupSpecs.ID_AI) {
            val option = AppPrefs.getInstance().internal.predictionLearningEnabled
            preferenceScreen.addPreference(PreferenceCategory(requireContext()).apply {
                setTitle(R.string.prediction_learning_category)
                isIconSpaceReserved = false
            })
            preferenceScreen.addPreference(ManagedPreferenceUi.Switch(
                R.string.prediction_learning_enabled, option.key, option.defaultValue,
                R.string.prediction_learning_summary,
            ).createUi(requireContext()))
            preferenceScreen.addPreference(Preference(requireContext()).apply {
                key = "prediction_learning_clear"
                isPersistent = false
                isIconSpaceReserved = false
                setTitle(R.string.prediction_learning_clear)
                setSummary(R.string.prediction_learning_clear_summary)
                setOnPreferenceClickListener {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.prediction_learning_clear)
                        .setMessage(R.string.prediction_learning_clear_confirm)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            viewLifecycleOwner.lifecycleScope.launch {
                                val cleared = try { viewModel.fcitx.runOnReady { clearPredictionLearning() } }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { false }
                                context?.let { Toast.makeText(it,
                                    if (cleared) R.string.prediction_learning_cleared else R.string.prediction_learning_clear_failed,
                                    Toast.LENGTH_LONG).show() }
                            }
                        }.show()
                    true
                }
            })
        }
        if (args.id == SettingsGroupSpecs.ID_AI) {
            val option = AppPrefs.getInstance().internal.spatialTouchEnabled
            preferenceScreen.addPreference(PreferenceCategory(requireContext()).apply {
                setTitle(R.string.spatial_touch_category)
                isIconSpaceReserved = false
            })
            preferenceScreen.addPreference(ManagedPreferenceUi.Switch(
                R.string.spatial_touch_enabled, option.key, option.defaultValue,
                R.string.spatial_touch_summary,
            ).createUi(requireContext()))
            preferenceScreen.addPreference(Preference(requireContext()).apply {
                key = "spatial_touch_clear"
                isPersistent = false
                isIconSpaceReserved = false
                setTitle(R.string.spatial_touch_clear)
                setSummary(R.string.spatial_touch_clear_summary)
                setOnPreferenceClickListener {
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.spatial_touch_clear)
                        .setMessage(R.string.spatial_touch_clear_confirm)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            viewLifecycleOwner.lifecycleScope.launch {
                                val cleared = try { viewModel.fcitx.runOnReady { clearSpatialModelAndAwait() } }
                                catch (cancelled: CancellationException) { throw cancelled }
                                catch (_: Exception) { false }
                                context?.let { Toast.makeText(it,
                                    if (cleared) R.string.spatial_touch_cleared else R.string.spatial_touch_clear_failed,
                                    Toast.LENGTH_LONG).show() }
                            }
                        }.show()
                    true
                }
            })
        }
        if (args.id == SettingsGroupSpecs.ID_SCHEME) {
            schemeSelection = SchemeSelectionPreferences(preferenceScreen, viewModel.rimeSettings)
            val switches = PreferenceCategory(requireContext()).apply {
                key = "rime_switches"
                setTitle(R.string.rime_switches_title)
                isIconSpaceReserved = false
            }
            preferenceScreen.addPreference(switches)
            rimeSwitches = RimeSwitchPreferences(switches, viewModel.rimeSettings)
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
        if (rimeSwitches == null && args.id == SettingsGroupSpecs.ID_SCHEME) rimeSwitches = findPreference<PreferenceCategory>("rime_switches")?.let {
            RimeSwitchPreferences(it, viewModel.rimeSettings)
        }
        schemeSelection?.bind(viewLifecycleOwner)
        rimeSwitches?.bind(viewLifecycleOwner)
        if (args.id == SettingsGroupSpecs.ID_INPUT) bindScoredCorrection()
        scrollToPendingPreference(viewModel)
    }

    private fun bindScoredCorrection() {
        val option = findPreference<Preference>(AppPrefs.getInstance().internal.scoredLatticeEnabled.key)
            ?: return
        // Preference dependency lookup requires both preferences to be attached to the
        // screen; bind after the complete screen has been assembled.
        option.dependency = AppPrefs.getInstance().keyboard.autoCorrection.key
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.fcitx.runImmediately { eventFlow }
                    .onSubscription { emit(FcitxEvent.ReadyEvent()) }
                    .filter { event ->
                        event is FcitxEvent.ReadyEvent || event is FcitxEvent.RimeSettingsEvent
                    }
                    .collectLatest { event ->
                        option.isVisible = false
                        if (event is FcitxEvent.RimeSettingsEvent && !event.data) return@collectLatest
                        option.isVisible = try {
                            viewModel.fcitx.runOnReady { supportsScoredCorrection() }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                    }
            }
        }
    }

    override fun onDestroyView() {
        schemeSelection?.dispose()
        rimeSwitches = null
        super.onDestroyView()
    }

    private fun launch(action: SettingsGroupAction) = when (action) {
        is SettingsGroupAction.Route -> navigateWithAnim(action.route)
        is SettingsGroupAction.Launch ->
            startActivity(Intent(requireContext(), action.activityClass))
    }
}
