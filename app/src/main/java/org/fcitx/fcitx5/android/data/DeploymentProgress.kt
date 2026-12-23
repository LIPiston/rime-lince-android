/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class DeploymentStage { PREPARE, APPLY, COMPILE, VERIFY, RESTORE, DONE, FAILED }

/** Published only from the serialized engine owner. A newly attached keyboard sees the current step. */
internal object DeploymentProgress {
    private val current = MutableStateFlow<DeploymentStage?>(null)
    val stage = current.asStateFlow()

    fun report(step: DeploymentStage) { current.value = step }

    fun <T> track(block: () -> T): T {
        val previous = current.value
        var success = false
        try {
            return block().also { success = true }
        } finally {
            if (current.value != previous) {
                current.value = if (!success || current.value == DeploymentStage.RESTORE) {
                    DeploymentStage.FAILED
                } else DeploymentStage.DONE
            }
        }
    }
}
