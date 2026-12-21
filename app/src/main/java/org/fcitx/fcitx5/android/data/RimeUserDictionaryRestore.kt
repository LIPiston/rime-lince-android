/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.zip.ZipOutputStream

/** Full backups restore text snapshots only. The restore process never opens a Rime DB. */
internal object RimeUserDictionaryRestore {
    const val DIRECTORY = "config/userdb-restore"

    @Serializable
    private data class Target(val profile: String, val path: String)

    private fun profiles(extractedRoot: File): List<File> {
        // Context cache paths may contain a stable platform alias. Only archive descendants
        // must be free of links; normalize the trusted extraction parent first.
        val root = File(extractedRoot.canonicalFile, "external/data")
        if (!root.exists()) return emptyList()
        require(root.isDirectory && root.canonicalFile == root.absoluteFile) { "Invalid Rime profile backup directory." }
        return requireNotNull(root.listFiles()).sortedBy { it.name }.onEach {
            require(it.isDirectory && RimeDataDirectoryState.isValidName(it.name) &&
                it.canonicalFile == it.absoluteFile) { "Invalid Rime profile backup directory." }
        }
    }

    private fun snapshots(profile: File): List<File> = buildList {
        BackupFileTree.visit(profile, skip = { file ->
            file != profile && (file.name.endsWith(".userdb") ||
                (file.parentFile == profile && file.name == "build"))
        }) { file ->
            if (file.isFile && file.name.endsWith(".userdb.txt")) {
                RimeUserDictionarySnapshot.inspect(file, allowEmpty = true)
                add(file)
            }
        }
    }.sortedBy { it.relativeTo(profile).invariantSeparatorsPath }

    fun validateBackup(extractedRoot: File) {
        profiles(extractedRoot).forEach { snapshots(it) }
    }

    /** Queue snapshots separately from live schemes/databases, in the app's restore transaction. */
    fun stage(extractedRoot: File, stagedAppRoot: File, liveAppRoot: File, destinations: Map<String, File?>) {
        profiles(extractedRoot).forEach { source ->
            val target = destinations[source.name] ?: File(liveAppRoot, "data/${source.name}")
            val queue = queue(stagedAppRoot, target)
            require(queue.canonicalFile == queue.absoluteFile) { "Invalid pending user dictionary directory." }
            check(!queue.exists() || queue.deleteRecursively()) { "Unable to replace pending user dictionaries." }
            val snapshots = snapshots(source)
            if (snapshots.isNotEmpty()) {
                check(queue.mkdirs()) { "Unable to stage user dictionaries." }
                File(queue, "target.json").writeText(Json.encodeToString(Target(source.name, target.canonicalPath)))
                snapshots.forEachIndexed { index, file -> file.copyTo(File(queue, "$index.userdb.txt")) }
            }
            if (destinations[source.name] == null) {
                val internal = File(stagedAppRoot, "data/${source.name}")
                check(internal.isDirectory || internal.mkdirs()) { "Unable to prepare restored Rime directory." }
            }
        }
    }

    /** Called only on the native owner, after activating this exact profile and before binding input. */
    fun applyPending(appRoot: File, profile: String, target: File, cache: File, restore: (File) -> Boolean) {
        val queue = queue(appRoot, target)
        if (!queue.exists()) return
        val files = pendingFiles(queue, profile, target)
        files.forEach { file ->
            if (RimeUserDictionarySnapshot.inspect(file, allowEmpty = true).entries > 0) {
                val prepared = file.inputStream().use { RimeUserDictionarySnapshot.prepare(it, cache) }
                try {
                    check(restore(prepared.file)) { "备份用户词库合并失败，将在下次启用此工作目录时重试" }
                } finally { prepared.file.delete() }
            }
            check(file.delete()) { "Unable to finish restored user dictionary." }
        }
        check(queue.deleteRecursively()) { "Unable to finish user dictionary restore." }
    }

    /** A profile not activated since restore must not lose its pending words on the next backup. */
    fun writePending(appRoot: File, profile: String, target: File, prefix: String, zip: ZipOutputStream) {
        val queue = queue(appRoot, target)
        if (!queue.exists()) return
        pendingFiles(queue, profile, target)
        BackupFileTree.write(queue, "$prefix/sync/restore-${UUID.randomUUID()}", zip) { it.name == "target.json" }
    }

    private fun pendingFiles(queue: File, profile: String, target: File): List<File> {
        require(queue.canonicalFile == queue.absoluteFile) { "Invalid pending user dictionary directory." }
        BackupFileTree.visit(queue) { }
        val metadata = File(queue, "target.json")
        require(metadata.isFile && metadata.length() <= 1024 * 1024) { "Invalid user dictionary restore target." }
        require(Json.decodeFromString<Target>(metadata.readText()) == Target(profile, target.canonicalPath)) {
            "Rime 工作目录已改变，未合并备份词库"
        }
        val files = requireNotNull(queue.listFiles()).filter { it.name != "target.json" }.sortedBy { it.name }
        // Validate the entire remaining batch before entering native. Empty sync snapshots are valid no-ops.
        files.forEach { require(it.isFile && it.name.endsWith(".userdb.txt")); RimeUserDictionarySnapshot.inspect(it, allowEmpty = true) }
        return files
    }

    private fun queue(appRoot: File, target: File): File = File(appRoot.canonicalFile,
        "$DIRECTORY/${LinceBundleInstaller.digest(target.canonicalPath.toByteArray(Charsets.UTF_8))}")
}
