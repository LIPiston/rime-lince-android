/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

/** Portable learning data, shared by backup and replacement of bundled schemes. */
internal object RimePersonalData {
    private val wordState = setOf("drop_words.lua", "hide_words.lua", "reduce_freq_words.lua")

    fun preserves(path: String): Boolean {
        val parts = path.split('/')
        val name = parts.last()
        return parts.any { it.endsWith(".userdb") || it.endsWith(".userdb.txt") } ||
            name.endsWith(".gram") || name == "lince_stats.txt" ||
            name.matches(Regex("custom_phrase(?:_[\\w-]+)?\\.txt")) ||
            path == "lua/stats.db" || path.startsWith("lua/stats.db/") ||
            (parts.dropLast(1).joinToString("/") == "lua/cold_word_drop" && name in wordState)
    }

    fun installationFile(path: String) = path == "user.yaml" || path == "installation.yaml"

    /** Remove a complete old learning database, rather than merging LevelDB files. */
    fun removeFrom(root: java.io.File) {
        val personal = mutableListOf<java.io.File>()
        BackupFileTree.visit(root, skip = { file ->
            if (file != root && preserves(file.relativeTo(root).invariantSeparatorsPath)) {
                require(file.canonicalFile == file.absoluteFile) { "Personal data contains a symbolic link." }
                personal += file
                true
            } else false
        }) { }
        personal.forEach { check(it.deleteRecursively()) { "Unable to replace personal learning data." } }
    }
}
