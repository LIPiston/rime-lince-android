/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.utils.FileUtil
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest

/** File transaction only. Every call, including recovery, requires the existing native owner
 * with its engine stopped. Metadata/conflict copies live outside the Rime scan directory. */
internal class LinceBundleInstaller(
    user: File,
    metadataRoot: File,
    private val freeSpace: (File) -> Long = { it.usableSpace },
    private val appVersion: String = "",
    private val progress: (DeploymentStage) -> Unit = {},
    private val open: (String) -> InputStream,
) {
    @Serializable internal data class Resource(
        val path: String, val sha256: String, val size: Long, val install: String,
    )
    @Serializable internal data class Manifest(
        val formatVersion: Int, val policyVersion: Int, val resourceEpoch: Int,
        val contentSha256: String, val defaultSchema: String, val schemas: List<String>,
        val files: List<Resource>,
    )
    @Serializable internal data class Tracked(val sha256: String? = null, val install: String = "managed")
    @Serializable internal data class State(
        val profile: String, val version: String, val epoch: Int,
        val files: Map<String, Tracked>, val conflicts: List<String> = emptyList(),
        val replacementVersion: Int = 0, val appVersion: String = "",
    )
    @Serializable internal data class Change(val path: String, val existed: Boolean, val remove: Boolean = false)
    @Serializable internal data class Journal(
        val profile: String, val changes: List<Change>, val hadState: Boolean,
        val hadBuild: Boolean, val committed: Boolean = false,
        val directories: List<String> = emptyList(),
        val nativeFiles: List<Change> = emptyList(),
    )

    private val root = user.canonicalFile
    private val meta = File(metadataRoot.canonicalFile, digest(root.path.toByteArray()))
    private val stateFile get() = child(meta, "installed.json")
    private val tx get() = child(meta, "transaction")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun readState(): State? = if (!stateFile.exists()) null else {
        require(stateFile.length() <= 4 * 1024 * 1024) { "内置方案版本记录过大" }
        json.decodeFromString<State>(stateFile.readText()).also {
            require(it.profile == root.path) { "内置方案目录已改变，请检查恢复的数据" }
            it.files.keys.forEach(::requireResource)
        }
    }

    /** Recover before checking eligibility: a crashed first installation is no longer empty. */
    fun recover() {
        if (!tx.exists()) return
        // mkdir and the first atomic owner write are separate crash points. An empty
        // directory (or its incomplete owner temp file) cannot contain an applied plan.
        if (tx.list()?.all { it == "owner.tmp" } == true) { removeTree(tx); return }
        val owner = child(tx, "owner")
        require(owner.isFile && owner.readText() == OWNER) { "内置方案恢复目录归属不明：$tx" }
        val log = child(tx, "journal.json")
        if (log.exists()) {
            require(log.length() <= 4 * 1024 * 1024)
            val journal = json.decodeFromString<Journal>(log.readText())
            require(journal.profile == root.path)
            require(journal.changes.size <= 4096 && journal.changes.map { it.path }.distinct().size == journal.changes.size)
            require(journal.nativeFiles.map { it.path }.toSet() == setOf("user.yaml", "installation.yaml"))
            journal.directories.forEach { requireResource(it); child(root, it) }
            journal.changes.forEach {
                if (!it.remove && it.path !in modelCustomPaths) requireResource(it.path)
                else require(!RimePersonalData.preserves(it.path) && !RimePersonalData.installationFile(it.path) &&
                    it.path.substringBefore('/') != "build")
                child(root, it.path)
                if (!journal.committed && it.existed) require(child(tx, "old/${it.path}").isFile)
            }
            journal.nativeFiles.forEach {
                child(root, it.path)
                if (!journal.committed && it.existed) require(child(tx, "native/${it.path}").isFile)
            }
            if (!journal.committed) {
                journal.changes.asReversed().forEach { change ->
                    val target = child(root, change.path)
                    if (change.existed) copyAtomic(child(tx, "old/${change.path}"), target)
                    else if (target.exists()) check(target.isFile && target.delete())
                }
                // A full copy is retained until rollback is durably marked complete. Interrupted
                // rollback is repeatable, including the generated deployment cache and metadata.
                val build = child(root, "build")
                if (build.exists()) removeTree(build)
                val oldBuild = child(tx, "build")
                if (journal.hadBuild) {
                    require(oldBuild.isDirectory)
                    copyTree(oldBuild, build)
                }
                if (journal.hadState) copyAtomic(child(tx, "installed.json"), stateFile)
                else if (stateFile.exists()) check(stateFile.delete())
                journal.nativeFiles.forEach {
                    val target = child(root, it.path)
                    if (it.existed) copyAtomic(child(tx, "native/${it.path}"), target)
                    else if (target.exists()) check(target.isFile && target.delete())
                }
                journal.directories.sortedByDescending { it.length }.forEach {
                    val directory = child(root, it)
                    if (directory.isDirectory && directory.list().isNullOrEmpty()) check(directory.delete())
                }
                FileUtil.writeAtomically(log, json.encodeToString(journal.copy(committed = true)))
            }
        }
        removeTree(tx)
    }

    /** Returns whether a new resource transaction was deployed. [start] must set the backend's
     * real started flag; [stop] is its existing native stop callback, never a second lifecycle. */
    fun activate(eligible: Boolean, start: (changed: Boolean) -> Unit, stop: () -> Unit,
                 verify: (Manifest, firstInstall: Boolean) -> Unit,
                 recovered: (Throwable) -> Unit = {}): Boolean {
        recover()
        val previous = readState()
        if (previous == null && (!eligible || containsSchemeFiles())) {
            start(false)
            return false
        }
        val manifest = open("manifest.json").bufferedReader().use { reader ->
            val text = reader.readText()
            require(text.length <= 4 * 1024 * 1024)
            json.decodeFromString<Manifest>(text)
        }
        require(manifest.formatVersion == 1 && manifest.policyVersion == 1)
        require(manifest.files.size in 1..4096 && manifest.files.map { it.path }.distinct().size == manifest.files.size)
        require(manifest.contentSha256.matches(Regex("[a-f0-9]{64}")))
        manifest.files.forEach { entry ->
            requireResource(entry.path)
            require(entry.sha256.matches(Regex("[a-f0-9]{64}")) && entry.size in 0..128L * 1024 * 1024)
            require(entry.install in setOf("seed", "managed"))
        }
        if (previous?.version == manifest.contentSha256 && previous.replacementVersion == REPLACEMENT_VERSION &&
            previous.appVersion == appVersion) {
            try { start(false); verify(manifest, false) }
            catch (error: Throwable) {
                try { stop() } catch (cleanup: Throwable) { if (cleanup !== error) error.addSuppressed(cleanup) }
                throw error
            }
            return false
        }
        require(previous == null || manifest.resourceEpoch > previous.epoch ||
            (manifest.resourceEpoch == previous.epoch && manifest.contentSha256 == previous.version)) {
            "内置方案版本顺序不兼容，已保留个人数据；请使用较新版本或从备份恢复"
        }
        progress(DeploymentStage.PREPARE)
        check(meta.isDirectory || meta.mkdirs())
        check(tx.mkdir())
        FileUtil.writeAtomically(child(tx, "owner"), OWNER)
        var committed = false
        try {
            val next = linkedMapOf<String, Tracked>()
            val changes = mutableListOf<Change>()
            val conflicts = mutableListOf<String>()
            val incoming = manifest.files.associateBy { it.path }
            val required = manifest.files.sumOf { it.size } * 2 + treeSize(child(root, "build"))
            require(freeSpace(root) - required >= 32L * 1024 * 1024) { "空间不足，无法保留内置方案恢复副本" }
            manifest.files.forEach { entry ->
                val target = child(root, entry.path)
                require(!target.exists() || target.isFile) { "资源目标不是文件：${entry.path}" }
                val current = if (target.exists()) hash(target) else null
                val staged = child(tx, "new/${entry.path}")
                staged.parentFile!!.mkdirs()
                open("data/${entry.path}").use { input ->
                    FileOutputStream(staged).use { out ->
                        val buffer = ByteArray(65536)
                        var total = 0L
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= entry.size) { "内置资源长度不符：${entry.path}" }
                            out.write(buffer, 0, n)
                        }
                        require(total == entry.size)
                        out.fd.sync()
                    }
                }
                require(hash(staged) == entry.sha256) { "内置资源校验失败：${entry.path}" }
                when {
                    current == entry.sha256 -> next[entry.path] = Tracked(entry.sha256, entry.install)
                    entry.install == "seed" && target.exists() -> next[entry.path] = Tracked(install = "seed")
                    else -> {
                        changes += Change(entry.path, target.exists())
                        next[entry.path] = Tracked(entry.sha256, entry.install)
                    }
                }
            }
            // Rebuild recognized fuzzy rules and the model choice against the new schema
            // before deployment, in the same journal as resource replacement and rollback.
            val migratedSettings = mutableSetOf<String>()
            if (previous != null) LinceInputSettings.schemas.keys.forEach { schema ->
                val schemaPath = "$schema.schema.yaml"
                val customPath = "$schema.custom.yaml"
                if (schemaPath !in incoming) return@forEach
                val custom = child(root, customPath)
                if (!custom.exists()) return@forEach
                val source = child(root, schemaPath)
                val old = LinceInputSettings.Document(schema,
                    if (source.exists()) readSettings(source) else "{}\n", readSettings(custom))
                old.settingsAfterUpgrade(readSettings(child(tx, "new/$schemaPath")))?.let { updated ->
                    FileUtil.writeAtomically(child(tx, "new/$customPath"), updated)
                    changes += Change(customPath, true)
                    migratedSettings += customPath
                }
            }
            // Replace the complete scheme tree, including edits, retired dictionaries and
            // custom patches. Personal learning data never enters the replacement plan.
            BackupFileTree.visit(root, skip = { file ->
                file != root && (file.name == "build" && file.parentFile == root ||
                    RimePersonalData.preserves(file.relativeTo(root).invariantSeparatorsPath))
            }) { file ->
                val path = file.relativeTo(root).invariantSeparatorsPath
                if (file.isFile && path !in incoming && path !in migratedSettings && !RimePersonalData.installationFile(path)) {
                    changes += Change(path, true, true)
                }
            }
            require(changes.size <= 4096) { "旧方案文件过多，无法安全记录升级事务" }
            require(freeSpace(root) - changes.filter { it.existed }.sumOf { child(root, it.path).length() } -
                treeSize(child(root, "build")) >= 32L * 1024 * 1024) { "空间不足，无法保留内置方案恢复副本" }
            changes.forEach { if (it.existed) copyAtomic(child(root, it.path), child(tx, "old/${it.path}")) }
            if (stateFile.exists()) copyAtomic(stateFile, child(tx, "installed.json"))
            val nativeFiles = listOf("user.yaml", "installation.yaml").map { path ->
                val file = child(root, path)
                require(!file.exists() || file.isFile)
                if (file.exists()) copyAtomic(file, child(tx, "native/$path"))
                Change(path, file.exists())
            }
            val build = child(root, "build")
            if (build.exists()) copyTree(build, child(tx, "build"))
            val directories = changes.flatMap { change ->
                generateSequence(child(root, change.path).parentFile) { it.parentFile }
                    .takeWhile { it != root }.filter { !it.exists() }
                    .map { it.relativeTo(root).invariantSeparatorsPath }.toList()
            }.distinct()
            val journal = Journal(root.path, changes, stateFile.exists(), build.exists(),
                directories = directories, nativeFiles = nativeFiles)
            val log = child(tx, "journal.json")
            FileUtil.writeAtomically(log, json.encodeToString(journal))
            progress(DeploymentStage.APPLY)
            changes.forEach { change ->
                val target = child(root, change.path)
                if (change.remove) check(target.delete())
                else copyAtomic(child(tx, "new/${change.path}"), target)
            }
            if (build.exists()) retainDictionaryCaches(build, manifest)
            progress(DeploymentStage.COMPILE)
            start(true)
            progress(DeploymentStage.VERIFY)
            verify(manifest, previous == null)
            FileUtil.writeAtomically(stateFile, json.encodeToString(State(root.path, manifest.contentSha256,
                manifest.resourceEpoch, next, conflicts, REPLACEMENT_VERSION, appVersion)))
            FileUtil.writeAtomically(log, json.encodeToString(journal.copy(committed = true)))
            committed = true
            return true
        } catch (error: Throwable) {
            // Stop must succeed before any recovery touches files. Leave the durable journal
            // for the next process if native cannot close; do not write through a live engine.
            progress(DeploymentStage.RESTORE)
            var restored = false
            try { stop(); recover(); restored = true } catch (recovery: Throwable) {
                if (recovery !== error) error.addSuppressed(recovery)
            }
            if (restored && previous != null && error is Exception &&
                error !is java.util.concurrent.CancellationException && error !is InterruptedException) {
                try {
                    start(false)
                    verify(manifest, false)
                } catch (fallback: Throwable) {
                    if (fallback !== error) error.addSuppressed(fallback)
                    try { stop() } catch (cleanup: Throwable) { if (cleanup !== error) error.addSuppressed(cleanup) }
                    throw error
                }
                runCatching { FileUtil.writeAtomically(child(meta, "last-error.txt"), error.message ?: "资源更新失败") }
                recovered(error)
                return false
            }
            throw error
        } finally {
            if (committed) runCatching { recover() }
        }
    }

    private fun containsSchemeFiles(): Boolean {
        if (!root.exists()) return false
        var found = false
        BackupFileTree.visit(root, skip = { file ->
            file != root && (found || RimePersonalData.preserves(file.relativeTo(root).invariantSeparatorsPath))
        }) { file ->
            if (file.isFile && !RimePersonalData.installationFile(file.relativeTo(root).invariantSeparatorsPath)) found = true
        }
        return found
    }

    companion object {
        private const val OWNER = "rime-lince-android-bundle-v1\n"
        private const val REPLACEMENT_VERSION = 1
        private val modelCustomPaths = LinceInputSettings.schemas.keys.map { "$it.custom.yaml" }.toSet()
        private fun readSettings(file: File): String {
            require(file.isFile && file.length() <= RimeAssistantFiles.MAX_FILE_BYTES) {
                "模型设置文件超过读取范围：${file.name}"
            }
            return file.readText()
        }
        internal fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
        internal fun hash(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(65536)
                while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
            }
            return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        private fun requireResource(path: String) {
            require(path.split('/').all { it.isNotBlank() && it != "." && it != ".." && !it.startsWith('.') } &&
                !path.startsWith('/') && '\\' !in path && ':' !in path &&
                path.split('/').none { it in setOf("build", "sync") || it.contains("userdb") } &&
                !path.endsWith(".custom.yaml") && path !in setOf("user.yaml", "installation.yaml") &&
                !path.endsWith(".gram")) { "非法内置方案路径：$path" }
        }
        private fun child(parent: File, path: String): File {
            require(path.isNotBlank() && !path.startsWith('/') && '\\' !in path && ':' !in path &&
                path.split('/').none { it.isBlank() || it == "." || it == ".." })
            val file = File(parent, path).absoluteFile
            require(file.canonicalFile == file && file.toPath().startsWith(parent.canonicalFile.toPath())) {
                "内置方案路径包含链接或越界：$path"
            }
            return file
        }
        private fun copyAtomic(source: File, target: File) {
            check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
            FileUtil.writeAtomically(target) { out -> source.inputStream().use { it.copyTo(out) } }
        }
        private fun copyTree(source: File, target: File) {
            check(target.isDirectory || target.mkdirs())
            source.walkTopDown().forEach {
                val relative = it.relativeTo(source).invariantSeparatorsPath
                if (relative.isNotEmpty()) {
                    val from = child(source, relative)
                    val to = child(target, relative)
                    if (from.isDirectory) check(to.isDirectory || to.mkdirs()) else copyAtomic(from, to)
                }
            }
        }
        /** Keep only Rime dictionary tables it can validate against a current source file.
         * Deployment checks each table/reverse checksum and rebuilds stale data; compiled
         * schemas, prisms, removed dictionaries, and all other cache files are disposable. */
        private fun retainDictionaryCaches(build: File, manifest: Manifest) {
            val dictionaries = manifest.files.asSequence().mapNotNull { resource ->
                resource.path.takeIf { it.endsWith(".dict.yaml") }
                    ?.substringAfterLast('/')?.removeSuffix(".dict.yaml")
            }.toSet()
            val files = build.listFiles() ?: error("无法读取 Rime 编译目录：$build")
            files.forEach { file ->
                val suffix = when {
                    file.name.endsWith(".table.bin") -> ".table.bin"
                    file.name.endsWith(".reverse.bin") -> ".reverse.bin"
                    else -> null
                }
                val reusable = file.isFile && file.canonicalFile == file.absoluteFile && suffix != null &&
                    file.name.removeSuffix(suffix) in dictionaries
                if (!reusable) removeTree(file)
            }
        }
        private fun treeSize(source: File): Long {
            if (!source.exists()) return 0
            require(source.isDirectory)
            return source.walkTopDown().sumOf {
                val file = if (it == source) source else child(source, it.relativeTo(source).invariantSeparatorsPath)
                if (file.isFile) file.length() else 0L
            }
        }
        private fun removeTree(root: File) {
            root.walkBottomUp().forEach {
                require(it.canonicalFile == it.absoluteFile) { "恢复目录含链接，已保留：$it" }
                check(it.delete()) { "无法清理恢复目录：$it" }
            }
        }
    }
}
