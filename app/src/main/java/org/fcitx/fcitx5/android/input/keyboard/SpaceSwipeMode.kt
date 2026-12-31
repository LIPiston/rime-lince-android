/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.keyboard

/**
 * 空格键划动手势的归属判定。
 *
 * 空格键是唯一一个手势语义被设置开关接管的键，两种模式互斥：
 *
 * 1. **光标模式**——「划动空格键以移动光标」（`spaceSwipeMoveCursor`）开启：横向/纵向
 *    划动移动光标，按键自身配置的划动动作不生效。
 * 2. **划动动作模式**——开关关闭且按键配了划动动作：划动触发该动作。
 *
 * 两者都不成立时不参与划动手势（保持 `swipeEnabled = false`），这样手指在空格键上
 * 移动不会取消长按——语音输入的「按住说话」依赖长按判定，误取消会让录音半途中断。
 *
 * 抽成纯函数是为了让这条优先级规则可以被单元测试直接覆盖：它是本功能里最容易在
 * 后续改动中被改反的一处，而 `BaseKeyboard` 依赖 `AppPrefs`/`Context`，无法在 JVM
 * 测试里构造。
 */
internal fun resolveSpaceSwipeEnabled(
    cursorSwipeEnabled: Boolean,
    swipeAction: MacroAction?
): Boolean = cursorSwipeEnabled || swipeAction != null

/**
 * 空格键光标模式横向每格位移（dp）。
 *
 * 比退格键等选择类手势的 10dp 大一档：10dp 一格时手指在手机上随便一划就是 5–6 个字，
 * 用户想挪两三个字极易冲过头；放大到 16dp 后同样的手部过冲只多出不到一个字。起步不足
 * 一格的小幅拖动由 `CustomGestureView.commitSwipeStepIfPending` 在抬手时补算一格，
 * 不影响「只想挪一个字」。
 */
internal const val SPACE_CURSOR_SWIPE_THRESHOLD_DP = 16f

/** 普通输入键（含空格键两种模式）纵向划动阈值（dp）。 */
internal const val INPUT_SWIPE_THRESHOLD_DP = 36f

/** 关闭某方向划动时使用的阈值（dp），实际效果等同禁用。 */
internal const val DISABLED_SWIPE_THRESHOLD_DP = 800f

internal data class SpaceSwipeThresholdsDp(val x: Float, val y: Float)

/**
 * 空格键两种模式的两轴阈值（dp）。
 *
 * 光标模式：横向保留 16dp 的逐字手感；纵向与常规输入键一致用 36dp，避免按压空格时
 * 轻微上下抖动误触发光标上/下移动。划动动作模式：横向禁用，纵向同样用 36dp。
 */
internal fun resolveSpaceSwipeThresholdsDp(cursorSwipeEnabled: Boolean): SpaceSwipeThresholdsDp =
    if (cursorSwipeEnabled) {
        SpaceSwipeThresholdsDp(SPACE_CURSOR_SWIPE_THRESHOLD_DP, INPUT_SWIPE_THRESHOLD_DP)
    } else {
        SpaceSwipeThresholdsDp(DISABLED_SWIPE_THRESHOLD_DP, INPUT_SWIPE_THRESHOLD_DP)
    }
