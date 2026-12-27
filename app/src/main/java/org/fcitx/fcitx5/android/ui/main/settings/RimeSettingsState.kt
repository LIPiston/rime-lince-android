/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.RimeSwitchSettings
import org.fcitx.fcitx5.android.core.RimeSwitchTarget
import org.fcitx.fcitx5.android.core.RimeSwitchUpdate
import org.fcitx.fcitx5.android.daemon.FcitxConnection

/** Activity-owned display state. All coordination runs on Main; native state stays on its owner. */
internal class RimeSettingsState(
    private val connection: FcitxConnection,
    private val scope: CoroutineScope,
    private val invalidateFiles: (Boolean) -> Unit = {},
) {
    data class State(
        val settings: RimeSwitchSettings? = null,
        val loading: Boolean = true,
        val busy: Boolean = false,
        val available: Boolean = false,
        val error: String? = null,
        val rejected: Boolean = false,
    )

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private var started = false
    private var loaded = false
    private var suspended = false
    private var version = 0L
    private var invalidationEpoch = 0L
    private var readJob: Job? = null
    private var pendingRead = false
    private var mutationError: String? = null

    fun start() {
        if (started) return
        started = true
        scope.launch {
            try {
                connection.runImmediately { eventFlow }.onSubscription { ensureLoaded() }.collect { event ->
                    when (event) {
                        is FcitxEvent.ReadyEvent -> {
                            invalidateFiles(true)
                            suspended = false
                            // Startup's read can finish before the queued Ready is delivered.
                            // Stop/maintenance already invalidate; a current value needs no reread.
                            ensureLoaded()
                        }
                        is FcitxEvent.RimeSettingsEvent -> {
                            invalidateFiles(event.data)
                            suspended = !event.data
                            invalidate()
                            if (!suspended) ensureLoaded()
                        }
                        is FcitxEvent.StatusAreaEvent -> {
                            if (!suspended && isCurrent(event.inputSession) &&
                                event.data.displayRevision >= (state.value.settings?.displayRevision ?: 0) &&
                                event.data.actions.any { it.name == "rime" }) {
                                version++
                                loaded = true
                                pendingRead = false
                                mutableState.value = state.value.copy(
                                    settings = RimeSwitchSettings(event.inputSession, event.data.actions, event.data.displayRevision),
                                    loading = false, available = true, error = mutationError, rejected = false,
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                mutableState.value = state.value.copy(loading = false, available = false, error = failure.message)
            }
        }
    }

    private fun isCurrent(session: Long) = connection.runImmediately { inputSession == session }

    private fun invalidate() {
        invalidationEpoch++
        version++
        loaded = false
        pendingRead = false
        mutableState.value = state.value.copy(available = false, loading = !suspended)
    }

    /** Rebinding a page neither invalidates a good value nor queues another in-flight read. */
    fun ensureLoaded() {
        if (loaded && state.value.settings?.let { !isCurrent(it.inputSession) } == true) invalidate()
        if (loaded || suspended) return
        if (readJob != null || state.value.busy) {
            pendingRead = true
            return
        }
        val requestedVersion = version
        val requestedEpoch = invalidationEpoch
        mutableState.value = state.value.copy(loading = true)
        readJob = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val settings = connection.runOnReady { rimeSwitchSettings() }
                if (!suspended && requestedEpoch == invalidationEpoch &&
                    (requestedVersion == version || newer(settings)) &&
                    (settings == null || isCurrent(settings.inputSession))) {
                    // A null read is a temporary unavailable result, not a loaded state. The
                    // native owner can reject an idle settings session while an editor binding
                    // is being replaced; keeping loaded=true here made the page stay disabled
                    // until the process was restarted.
                    loaded = settings != null
                    mutableState.value = state.value.copy(
                        settings = settings ?: state.value.settings,
                        loading = false,
                        available = settings != null,
                        error = mutationError,
                        rejected = if (settings != null) false else state.value.rejected,
                    )
                } else if (requestedVersion == version) {
                    // The editor can advance while an owner read is returning to Main.
                    pendingRead = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (requestedVersion == version) {
                    loaded = false
                    pendingRead = false
                    mutableState.value = state.value.copy(loading = false, available = false, error = failure.message)
                }
            } finally {
                readJob = null
                val retry = pendingRead
                pendingRead = false
                if (retry) ensureLoaded()
            }
        }
        readJob?.start()
    }

    fun setSwitch(target: RimeSwitchTarget, enabled: Boolean): Boolean =
        mutate { updateRimeSwitch(target, enabled) }

    fun selectSchema(schema: String, session: Long) {
        mutate { updateRimeSchema(schema, session) }
    }

    private fun newer(settings: RimeSwitchSettings?) = settings != null &&
        settings.displayRevision > (state.value.settings?.displayRevision ?: 0)

    private fun mutate(operation: suspend FcitxAPI.() -> RimeSwitchUpdate): Boolean {
        if (state.value.busy || !state.value.available) return false
        val requestedVersion = ++version
        val requestedEpoch = invalidationEpoch
        mutationError = null
        mutableState.value = state.value.copy(busy = true, error = null, rejected = false)
        scope.launch {
            try {
                val result = connection.runOnReady { operation() }
                // Status events may have already supplied a newer owner publication.
                val sameEpoch = !suspended && requestedEpoch == invalidationEpoch
                val canAdoptReadback = sameEpoch &&
                    (requestedVersion == version || newer(result.settings))
                if (canAdoptReadback) {
                    val settings = result.settings?.takeIf { isCurrent(it.inputSession) }
                    loaded = settings != null
                    mutableState.value = state.value.copy(
                        settings = settings ?: state.value.settings,
                        // A successful mutation without a current readback is still not safe
                        // to render from the retained snapshot. Quarantine it until ensureLoaded
                        // captures the owner's post-mutation state.
                        loading = settings == null,
                        available = settings != null,
                        rejected = !result.applied,
                    )
                    if (settings == null && !suspended) pendingRead = true
                } else if (result.applied && sameEpoch) {
                    // The owner applied the absolute target, but a concurrent status event
                    // changed the request version before the readback returned. Keeping the
                    // old action available here makes the next render undo the first click.
                    loaded = false
                    pendingRead = true
                    mutableState.value = state.value.copy(loading = true, available = false)
                } else if (!result.applied) {
                    mutableState.value = state.value.copy(rejected = true)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                loaded = false
                pendingRead = true
                mutationError = failure.message
                mutableState.value = state.value.copy(available = false, error = mutationError)
            } finally {
                mutableState.value = state.value.copy(busy = false)
                if (pendingRead && readJob == null) {
                    pendingRead = false
                    ensureLoaded()
                }
            }
        }
        return true
    }
}
