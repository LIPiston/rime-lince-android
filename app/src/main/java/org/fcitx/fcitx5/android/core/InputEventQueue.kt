/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/**
 * Coalesce presentation updates between ordered editor events. Never merge across a commit,
 * forwarded key or lifecycle event. Capacity waits happen before entering the native owner so
 * a collector can still request candidate data while draining the queue.
 */
internal class InputEventQueue(
    private val highWatermark: Int = 64,
    private val diagnostics: Diagnostics = InputDiagnostics.eventQueueDiagnostics
) {
    internal interface Diagnostics {
        fun produced(batch: List<FcitxEvent<*>>) {}
        fun state(pendingBatches: Int, presentationReplaced: Long) {}
    }

    private val lock = Any()
    private val batches = ArrayDeque<PendingBatch>()
    private val available = Channel<Unit>(Channel.CONFLATED)
    private val size = MutableStateFlow(0)
    private var presentationReplaced = 0L

    init { require(highWatermark > 0) }

    private inner class PendingBatch(private val initial: List<FcitxEvent<*>>, val coalescible: Boolean) {
        private var presentation: LinkedHashMap<String, FcitxEvent<*>>? = null

        fun append(batch: List<FcitxEvent<*>>) {
            check(coalescible)
            if (presentation == null) {
                presentation = linkedMapOf()
                collect(initial)
            }
            collect(batch)
        }

        private fun collect(batch: List<FcitxEvent<*>>) {
            for (event in batch) {
                val key = checkNotNull(stateKey(event))
                if (presentation!!.remove(key) != null && presentationReplaced < Long.MAX_VALUE) presentationReplaced++
                presentation!![key] = event
            }
        }

        fun take(): List<FcitxEvent<*>> = presentation?.values?.toList() ?: initial
    }

    suspend fun awaitCapacity() {
        if (size.value >= highWatermark) size.first { it < highWatermark }
    }

    fun offer(batch: List<FcitxEvent<*>>) {
        if (batch.isEmpty()) return
        diagnostics.produced(batch)
        synchronized(lock) {
            val previous = batches.lastOrNull()
            val coalescible = batch.all { stateKey(it) != null }
            if (previous?.coalescible == true && coalescible) {
                previous.append(batch)
            } else {
                batches.addLast(PendingBatch(batch, coalescible))
            }
            size.value = batches.size
            diagnostics.state(batches.size, presentationReplaced)
        }
        available.trySend(Unit)
    }

    suspend fun receive(): List<FcitxEvent<*>> {
        while (true) {
            var result: List<FcitxEvent<*>>? = null
            synchronized(lock) {
                if (batches.isNotEmpty()) {
                    val batch = batches.removeFirst()
                    size.value = batches.size
                    result = batch.take()
                    diagnostics.state(batches.size, presentationReplaced)
                }
            }
            if (result != null) {
                return result
            }
            available.receive()
        }
    }

    private fun stateKey(event: FcitxEvent<*>): String? = when (event) {
        is FcitxEvent.ClientPreeditEvent -> "preedit"
        is FcitxEvent.InputPanelEvent -> "panel"
        is FcitxEvent.CandidateListEvent, is FcitxEvent.PagedCandidateEvent -> "candidates"
        is FcitxEvent.IMChangeEvent -> "ime"
        is FcitxEvent.StatusAreaEvent -> "status"
        else -> null
    }
}
