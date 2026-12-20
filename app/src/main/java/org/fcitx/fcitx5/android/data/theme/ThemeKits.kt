/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.data.theme

import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.input.config.UserConfigFiles

/**
 * 水彩和普蓝的配套布局和操作键形状由用户另行选择。
 */
object ThemeKits {

    data class Kit(
        /** 键盘布局 profile 名，即 `TextKeyboardLayout.<名称>.json` 里的 `<名称>`。 */
        val layoutProfile: String,
        /**
         * 这套主题要求的操作按键形状，对应「使用 Gboard 风格的操作按键」偏好。
         * 为 null 表示这套主题不改动用户的选择。
         */
        val specialKeyOvalShape: Boolean? = null
    )

    private val kits = mapOf(
        "水彩" to Kit(
            layoutProfile = "水彩",
            specialKeyOvalShape = false
        ),
        // 普蓝的操作键使用圆角矩形，默认的胶囊形会让回车与退格变成圆/椭圆。
        "普蓝" to Kit(
            layoutProfile = "普蓝",
            specialKeyOvalShape = false
        )
    )

    /** 该主题的配套资源；为 null 表示它只是一套配色。 */
    fun kitOf(theme: Theme): Kit? = kits[theme.name]

    fun applyLayout(kit: Kit) {
        if (UserConfigFiles.textKeyboardLayoutJson(kit.layoutProfile)?.isFile == true) {
            AppPrefs.getInstance().keyboard.textKeyboardLayoutProfile.setValue(kit.layoutProfile)
        }
        kit.specialKeyOvalShape?.let { ThemeManager.prefs.specialKeyOvalShape.setValue(it) }
    }
}
