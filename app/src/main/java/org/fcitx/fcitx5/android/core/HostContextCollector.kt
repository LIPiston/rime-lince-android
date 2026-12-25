/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.core

/** A bounded, transient context snapshot captured from the current Android editor. */
data class HostContextPermission(
    val inputSession: Long = 0L,
    val policyRevision: Long = 0L,
    val allowed: Boolean = false,
)

/** A bounded, transient context snapshot captured from the current Android editor. */
data class HostContextSnapshot(
    val inputSession: Long,
    val editorSession: Int,
    val composition: Long,
    val cursor: Int,
    val text: String,
    val permissionRevision: Long = 0L,
    val clearing: Boolean = false,
)

/**
 * One-shot context state for an editor composition. The editor reader is injected so failed
 * reads can be tested without an InputConnection and always degrade to an empty context.
 */
internal class HostContextCollector {

    private class CaptureKey(
        val inputSession: Long,
        val editorSession: Int,
        val connection: Any,
        val cursor: Int,
        val selectionEnd: Int,
        val permissionRevision: Long,
    ) {
        fun matches(
            inputSession: Long,
            editorSession: Int,
            connection: Any,
            cursor: Int,
            selectionEnd: Int,
            permissionRevision: Long,
        ): Boolean = this.inputSession == inputSession &&
            this.editorSession == editorSession &&
            this.connection === connection &&
            this.cursor == cursor &&
            this.selectionEnd == selectionEnd &&
            this.permissionRevision == permissionRevision
    }

    private var captureKey: CaptureKey? = null
    private var snapshot: HostContextSnapshot? = null
    private var compositionActive = false
    private var compositionExcluded = false
    private var composition = 0L

    /** True after this composition has been captured or explicitly excluded. */
    val captured: Boolean @Synchronized get() = captureKey != null || compositionExcluded

    /** Composing text may move the cursor, but cannot change the captured editor binding. */
    @Synchronized
    fun matchesEditor(
        inputSession: Long,
        editorSession: Int,
        connection: Any,
        permissionRevision: Long,
    ): Boolean =
        !compositionExcluded && captureKey?.let {
            it.inputSession == inputSession && it.editorSession == editorSession &&
                it.connection === connection && it.permissionRevision == permissionRevision
        } == true

    /** Feed the combined client/panel preedit state. */
    @Synchronized
    fun onComposingStateChanged(nonEmpty: Boolean): HostContextSnapshot? {
        if (nonEmpty) {
            compositionActive = true
            return null
        } else if (compositionActive || compositionExcluded) {
            compositionActive = false
            return invalidateComposition()
        }
        return null
    }

    @Synchronized
    fun resetSession() {
        compositionActive = false
        invalidateComposition()
    }

    @Synchronized
    fun resetComposition(): HostContextSnapshot? {
        compositionActive = false
        return invalidateComposition()
    }

    /** Exclude a composition without reading the editor, for an internal or already-active one. */
    @Synchronized
    fun excludeCurrentComposition(): HostContextSnapshot? {
        if (compositionExcluded) return null
        val invalidated = invalidateComposition()
        compositionExcluded = true
        return invalidated
    }

    /**
     * Capture at most once for the current editor/session/cursor. A changed connection, editor,
     * session or cursor invalidates the old result and permits a fresh capture.
     */
    @Synchronized
    fun capture(
        inputSession: Long,
        editorSession: Int,
        connection: Any,
        cursorStart: Int,
        cursorEnd: Int,
        protectedEditor: Boolean,
        directBoot: Boolean,
        permissionRevision: Long = 0L,
        readBeforeCursor: () -> CharSequence?,
    ): HostContextSnapshot? {
        require(cursorStart >= 0 && cursorEnd >= 0) { "cursor positions must be non-negative" }
        if (compositionExcluded) return null
        val key = CaptureKey(inputSession, editorSession, connection, cursorStart, cursorEnd, permissionRevision)
        if (captureKey?.matches(inputSession, editorSession, connection, cursorStart, cursorEnd,
                permissionRevision) == true) {
            return null
        }
        captureKey = key
        composition++
        val text = if (cursorStart != cursorEnd || protectedEditor || directBoot) {
            ""
        } else {
            runCatching { readBeforeCursor()?.toString() }.getOrNull()
                ?.let(::trailingHanContext)
                .orEmpty()
        }
        return HostContextSnapshot(inputSession, editorSession, composition, cursorStart, text,
            permissionRevision).also {
            snapshot = it
        }
    }

    /** Retry a handoff which never entered the ordered input queue. */
    @Synchronized
    fun retry(snapshot: HostContextSnapshot) {
        if (this.snapshot == snapshot) {
            captureKey = null
            this.snapshot = null
        }
    }

    companion object {
        const val MAX_CONTEXT_CODE_POINTS = 16
        const val MAX_READ_UNITS = 64

        fun isLikelyTextInputKey(sym: Int): Boolean =
            sym in '0'.code..'9'.code || sym in 'a'.code..'z'.code || sym in 'A'.code..'Z'.code

        /** Keep only the contiguous Han suffix immediately before the cursor. */
        fun trailingHanContext(value: String): String {
            if (value.isEmpty()) return ""
            var start = value.length
            while (start > 0) {
                val codePoint = value.codePointBefore(start)
                if (!isHan(codePoint)) break
                start -= Character.charCount(codePoint)
            }
            var result = value.substring(start)
            var count = result.codePointCount(0, result.length)
            while (count > MAX_CONTEXT_CODE_POINTS) {
                val first = result.codePointAt(0)
                result = result.substring(Character.charCount(first))
                count--
            }
            return result
        }

        private fun isHan(codePoint: Int): Boolean =
            codePoint in 0x3400..0x4DBF ||
                codePoint in 0x4E00..0x9FFF ||
                codePoint in 0xF900..0xFAFF ||
                codePoint in 0x20000..0x2FA1F
    }

    @Synchronized
    private fun invalidateComposition(): HostContextSnapshot? {
        val invalidated = snapshot?.let {
            composition++
            it.copy(composition = composition, text = "", clearing = true)
        }
        captureKey = null
        snapshot = null
        compositionExcluded = false
        return invalidated
    }
}
