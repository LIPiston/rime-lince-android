/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.DeploymentProgress
import org.fcitx.fcitx5.android.data.DeploymentStage
import splitties.dimensions.dp

internal suspend fun ConstraintLayout.observeDeployment(onVisibility: (Boolean) -> Unit = {}) {
    var overlay: DeploymentOverlay? = null
    fun remove() {
        overlay?.let {
            it.animate().cancel()
            removeView(it)
            onVisibility(false)
        }
        overlay = null
    }
    try {
        DeploymentProgress.stage.collect { step ->
            if (step == null) return@collect
            val finished = step == DeploymentStage.DONE || step == DeploymentStage.FAILED
            if (finished && overlay == null) return@collect
            val panel = overlay ?: DeploymentOverlay(context).also {
                overlay = it
                onVisibility(true)
                addView(it, ConstraintLayout.LayoutParams(0, 0).apply {
                    topToTop = 0
                    bottomToBottom = 0
                    startToStart = 0
                    endToEnd = 0
                })
            }
            panel.animate().cancel()
            panel.alpha = 1f
            panel.isClickable = !finished
            panel.showStage(step)
            if (finished) {
                panel.animate().alpha(0f).setDuration(220).withEndAction { remove() }.start()
            }
        }
    } finally {
        remove()
    }
}

internal class DeploymentOverlay(context: android.content.Context) : LinearLayout(context) {
    private val label = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 16f
        gravity = Gravity.CENTER
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val bar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
        val white = ColorStateList.valueOf(Color.WHITE)
        progressTintList = white
        indeterminateTintList = white
        progressBackgroundTintList = ColorStateList.valueOf(0x55ffffff)
        max = 4
    }

    init {
        setBackgroundColor(0xc0000000.toInt())
        orientation = VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(20), 0, dp(20), 0)
        addView(label)
        addView(bar, LayoutParams(dp(220), dp(16)).apply { topMargin = dp(10) })
    }

    fun showStage(step: DeploymentStage) {
        label.setText(when (step) {
            DeploymentStage.PREPARE -> R.string.deployment_prepare
            DeploymentStage.APPLY -> R.string.deployment_apply
            DeploymentStage.COMPILE -> R.string.deployment_compile
            DeploymentStage.VERIFY -> R.string.deployment_verify
            DeploymentStage.RESTORE -> R.string.deployment_restore
            DeploymentStage.DONE -> R.string.deployment_done
            DeploymentStage.FAILED -> R.string.deployment_failed
        })
        bar.isIndeterminate = step == DeploymentStage.COMPILE || step == DeploymentStage.RESTORE
        bar.progress = when (step) {
            DeploymentStage.PREPARE -> 1
            DeploymentStage.APPLY -> 2
            DeploymentStage.VERIFY -> 3
            DeploymentStage.DONE -> 4
            else -> 0
        }
    }
}
