/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import android.content.Context
import android.os.Build
import java.io.File

/** Remove only data owned by the retired configuration AI, including after an old backup restore. */
internal object RetiredLayoutAiData {
    fun clear(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && context.isDeviceProtectedStorage) return
        val settings = context.getSharedPreferences("js_voice_plugins", Context.MODE_PRIVATE)
        val keys = settings.all.keys.filter {
            it.startsWith("v:configuration-assistants:") || it.startsWith("s:configuration-assistants:")
        }
        if (keys.isNotEmpty()) settings.edit().apply { keys.forEach(::remove) }.commit()
        val history = context.getSharedPreferences("configuration_assistant_history", Context.MODE_PRIVATE)
        if (history.all.isNotEmpty()) history.edit().clear().commit()
        val root = context.noBackupFilesDir.canonicalFile
        val pending = File(root, "assistant_pending")
        if (pending.canonicalFile != pending.absoluteFile) return
        for (kind in listOf("layout", "rime")) {
            for (suffix in listOf(".json", ".json.bak", ".json.new")) {
                val file = File(pending, kind + suffix)
                // Delete known files only; never traverse a linked directory or unknown content.
                if (file.isFile && file.canonicalFile == file.absoluteFile) file.delete()
            }
        }
        if (pending.isDirectory && pending.list()?.isEmpty() == true) pending.delete()
    }
}
