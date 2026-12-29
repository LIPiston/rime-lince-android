/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

class UpdateManifestRaceTest {
    @Test
    fun directFastRouteWinsAndCancelsMirrorCoroutine() = runBlocking {
        val mirrorStarted = CompletableDeferred<Unit>()
        val mirrorCancelled = AtomicBoolean(false)
        val result = UpdateRepository.raceManifestRoutes(listOf(
            suspend { mirrorStarted.await(); "direct" },
            suspend {
                mirrorStarted.complete(Unit)
                try { awaitCancellation() } finally { mirrorCancelled.set(true) }
            }
        ))
        assertEquals("direct", result)
        assertTrue(mirrorCancelled.get())
    }

    @Test
    fun mirrorFastRouteWinsAndCancelsDirectCoroutine() = runBlocking {
        val directStarted = CompletableDeferred<Unit>()
        val directCancelled = AtomicBoolean(false)
        val result = UpdateRepository.raceManifestRoutes(listOf(
            suspend {
                directStarted.complete(Unit)
                try { awaitCancellation() } finally { directCancelled.set(true) }
            },
            suspend { directStarted.await(); "mirror" }
        ))
        assertEquals("mirror", result)
        assertTrue(directCancelled.get())
    }

    @Test
    fun firstRouteFailureWaitsForOtherRouteSuccess() = runBlocking {
        val failed = CompletableDeferred<Unit>()
        val result = UpdateRepository.raceManifestRoutes(listOf(
            suspend { failed.complete(Unit); throw IOException("direct unavailable") },
            suspend { failed.await(); delay(20); "mirror" }
        ))
        assertEquals("mirror", result)
    }

    @Test
    fun bothRouteFailuresAreReportedAfterBothComplete() = runBlocking {
        var failure: Throwable? = null
        var mirrorFailed = false
        try {
            UpdateRepository.raceManifestRoutes(listOf(
                suspend { throw IOException("direct unavailable") },
                suspend { delay(20); mirrorFailed = true; throw IOException("mirror unavailable") }
            ))
        } catch (caught: Throwable) {
            failure = caught
        }
        assertTrue(failure is IOException)
        assertTrue(mirrorFailed)
    }
}
