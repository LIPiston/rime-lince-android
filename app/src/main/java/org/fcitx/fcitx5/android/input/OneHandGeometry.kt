/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import kotlin.math.roundToInt

/** Docked widths are relative to the current IME container, including split-screen windows. */
internal object OneHandGeometry {
    /**
     * 单手停靠模式的高度缩放下限。
     *
     * 默认 0.8 宽度对应 0.82 高度，纵横比与全宽时基本一致；继续拖窄时高度不再无限缩小，
     * 避免 180dp 极限宽度下键帽过矮难以点击。
     */
    const val MIN_HEIGHT_SCALE = 0.82f

    /** 单手停靠模式的横向间隙缩放下限，与 BaseKeyboard 的 `setHorizontalGapScale` 钳位一致。 */
    const val MIN_GAP_SCALE = 0.5f

    fun width(container: Int, minimum: Int, ratio: Float, legacyPixels: Int = 0): Int {
        val available = container.coerceAtLeast(1)
        val desired = when {
            ratio.isFinite() && ratio > 0f -> (available * ratio.coerceAtMost(1f)).toInt()
            legacyPixels > 0 -> legacyPixels
            else -> (available * .8f).toInt()
        }
        return desired.coerceIn(minimum.coerceIn(1, available), available)
    }

    /** 单手宽度占容器宽度的比例；非法/零尺寸按全宽处理，避免把键盘压成全宽以外的异常比例。 */
    fun widthScale(width: Int, container: Int): Float {
        if (width <= 0 || container <= 0) return 1f
        return (width.toFloat() / container.toFloat()).coerceIn(0f, 1f)
    }

    /** 单手停靠模式的键盘高度缩放，按宽度比例有界联动。 */
    fun dockedHeightScale(width: Int, container: Int): Float =
        widthScale(width, container).coerceIn(MIN_HEIGHT_SCALE, 1f)

    /** 单手停靠模式的横向间隙缩放，按宽度比例有界联动。 */
    fun dockedGapScale(width: Int, container: Int): Float =
        widthScale(width, container).coerceIn(MIN_GAP_SCALE, 1f)

    /**
     * 计算停靠键盘目标高度。仅单手停靠模式缩放，其它形态与非法尺寸保持 [baseHeight] 不变。
     */
    fun dockedHeight(baseHeight: Int, oneHandWidth: Int, containerWidth: Int, oneHand: Boolean): Int {
        if (baseHeight <= 0) return baseHeight.coerceAtLeast(0)
        if (!oneHand) return baseHeight
        val scaled = (baseHeight * dockedHeightScale(oneHandWidth, containerWidth)).roundToInt()
        return scaled.coerceIn(1, baseHeight)
    }
}
