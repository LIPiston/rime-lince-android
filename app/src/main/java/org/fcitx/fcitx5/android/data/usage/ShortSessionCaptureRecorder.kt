/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.usage

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.provider.DocumentsContract
import android.util.AtomicFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.BuildConfig
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * Independent, opt-in manual capture recorder for "帮帮猞猁".
 *
 * Defaults to off. Once explicitly confirmed and enabled, it records confirmed
 * commits continuously across editor switches until manually turned off.
 * Consent is stored only inside noBackupFilesDir/short-session-capture and is
 * completely separate from CorrectionUsageRecorder, Android backups, Rime userdb,
 * WebDAV, and any network service.
 */
internal class ShortSessionCaptureRecorder internal constructor(
    private val context: Context,
    private val directory: File = File(context.noBackupFilesDir, DIRECTORY_NAME),
    private val config: ShortSessionCaptureStore.Config = ShortSessionCaptureStore.Config(),
    private val wallClock: () -> Long = { System.currentTimeMillis() },
) {
    data class SessionState(
        val loaded: Boolean = false,
        val active: Boolean = false,
        val sessionId: Long = 0L,
        val token: Long = 0L,
        val startedAtWallMs: Long = 0L,
        val entryCount: Int = 0,
    )

    data class Observation(
        val token: Long,
        val schema: String,
        val rawPinyin: String,
        val chosenText: String,
        val selectionMethod: String,
        val candidateIndex: Int,
    )

    private sealed interface Command {
        data class Start(val result: CompletableDeferred<SessionState>) : Command
        data class Stop(val result: CompletableDeferred<Unit>) : Command
        data class Record(val observation: Observation) : Command
        data class ListSessions(
            val result: CompletableDeferred<List<ShortSessionCaptureStore.SessionSummary>>,
        ) : Command
        data class ReadSession(
            val sessionId: Long,
            val result: CompletableDeferred<ShortSessionCaptureStore.SessionDetail?>,
        ) : Command
        data class DeleteSession(val sessionId: Long, val result: CompletableDeferred<Unit>) : Command
        data class Export(val uri: Uri, val sessionId: Long?, val result: CompletableDeferred<Unit>) : Command
        data class ClearAll(val result: CompletableDeferred<Unit>) : Command
    }

    private val mutableState = MutableStateFlow(SessionState())
    val state = mutableState.asStateFlow()

    private val dropped = AtomicLong()
    private val sessionDropped = AtomicLong()
    private val tokenCounter = AtomicLong()
    private val commands = Channel<Command>(64)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val consentFile = AtomicFile(File(directory, CONSENT_FILE_NAME))
    private val store = ShortSessionCaptureStore(directory, config)

    init {
        scope.launch {
            val enabled = runCatching { consentFile.openRead().use { it.read() == 1 } }.getOrDefault(false)
            mutableState.value = if (enabled) {
                runCatching {
                    val nowWall = wallClock()
                    val sessionId = store.startSession(nowWall)
                    SessionState(
                        loaded = true,
                        active = true,
                        sessionId = sessionId,
                        token = tokenCounter.incrementAndGet(),
                        startedAtWallMs = nowWall,
                        entryCount = 0,
                    )
                }.getOrElse {
                    // Fail closed if storage cannot be opened on startup.
                    SessionState(loaded = true, active = false)
                }
            } else {
                SessionState(loaded = true, active = false)
            }
            for (command in commands) {
                when (command) {
                    is Command.Start -> complete(command.result) {
                        val current = mutableState.value
                        val nowWall = wallClock()
                        if (current.active) {
                            finishActiveSession(nowWall, persistDisabled = false)
                        }
                        writeConsent(true)
                        val sessionId = store.startSession(nowWall)
                        val token = tokenCounter.incrementAndGet()
                        sessionDropped.set(0)
                        val next = SessionState(
                            loaded = true,
                            active = true,
                            sessionId = sessionId,
                            token = token,
                            startedAtWallMs = nowWall,
                            entryCount = 0,
                        )
                        mutableState.value = next
                        next
                    }

                    is Command.Stop -> complete(command.result) {
                        finishActiveSession(wallClock(), persistDisabled = true)
                    }

                    is Command.Record -> {
                        val current = mutableState.value
                        if (current.active && current.token == command.observation.token) {
                            try {
                                val saved = store.record(
                                    sessionId = current.sessionId,
                                    timestampMs = wallClock(),
                                    schema = command.observation.schema,
                                    rawPinyin = command.observation.rawPinyin,
                                    chosenText = command.observation.chosenText,
                                    selectionMethod = command.observation.selectionMethod,
                                    candidateIndex = command.observation.candidateIndex,
                                )
                                if (saved) {
                                    val latest = mutableState.value
                                    if (latest.active && latest.token == current.token) {
                                        mutableState.value = latest.copy(entryCount = latest.entryCount + 1)
                                    }
                                } else {
                                    dropped.incrementAndGet()
                                    sessionDropped.incrementAndGet()
                                }
                            } catch (_: Exception) {
                                dropped.incrementAndGet()
                                sessionDropped.incrementAndGet()
                            }
                        }
                    }

                    is Command.ListSessions -> complete(command.result) {
                        val activeId = mutableState.value.takeIf { it.active }?.sessionId
                        store.listSessions(wallClock(), activeId)
                    }

                    is Command.ReadSession -> complete(command.result) {
                        val activeId = mutableState.value.takeIf { it.active }?.sessionId
                        store.readSession(command.sessionId, wallClock(), activeId)
                    }

                    is Command.DeleteSession -> complete(command.result) {
                        val current = mutableState.value
                        val deletingActive = current.active && current.sessionId == command.sessionId
                        if (deletingActive) {
                            writeConsent(false)
                            mutableState.value = SessionState(loaded = true, active = false)
                            sessionDropped.set(0)
                        }
                        store.deleteSession(command.sessionId)
                    }

                    is Command.Export -> complete(command.result) {
                        try {
                            val output = context.contentResolver.openOutputStream(command.uri, "w")
                                ?: throw IOException("Cannot open export document")
                            val activeId = mutableState.value.takeIf { it.active }?.sessionId
                            output.use {
                                store.export(
                                    output = it,
                                    version = "${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_GIT_HASH})",
                                    sessionId = command.sessionId,
                                    nowWallMs = wallClock(),
                                    activeSessionId = activeId,
                                    droppedThisProcess = dropped.get(),
                                )
                            }
                        } catch (error: Exception) {
                            runCatching { DocumentsContract.deleteDocument(context.contentResolver, command.uri) }
                            throw error
                        }
                    }

                    is Command.ClearAll -> complete(command.result) {
                        writeConsent(false)
                        mutableState.value = SessionState(loaded = true, active = false)
                        sessionDropped.set(0)
                        dropped.set(0)
                        store.clearAll()
                    }
                }
            }
        }
    }

    private fun writeConsent(enabled: Boolean) {
        check(directory.isDirectory || directory.mkdirs()) {
            "Cannot create short-session capture directory"
        }
        val stream = consentFile.startWrite()
        try {
            stream.write(if (enabled) 1 else 0)
            consentFile.finishWrite(stream)
        } catch (error: Exception) {
            consentFile.failWrite(stream)
            throw error
        }
    }

    private fun finishActiveSession(nowWallMs: Long, persistDisabled: Boolean) {
        if (persistDisabled) {
            writeConsent(false)
        }
        val current = mutableState.value
        mutableState.value = SessionState(loaded = true, active = false)
        if (!current.active) return
        val droppedCount = sessionDropped.getAndSet(0)
        runCatching { store.endSession(current.sessionId, nowWallMs, droppedCount) }
    }

    private inline fun <T> complete(result: CompletableDeferred<T>, action: () -> T) {
        try {
            result.complete(action())
        } catch (error: Exception) {
            result.completeExceptionally(error)
        }
    }

    fun activeTokenOrNull(): Long? = mutableState.value.takeIf { it.active }?.token

    fun offer(observation: Observation) {
        val current = mutableState.value
        if (!current.active || current.token != observation.token) return
        if (!commands.trySend(Command.Record(observation)).isSuccess) {
            dropped.incrementAndGet()
            sessionDropped.incrementAndGet()
        }
    }

    suspend fun start(): SessionState = CompletableDeferred<SessionState>().also {
        commands.send(Command.Start(it))
    }.await()

    suspend fun stop() = CompletableDeferred<Unit>().also {
        commands.send(Command.Stop(it))
    }.await()

    suspend fun listSessions(): List<ShortSessionCaptureStore.SessionSummary> =
        CompletableDeferred<List<ShortSessionCaptureStore.SessionSummary>>().also {
            commands.send(Command.ListSessions(it))
        }.await()

    suspend fun readSession(sessionId: Long): ShortSessionCaptureStore.SessionDetail? =
        CompletableDeferred<ShortSessionCaptureStore.SessionDetail?>().also {
            commands.send(Command.ReadSession(sessionId, it))
        }.await()

    suspend fun deleteSession(sessionId: Long) = CompletableDeferred<Unit>().also {
        commands.send(Command.DeleteSession(sessionId, it))
    }.await()

    suspend fun export(uri: Uri, sessionId: Long? = null) = CompletableDeferred<Unit>().also {
        commands.send(Command.Export(uri, sessionId, it))
    }.await()

    suspend fun clearAll() = CompletableDeferred<Unit>().also {
        commands.send(Command.ClearAll(it))
    }.await()

    fun shutdownForTest() {
        commands.close()
        store.close()
    }

    companion object {
        const val DIRECTORY_NAME = "short-session-capture"
        private const val CONSENT_FILE_NAME = "consent"

        @Volatile
        private var instance: ShortSessionCaptureRecorder? = null

        fun get(context: Context): ShortSessionCaptureRecorder {
            check(Build.VERSION.SDK_INT < 24 || context.getSystemService(UserManager::class.java).isUserUnlocked) {
                "Short-session capture is unavailable before unlock"
            }
            return instance ?: synchronized(this) {
                instance ?: ShortSessionCaptureRecorder(context.applicationContext).also { instance = it }
            }
        }
    }
}
