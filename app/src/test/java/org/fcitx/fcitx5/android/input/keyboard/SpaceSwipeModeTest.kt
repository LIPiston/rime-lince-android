/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 空格键划动手势的归属规则。
 *
 * 两种模式互斥且开关优先级更高：
 * - 开关开启 → 光标手势接管，按键配置的划动动作**不生效**；
 * - 开关关闭 → 配了划动动作才接管。
 *
 * 这条优先级是本功能最容易在后续改动中被改反的一处（把开关与动作写成"或"之后
 * 又顺手让动作优先），所以单独钉住。
 */
class SpaceSwipeModeTest {

    private val action = MacroAction(
        listOf(MacroStep.Tap(listOf(KeyRef.Fcitx("Left"))))
    )

    @Test
    fun cursorModeTakesOverEvenWhenSwipeActionConfigured() {
        assertTrue(
            "开关开启时光标手势必须参与，即使按键配了划动动作",
            resolveSpaceSwipeEnabled(cursorSwipeEnabled = true, swipeAction = action)
        )
    }

    @Test
    fun swipeActionTakesOverWhenCursorModeDisabled() {
        assertTrue(
            "开关关闭且配了划动动作时，划动动作必须生效",
            resolveSpaceSwipeEnabled(cursorSwipeEnabled = false, swipeAction = action)
        )
    }

    @Test
    fun cursorModeAloneStillEnablesSwipe() {
        assertTrue(
            "开关开启但没有划动动作时光标手势仍要生效",
            resolveSpaceSwipeEnabled(cursorSwipeEnabled = true, swipeAction = null)
        )
    }

    @Test
    fun neitherModeLeavesSwipeDisabled() {
        assertFalse(
            "开关关闭且没有划动动作时空格键不参与手势，避免滑动取消长按（按住说话）",
            resolveSpaceSwipeEnabled(cursorSwipeEnabled = false, swipeAction = null)
        )
    }

    @Test
    fun cursorModeKeepsHorizontal16dpAndRaisesVerticalTo36dp() {
        val thresholds = resolveSpaceSwipeThresholdsDp(cursorSwipeEnabled = true)
        assertEquals("光标模式横向手感保持 16dp", 16f, thresholds.x, 0f)
        assertEquals("光标模式纵向阈值提高到与常规输入键一致的 36dp", 36f, thresholds.y, 0f)
    }

    @Test
    fun swipeActionModeDisablesHorizontalAndKeepsVertical36dp() {
        val thresholds = resolveSpaceSwipeThresholdsDp(cursorSwipeEnabled = false)
        assertEquals("关闭光标模式后横向划动禁用", 800f, thresholds.x, 0f)
        assertEquals("关闭光标模式后纵向仍为 36dp", 36f, thresholds.y, 0f)
    }
}
