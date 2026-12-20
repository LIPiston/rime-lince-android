/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.update.UpdateCheckActivity
import org.fcitx.fcitx5.android.ui.main.update.UpdateRepository
import org.fcitx.fcitx5.android.utils.Const
import org.fcitx.fcitx5.android.utils.addCategory
import org.fcitx.fcitx5.android.utils.addPreference
import org.fcitx.fcitx5.android.utils.formatDateTime
import org.fcitx.fcitx5.android.utils.navigateWithAnim
import org.fcitx.fcitx5.android.utils.setup
import timber.log.Timber

class AboutFragment : PaddingPreferenceFragment() {
    private fun open(url: String) = startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    private fun openUpdater() = startActivity(Intent(requireContext(), UpdateCheckActivity::class.java))

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
            addPreference(Preference(context).apply {
                setup(getString(R.string.direct_rime_app_name), getString(R.string.direct_rime_about_description))
                layoutResource = R.layout.preference_about_header
                setIcon(R.mipmap.ic_launcher_round)
                isSelectable = false
            })
            addPreference(R.string.direct_rime_about_engine, R.string.direct_rime_about_engine_summary) {
                open("https://github.com/rime/librime")
            }
            addPreference("作者", "LIPiston · 点击前往 GitHub 主页") {
                open("https://github.com/LIPiston")
            }
            if (Const.appUpdatesEnabled) addPreference(R.string.direct_rime_about_builds, R.string.direct_rime_about_builds_summary) {
                openUpdater()
            }
            addCategory(R.string.version) {
                addPreference(Preference(context).apply {
                    key = "current_version"
                    setup(getString(R.string.current_version), Const.versionName) {}
                })
                addPreference(R.string.direct_rime_about_package, BuildConfig.APPLICATION_ID)
                addPreference(R.string.build_git_hash, BuildConfig.BUILD_GIT_HASH) {
                    LicenseNoticeViewer(requireContext()).showAsset(LicenseNoticeViewer.SOURCE_DELIVERY)
                }
                addPreference(R.string.build_time, formatDateTime(BuildConfig.BUILD_TIME))
            }
            addCategory(R.string.source_code) {
                addPreference("猞猁拼音 Android", "LIPiston/rime-lince-android · Android 源码与发行说明") { open(Const.githubRepo) }
                addPreference("猞猁拼音 / rime-lince", "LIPiston/rime-lince · GPL-3.0-only 与逐项数据许可") {
                    open("https://github.com/LIPiston/rime-lince")
                }
                addPreference("雾凇拼音 / rime-ice", "iDvel/rime-ice · GPL-3.0-only 与逐项数据许可") {
                    open("https://github.com/iDvel/rime-ice")
                }
                addPreference("Fcitx5 for Android", "fcitx5-android/fcitx5-android · LGPL-2.1-or-later") {
                    open("https://github.com/fcitx5-android/fcitx5-android")
                }
                addPreference("fxliang / fcitx5-android", "fxliang/fcitx5-android · LGPL-2.1-or-later") {
                    open("https://github.com/fxliang/fcitx5-android")
                }
                addPreference("中州鹅 / Zhongzhou-Goose", "SandyYuR/Zhongzhou-Goose · LGPL-2.1-or-later") {
                    open(Const.upstreamRepo)
                }
                addPreference("Android 修改源码", "查看本次修改源码的交付状态与获取说明") {
                    LicenseNoticeViewer(requireContext()).showAsset(LicenseNoticeViewer.SOURCE_DELIVERY)
                }
                addPreference(R.string.privacy_policy, R.string.direct_rime_about_privacy_summary) {
                    val path = LicenseNoticeViewer.PRIVACY_POLICY
                    val text = context.assets.open(path).bufferedReader().use { it.readText() }
                    LicenseNoticeViewer(context).showText(getString(R.string.privacy_policy), text, path, markdown = true)
                }
                addPreference(R.string.license, Const.licenseSpdxId) { open(Const.licenseUrl) }
                addPreference(R.string.open_source_licenses, R.string.licenses_of_third_party_libraries) {
                    navigateWithAnim(SettingsRoute.License)
                }
            }
            addCategory(R.string.direct_rime_about_credits) {
                addPreference("Fcitx5Android", "感谢 Fcitx5 for Android 作者与贡献者提供 Android 前端") {
                    open("https://github.com/fcitx5-android/fcitx5-android")
                }
                addPreference("fxliang", "感谢 fxliang 对 Android 前端的开发与维护") {
                    open("https://github.com/fxliang/fcitx5-android")
                }
                addPreference("中州鹅作者 SandyYuR", "感谢中州鹅作者提供前端改进与 Rime 直连实现") {
                    open(Const.upstreamRepo)
                }
                addPreference("CyIME", "感谢作者与贡献者，自动纠错参考了其全拼纠错思路") {
                    open("https://github.com/Cyletix/CyIME")
                }
                addPreference("所有社区维护者", "感谢相关项目的所有社区维护者、贡献者与用户")
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!Const.appUpdatesEnabled) return
        val versionPreference = findPreference<Preference>("current_version") ?: return
        val context = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val latest = UpdateRepository.fetchLatestRelease(context)
                val versionFallback = latest.assets.firstOrNull()?.name ?: latest.releaseName
                versionPreference.summary = if (UpdateRepository.isNewerVersion(
                        latest.tagName, Const.versionName, latest.publishedAt,
                        BuildConfig.BUILD_TIME, versionFallback
                    )) {
                    val versionFromAsset = Regex("""([\w.]+-\d+-g[0-9a-fA-F]+)""")
                        .find(versionFallback)?.value
                    context.getString(R.string.about_current_version_new_available,
                        Const.versionName, versionFromAsset ?: latest.tagName)
                } else {
                    Const.versionName
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Failed to check latest version on About page")
                versionPreference.summary = Const.versionName
            }
        }
    }
}
