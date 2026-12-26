/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Manages optional downloaded/imported neural reranker model bundles strictly inside
 * `noBackupFilesDir/neural-rerank/<modelId>/`, outside Rime scan paths, Android backups,
 * and WebDAV sync.
 */
internal class NeuralRerankModelStore(private val rootDir: File) {

    data class InstalledModel(
        val spec: NeuralRerankModelCatalog.ModelSpec,
        val dir: File,
        val modelFile: File,
        val vocabFile: File,
    )

    sealed class InstallResult {
        data class Success(val installed: InstalledModel) : InstallResult()
        data class Failure(val reason: String) : InstallResult()
    }

    fun modelDir(spec: NeuralRerankModelCatalog.ModelSpec): File = File(rootDir, spec.id)

    fun installed(modelId: String): InstalledModel? {
        val spec = NeuralRerankModelCatalog.ALL.firstOrNull { it.id == modelId } ?: return null
        val dir = modelDir(spec)
        val modelFile = File(dir, MODEL_FILE_NAME)
        val vocabFile = File(dir, VOCAB_FILE_NAME)
        if (!modelFile.isFile || !vocabFile.isFile) return null
        if (modelFile.length() != spec.modelBytes || vocabFile.length() != spec.vocabBytes) return null
        return InstalledModel(spec, dir, modelFile, vocabFile)
    }

    private val installedCache = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    fun isInstalled(modelId: String): Boolean =
        installedCache.getOrPut(modelId) { installed(modelId) != null }

    fun refreshCache() {
        installedCache.clear()
    }

