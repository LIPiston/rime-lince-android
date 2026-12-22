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
                addPreference("Fcitx5 Android", "Android 前端来源；纠错研究参考其拼音调用链") {
                    open("https://github.com/fcitx5-android/fcitx5-android")
                }
                addPreference("libime / Fcitx5 Chinese addons", "参考音节邻键映射与解码路径中的纠错标记") {
                    open("https://github.com/fcitx/libime")
                }
                addPreference("fxliang", "感谢 fxliang 对 Android 前端的开发与维护") {
                    open("https://github.com/fxliang/fcitx5-android")
                }
                addPreference("中州鹅作者 SandyYuR", "感谢中州鹅作者提供前端改进与 Rime 直连实现") {
                    open(Const.upstreamRepo)
                }
                addPreference("CJIME", "参考原始、模糊与纠错读音的区分、邻键几何和有界搜索") {
                    open("https://github.com/onlyjco/CJIME")
                }
                addPreference("CyIME", "参考全拼纠错思路及 14 键编码与滑动约定；中文纠错对照见 CJIME") {
                    open("https://github.com/Cyletix/CyIME")
                }
                addPreference("清简 / qingjian", "参考中文解码与编辑代价的联合评分、合法拼音及原始路径处理") {
                    open("https://github.com/qingjian-team/qingjian")
                }
                addPreference("LatinIME", "参考纠错建议展示与自动接受的区分") {
                    open("https://github.com/LineageOS/android_packages_inputmethods_LatinIME")
                }
                addPreference("CHIME · IJCAI 2011", "参考键盘噪声下的拼音与中文联合解码思路；未移植模型或数据") {
                    open("https://www.ijcai.org/Abstract/11/424")
                }
                addPreference("KNPTC", "参考键盘邻键噪声与拼音纠错结合的研究；未移植模型或数据") {
                    open("https://arxiv.org/abs/1805.00741")
                }
                addPreference("ACL 2014 · 联合图模型", "参考键盘噪声、拼音切分与中文解释的联合建模；未移植模型或数据") {
                    open("https://aclanthology.org/P14-1142/")
                }
                addPreference("完整致谢与参考说明", "查看来源、参考范围及许可；纠错研究未复制上述项目的代码或数据") {
                    LicenseNoticeViewer(requireContext()).showAsset("bundled/project-licenses/CREDITS.zh-CN.md")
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
