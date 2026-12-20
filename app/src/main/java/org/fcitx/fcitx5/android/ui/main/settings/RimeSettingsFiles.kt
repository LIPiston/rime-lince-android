/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.data.RimeAssistantFiles
import java.util.concurrent.atomic.AtomicLong

/** One bounded YAML workspace for this settings activity, never a native/session cache. */
internal class RimeSettingsFiles(
    private val capture: (RimeAssistantFiles.Target) -> RimeAssistantFiles.Snapshot = RimeAssistantFiles::capture,
    private val metadata: (RimeAssistantFiles.Target) -> List<RimeAssistantFiles.FileStamp> = RimeAssistantFiles::metadata,
) {
    private data class Entry(
        val version: Long,
        val stamps: List<RimeAssistantFiles.FileStamp>,
        val snapshot: RimeAssistantFiles.Snapshot,
    )
    private val version = AtomicLong()
    data class Invalidation(val version: Long, val available: Boolean)
    private val changes = MutableStateFlow(Invalidation(0L, true))
    val invalidations = changes.asStateFlow()
    private val mutex = Mutex()
    @Volatile private var cached: Entry? = null

    fun invalidate(available: Boolean = true) = synchronized(version) {
        changes.value = Invalidation(version.incrementAndGet(), available)
    }

    /** Display immediately, with editing disabled until the page validates the current target. */
    fun peek(): RimeAssistantFiles.Snapshot? = cached?.takeIf { it.version == version.get() }?.snapshot

    suspend fun snapshot(target: RimeAssistantFiles.Target): RimeAssistantFiles.Snapshot = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(changes.value.available) { "正在部署，请稍候…" }
            val requested = version.get()
            val before = metadata(target)
            cached?.takeIf { it.version == requested && it.snapshot.target == target && it.stamps == before }
                ?.let { return@withLock it.snapshot }
            val captured = capture(target)
            check(before == metadata(target) && requested == version.get()) { "方案配置已变化，请重新读取" }
            cached = Entry(requested, before, captured)
            captured
        }
    }
}
