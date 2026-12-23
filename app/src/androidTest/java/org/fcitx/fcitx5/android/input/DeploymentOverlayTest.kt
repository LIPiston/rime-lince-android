/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input

import androidx.constraintlayout.widget.ConstraintLayout
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.data.DeploymentProgress
import org.fcitx.fcitx5.android.data.DeploymentStage
import org.junit.Assert.*
import org.junit.Test

class DeploymentOverlayTest {
    @Test fun overlayIsTransientAndResumesAfterReattachment() = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val host = ConstraintLayout(InstrumentationRegistry.getInstrumentation().targetContext)
            var observer = launch(Dispatchers.Main.immediate) { host.observeDeployment() }
            try {
                assertEquals(0, host.childCount)
                DeploymentProgress.report(DeploymentStage.COMPILE)
                assertTrue(host.getChildAt(0).isClickable)
                observer.cancelAndJoin()
                assertEquals(0, host.childCount)
                observer = launch(Dispatchers.Main.immediate) { host.observeDeployment() }
                assertEquals(1, host.childCount)
                DeploymentProgress.report(DeploymentStage.DONE)
                DeploymentProgress.report(DeploymentStage.PREPARE)
                delay(400)
                assertEquals(1, host.childCount)
                assertTrue(host.getChildAt(0).isClickable)
                DeploymentProgress.report(DeploymentStage.FAILED)
                delay(500)
                assertEquals(0, host.childCount)
            } finally {
                observer.cancelAndJoin()
                DeploymentProgress.report(DeploymentStage.DONE)
            }
        }
    }
}
