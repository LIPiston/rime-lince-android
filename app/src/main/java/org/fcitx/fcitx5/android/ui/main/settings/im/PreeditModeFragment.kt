/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.im

import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.ui.main.settings.FcitxPreferenceFragment

/** The same engine option and persistence as before, with one editable destination. */
class PreeditModeFragment : FcitxPreferenceFragment() {
    override fun getPageTitle() = getString(R.string.direct_rime_preedit_mode)
    override suspend fun obtainConfig(fcitx: FcitxAPI) =
        PreeditModeConfig.filter(fcitx.getImConfig("rime"), onlyPreedit = true)

    override suspend fun saveConfig(fcitx: FcitxAPI, newConfig: RawConfig) {
        fcitx.setImConfig("rime", newConfig)
    }
}

internal object PreeditModeConfig {
    fun filter(raw: RawConfig, onlyPreedit: Boolean): RawConfig {
        // Copy the descriptor instead of mutating an engine-owned or cached tree.
        fun copy(node: RawConfig): RawConfig = node.copy(subItems = node.subItems?.map(::copy)?.toTypedArray())
        return copy(raw).apply {
            findByName("cfg")?.let { cfg ->
                cfg.subItems = cfg.subItems?.filter { (it.name == "PreeditMode") == onlyPreedit }?.toTypedArray()
            }
            findByName("desc")?.subItems?.forEach { group ->
                group.subItems = group.subItems?.filter { (it.name == "PreeditMode") == onlyPreedit }?.toTypedArray()
            }
        }
    }
}
