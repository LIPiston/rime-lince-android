/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.usage

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.provider.DocumentsContract
import android.util.AtomicFile
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.core.PinyinCorrection
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** No engine/session state. The owner offers detached successful samples without waiting for IO. */
internal class CorrectionUsageRecorder private constructor(private val context: Context) {
    data class Consent(val loaded: Boolean = false, val enabled: Boolean = false, val token: Long = 0)
    data class Observation(
        val token: Long, val schema: String, val raw: String, val chosen: String,
        val corrected: String, val rank: Int, val method: String, val correctionEnabled: Boolean,
        val correctionOffered: Boolean = corrected.isNotEmpty(),
        val correctionOutcome: String = correctionUsageOutcome(method, correctionOffered, corrected),
        val topCorrectionPinyin: String = "",
        val topCorrectionText: String = "",
        val originalTopText: String = "",
        val commitScope: String = "whole",
        val chosenScript: String = correctionUsageScript(chosen),
        val exactRawMatch: Boolean = chosen.equals(raw, ignoreCase = true),
        val firstCorrectionPosition: Int = -1,
    )
    private sealed interface Command {
        data class Record(val observation: Observation) : Command
        data class Enable(val value: Boolean, val result: CompletableDeferred<Unit>) : Command
        data class Clear(val result: CompletableDeferred<Unit>) : Command
        data class Export(val uri: Uri, val result: CompletableDeferred<Unit>) : Command
    }
    private val mutableConsent = MutableStateFlow(Consent())
    val consent = mutableConsent.asStateFlow()
    private val dropped = AtomicLong()
    private val commands = Channel<Command>(64)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val directory = File(context.noBackupFilesDir, "correction-usage")
    private val consentFile = AtomicFile(File(directory, "consent"))
    private val store = CorrectionUsageStore(directory)

    init {
        scope.launch {
            val enabled = runCatching { consentFile.openRead().use { it.read() == 1 } }.getOrDefault(false)
            mutableConsent.value = Consent(loaded = true, enabled = enabled)
            for (command in commands) {
                when (command) {
                    is Command.Record -> {
                        val state = consent.value
                        if (state.enabled && command.observation.token == state.token) {
                            try {
                                val value = command.observation
                                store.record(CorrectionUsageStore.Sample(value.schema, value.raw, value.chosen,
                                    value.corrected, value.rank, value.method,
                                    if (value.schema != "lince") "unknown_double_pinyin"
                                    else if (PinyinCorrection.fullySegmentable(value.raw)) "segmentable" else "not_segmentable",
                                    value.correctionEnabled, value.correctionOffered, value.correctionOutcome,
                                    value.topCorrectionPinyin, value.topCorrectionText, value.originalTopText,
                                    value.commitScope, value.chosenScript, value.exactRawMatch,
                                    value.firstCorrectionPosition))
                            } catch (_: Exception) { dropped.incrementAndGet() }
                        }
                    }
                    is Command.Enable -> complete(command.result) {
                        check(directory.isDirectory || directory.mkdirs())
                        val stream = consentFile.startWrite()
                        try {
                            stream.write(if (command.value) 1 else 0)
                            consentFile.finishWrite(stream)
                        } catch (error: Exception) { consentFile.failWrite(stream); throw error }
                        mutableConsent.value = Consent(true, command.value, consent.value.token + 1)
                    }
                    is Command.Clear -> complete(command.result) {
                        mutableConsent.value = consent.value.copy(token = consent.value.token + 1)
                        store.clear()
                        dropped.set(0)
                    }
                    is Command.Export -> complete(command.result) {
                        try {
                            val output = context.contentResolver.openOutputStream(command.uri, "w")
                                ?: throw IOException("Cannot open export document")
                            output.use { store.export(it, "${BuildConfig.VERSION_NAME} (${BuildConfig.BUILD_GIT_HASH})", dropped.get()) }
                        } catch (error: Exception) {
                            runCatching { DocumentsContract.deleteDocument(context.contentResolver, command.uri) }
                            throw error
                        }
                    }
                }
            }
        }
    }

    private inline fun complete(result: CompletableDeferred<Unit>, action: () -> Unit) {
        try { action(); result.complete(Unit) }
        catch (error: Exception) { result.completeExceptionally(error) }
    }

    fun offer(value: Observation) {
        val state = consent.value
        if (!state.enabled || state.token != value.token) return
        if (!commands.trySend(Command.Record(value)).isSuccess) dropped.incrementAndGet()
    }

    suspend fun setEnabled(enabled: Boolean) = CompletableDeferred<Unit>().also {
        commands.send(Command.Enable(enabled, it))
    }.await()
    suspend fun clear() = CompletableDeferred<Unit>().also { commands.send(Command.Clear(it)) }.await()
    suspend fun export(uri: Uri) = CompletableDeferred<Unit>().also { commands.send(Command.Export(uri, it)) }.await()

    companion object {
        @Volatile private var instance: CorrectionUsageRecorder? = null
        fun get(context: Context): CorrectionUsageRecorder {
            check(Build.VERSION.SDK_INT < 24 || context.getSystemService(UserManager::class.java).isUserUnlocked) {
                "Candidate recording is unavailable before unlock"
            }
            return instance ?: synchronized(this) {
                instance ?: CorrectionUsageRecorder(context.applicationContext).also { instance = it }
            }
        }
    }
}
