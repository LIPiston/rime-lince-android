/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.voice.js

import java.lang.ref.WeakReference
import org.junit.Assert.*
import org.junit.Test

class JsTextProcessingControllerRegistryTest {
    private class Controller(val name: String)

    @Test fun snapshotKeepsLiveControllersAndCompactsClearedReferences() {
        val registry = JsTextProcessingControllerRegistry<Controller>()
        val live = Controller("live")
        registry.register(live)
        registry.register(WeakReference(null))

        assertEquals(listOf(live), registry.snapshot())
        assertEquals(listOf(live), registry.snapshot())
    }

    @Test fun duplicateRegistrationIsIdempotentAndUsesIdentity() {
        val registry = JsTextProcessingControllerRegistry<Controller>()
        val first = Controller("same")
        val equalButDistinct = Controller("same")
        registry.register(first)
        registry.register(first)
        registry.register(equalButDistinct)

        assertEquals(listOf(first, equalButDistinct), registry.snapshot())
    }

    @Test fun snapshotIsStableWhileOtherThreadsRegisterAndCollectReferences() {
        val registry = JsTextProcessingControllerRegistry<Controller>()
        val retained = ArrayList<Controller>()
        repeat(32) {
            Controller("short-lived-$it").also {
                registry.register(it)
                retained += it
            }
        }
        val snapshot = registry.snapshot()
        val expected = snapshot.toSet()
        val transientRefs = java.util.concurrent.ConcurrentLinkedQueue<WeakReference<Controller>>()
        val writer = Thread {
            repeat(2_000) { index ->
                Controller("transient-$index").let { controller ->
                    transientRefs += WeakReference(controller)
                    registry.register(transientRefs.last())
                }
            }
        }
        writer.start()
        repeat(40) {
            System.gc()
            assertEquals(expected, snapshot.toSet())
            assertTrue(registry.snapshot().all { it in expected || transientRefs.any { ref -> ref.get() === it } })
        }
        writer.join()
        assertEquals(expected, snapshot.toSet())
        assertTrue(registry.snapshot().all { it in retained || transientRefs.any { ref -> ref.get() === it } })
    }

    @Test fun concurrentSnapshotsAndRegistrationsRemainConsistent() {
        val registry = JsTextProcessingControllerRegistry<Controller>()
        val retained = List(500) { Controller("controller-$it") }
        retained.forEach(registry::register)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val threads = List(4) { worker -> Thread {
            try {
                repeat(1_000) { index ->
                    if (worker % 2 == 0) registry.snapshot()
                    else registry.register(Controller("worker-$worker-$index"))
                }
            } catch (t: Throwable) { failure.set(t) }
        } }
        threads.forEach(Thread::start)
        threads.forEach(Thread::join)
        failure.get()?.let { throw AssertionError("Concurrent registry operation failed", it) }
        assertTrue(registry.snapshot().containsAll(retained))
    }
}
