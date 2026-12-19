/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.data.RimeUserDictionarySnapshot
import java.util.UUID

/** Owns staging and the result across rotation; no Activity or native state is retained. */
internal class UserDictionaryImportViewModel(application: Application) : AndroidViewModel(application) {
    enum class Phase { IDLE, READING, READY, IMPORTING, SUCCESS, ERROR }
    data class State(
        val phase: Phase = Phase.IDLE,
        val info: RimeUserDictionarySnapshot.Info? = null,
        val profile: String = "",
        val error: String = "",
    ) {
        val busy get() = phase == Phase.READING || phase == Phase.IMPORTING
    }
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()
    private var pending: RimeUserDictionarySnapshot.Prepared? = null
    private var target: RawConfig? = null

    fun select(uri: Uri) {
        if (state.value.busy) return
        pending?.file?.delete()
        pending = null
        target = null
        mutableState.value = State(Phase.READING)
        viewModelScope.launch {
            var prepared: RimeUserDictionarySnapshot.Prepared? = null
            try {
                val ctx = getApplication<Application>()
                val request = coroutineContext
                withContext(Dispatchers.IO) {
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        prepared = RimeUserDictionarySnapshot.prepare(input, ctx.cacheDir) { request.ensureActive() }
                    } ?: error("无法读取所选文件")
                }
                val name = "userdb-preview-${UUID.randomUUID()}"
                val (connection, lease) = FcitxDaemon.connectForControlPlane(name)
                val destination = lease.use {
                    try {
                        connection.runOnReady { getAddonSubConfig("rime", "userdb-import") }
                    } finally { FcitxDaemon.disconnect(name) }
                }
                pending = prepared
                target = destination
                mutableState.value = State(Phase.READY, prepared!!.info, destination["Profile"].value)
                prepared = null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.value = State(Phase.ERROR, error = error.localizedMessage.orEmpty())
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { prepared?.file?.delete() }
            }
        }
    }

    fun importSnapshot() {
        if (state.value.busy) return
        val snapshot = pending ?: return
        val destination = target ?: return
        val previous = state.value
        mutableState.value = previous.copy(phase = Phase.IMPORTING, error = "")
        viewModelScope.launch {
            try {
                // Once requested, retain the snapshot and connection until native maintenance and
                // binding recovery finish, even if the user leaves this page.
                withContext(NonCancellable) {
                    val name = "userdb-import-${UUID.randomUUID()}"
                    val (connection, lease) = FcitxDaemon.connectForControlPlane(name)
                    lease.use {
                        try {
                            connection.runOnReady {
                                setAddonSubConfig("rime", "userdb-import", RawConfig(arrayOf(
                                    RawConfig("Snapshot", snapshot.file.absolutePath),
                                    RawConfig("Profile", destination["Profile"].value),
                                    RawConfig("Path", destination["Path"].value),
                                )))
                            }
                        } finally { FcitxDaemon.disconnect(name) }
                    }
                    mutableState.value = previous.copy(phase = Phase.SUCCESS)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutableState.value = previous.copy(phase = Phase.ERROR, error = error.localizedMessage.orEmpty())
            } finally {
                pending = null
                target = null
                withContext(NonCancellable + Dispatchers.IO) { snapshot.file.delete() }
            }
        }
    }

    override fun onCleared() {
        // An in-flight import owns its file through its finally block.
        if (!state.value.busy) pending?.file?.delete()
        super.onCleared()
    }
}
