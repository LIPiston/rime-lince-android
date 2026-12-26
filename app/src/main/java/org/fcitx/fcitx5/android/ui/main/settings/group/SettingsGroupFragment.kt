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
import androidx.fragment.app.activityViewModels
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceViewHolder
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.MainViewModel
import org.fcitx.fcitx5.android.ui.main.modified.MySwitchPreference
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
                    addPreference(MySwitchPreference(context).apply {
                        key = "context_pair_rerank_enabled"
                        isPersistent = false
                        setDefaultValue(true)
                        isIconSpaceReserved = false
                        isSingleLineTitle = false
                        setTitle(R.string.context_pair_rerank_enabled)
                        setSummary(R.string.context_pair_rerank_summary)
                        val pref = AppPrefs.getInstance().internal.contextPairRerankEnabled
                        isChecked = pref.getValue()
                        setOnPreferenceChangeListener { _, value ->
                            pref.setValue(value == true)
                            true
                        }
                    })
                    addPreference(MySwitchPreference(context).apply {
                        key = "personal_context_preference_enabled"
                        isPersistent = false
                        setDefaultValue(false)
                        isIconSpaceReserved = false
                        isSingleLineTitle = false
                        setTitle(R.string.personal_context_preference_enabled)
                        setSummary(R.string.personal_context_preference_summary)
                        val pref = AppPrefs.getInstance().internal.personalContextPreferenceEnabled
                        isChecked = pref.getValue()
                        setOnPreferenceChangeListener { _, value ->
                            pref.setValue(value == true)
                            true
                        }
                    })
                    addPreference(Preference(context).apply {
                        key = "personal_context_preference_clear"
                        isPersistent = false
                        isIconSpaceReserved = false
                        isSingleLineTitle = false
                        setTitle(R.string.personal_context_preference_clear)
                        setSummary(R.string.personal_context_preference_clear_summary)
                        setOnPreferenceClickListener {
                            org.fcitx.fcitx5.android.core.PersonalContextPreferenceStore.get(context).clear()
                            android.widget.Toast.makeText(
                                context,
                                R.string.personal_context_preference_cleared,
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                            true
                        }
                    })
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
        super.onDestroyView()
    }

    private fun launch(action: SettingsGroupAction) = when (action) {
        is SettingsGroupAction.Route -> navigateWithAnim(action.route)
        is SettingsGroupAction.Launch ->
            startActivity(Intent(requireContext(), action.activityClass))
    }
}