    /**
     * Safely import a verified model bundle `.zip` matching any entry in
     * [NeuralRerankModelCatalog.ALL] (strict size cap, no path traversal, exact SHA-256).
     */
    @Synchronized
    fun importBundleZip(input: InputStream, expectedModelId: String? = null): InstallResult {
        val maxZipBytes = NeuralRerankModelCatalog.ALL.maxOf { it.zipBytes } + 64 * 1024L
        if (!rootDir.exists() && !rootDir.mkdirs()) {
            return InstallResult.Failure("无法创建模型目录")
        }
        val tmpRoot = File(rootDir, ".staging-${System.nanoTime()}")
        if (!tmpRoot.mkdirs()) {
            return InstallResult.Failure("无法创建暂存目录")
        }
        try {
            val zipTmp = File(tmpRoot, "bundle.zip")
            val zipSha = copyBoundedWithSha256(input, zipTmp, maxZipBytes)
                ?: return InstallResult.Failure("模型包体积异常")
            val spec = if (expectedModelId != null) {
                val expected = NeuralRerankModelCatalog.byId(expectedModelId)
                if (!zipSha.equals(expected.zipSha256, ignoreCase = true) || zipTmp.length() != expected.zipBytes) {
                    // Also allow matching the other official model if user picked its zip explicitly.
                    NeuralRerankModelCatalog.byZipSha256(zipSha)
                        ?: return InstallResult.Failure("模型包 SHA-256 校验失败")
                } else expected
            } else {
                NeuralRerankModelCatalog.byZipSha256(zipSha)
                    ?: return InstallResult.Failure("未识别的模型包（SHA-256 不匹配官方清单）")
            }

            if (zipTmp.length() != spec.zipBytes) {
                return InstallResult.Failure("模型包大小与清单不符")
            }

            val extractDir = File(tmpRoot, "extract").apply { mkdirs() }
            var gotModel = false
            var gotVocab = false
            ZipInputStream(zipTmp.inputStream().buffered()).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }
                    // Reject any path traversal or nested unexpected files (RULES DATA-09).
                    val name = entry.name
                    if (name.contains('/') || name.contains('\\') || name.contains("..")) {
                        return InstallResult.Failure("模型包包含非法路径")
                    }
                    when (name) {
                        MODEL_FILE_NAME -> {
                            val outFile = File(extractDir, MODEL_FILE_NAME)
                            val sha = copyBoundedWithSha256(zis, outFile, spec.modelBytes)
                                ?: return InstallResult.Failure("model.onnx 大小超出限制")
                            if (outFile.length() != spec.modelBytes || !sha.equals(spec.modelSha256, ignoreCase = true)) {
                                return InstallResult.Failure("model.onnx 校验失败")
                            }
                            gotModel = true
                        }
                        VOCAB_FILE_NAME -> {
                            val outFile = File(extractDir, VOCAB_FILE_NAME)
                            val sha = copyBoundedWithSha256(zis, outFile, spec.vocabBytes)
                                ?: return InstallResult.Failure("vocab-pruned.txt 大小超出限制")
                            if (outFile.length() != spec.vocabBytes || !sha.equals(spec.vocabSha256, ignoreCase = true)) {
                                return InstallResult.Failure("vocab-pruned.txt 校验失败")
                            }
                            gotVocab = true
                        }
                        NOTICE_FILE_NAME -> {
                            val outFile = File(extractDir, NOTICE_FILE_NAME)
                            copyBoundedWithSha256(zis, outFile, MAX_NOTICE_BYTES)
                        }
                    }
                    zis.closeEntry()
                }
            }
            if (!gotModel || !gotVocab) {
                return InstallResult.Failure("模型包缺少必需文件")
            }

            // Atomic directory swap on the same filesystem.
            val targetDir = modelDir(spec)
            val backupDir = File(rootDir, ".old-${spec.id}-${System.nanoTime()}")
            if (targetDir.exists()) {
                if (!targetDir.renameTo(backupDir)) {
                    backupDir.deleteRecursively()
                    if (!targetDir.renameTo(backupDir)) {
                        return InstallResult.Failure("无法替换旧模型目录")
                    }
                }
            }
            if (!extractDir.renameTo(targetDir)) {
                if (backupDir.exists()) backupDir.renameTo(targetDir)
                return InstallResult.Failure("无法提交新模型目录")
            }
            backupDir.deleteRecursively()
            installedCache[spec.id] = true
            val installed = installed(spec.id)
                ?: return InstallResult.Failure("安装后校验失败")
            return InstallResult.Success(installed)
        } catch (e: IOException) {
            return InstallResult.Failure("读写失败：${e.javaClass.simpleName}")
        } finally {
            tmpRoot.deleteRecursively()
        }
    }

    /**
     * Download a configured official model bundle over HTTPS and verify SHA-256 before committing.
     * Refuses blank or non-HTTPS URLs.
     */
    fun downloadModel(spec: NeuralRerankModelCatalog.ModelSpec): InstallResult {
        val url = spec.downloadUrl.trim()
        if (url.isEmpty()) return InstallResult.Failure("尚未配置远程下载地址，请先使用本地导入")
        if (!url.startsWith("https://")) return InstallResult.Failure("仅支持 HTTPS 下载地址")
        val client = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
        return try {
            val req = Request.Builder().url(url).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return InstallResult.Failure("下载失败：HTTP ${resp.code}")
                val body = resp.body ?: return InstallResult.Failure("响应为空")
                val len = body.contentLength()
                if (len > 0 && len != spec.zipBytes) {
                    return InstallResult.Failure("远程文件大小与清单不符")
                }
                body.byteStream().use { importBundleZip(it, expectedModelId = spec.id) }
            }
        } catch (e: IOException) {
            InstallResult.Failure("网络错误：${e.javaClass.simpleName}")
        }
    }

    @Synchronized
    fun delete(modelId: String): Boolean {
        val spec = NeuralRerankModelCatalog.ALL.firstOrNull { it.id == modelId } ?: return false
        val dir = modelDir(spec)
        installedCache[modelId] = false
        return if (dir.exists()) dir.deleteRecursively() else true
    }

    @Synchronized
    fun deleteAll() {
        NeuralRerankModelCatalog.ALL.forEach { delete(it.id) }
    }

    private fun copyBoundedWithSha256(input: InputStream, dest: File, maxBytes: Long): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        var total = 0L
        FileOutputStream(dest).use { out ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                digest.update(buf, 0, n)
                out.write(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val DIR_NAME = "neural-rerank"
        const val MODEL_FILE_NAME = "model.onnx"
        const val VOCAB_FILE_NAME = "vocab-pruned.txt"
        const val NOTICE_FILE_NAME = "NOTICE.md"
        private const val MAX_NOTICE_BYTES = 64 * 1024L

        @Volatile
        private var instance: NeuralRerankModelStore? = null

        fun get(context: Context): NeuralRerankModelStore =
            instance ?: synchronized(this) {
                instance ?: NeuralRerankModelStore(File(context.noBackupFilesDir, DIR_NAME)).also {
                    instance = it
                }
            }
    }
}
