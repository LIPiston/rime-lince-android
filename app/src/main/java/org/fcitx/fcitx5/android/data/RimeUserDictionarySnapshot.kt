/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.CodingErrorAction

/** A private, bounded copy of a Rime sync snapshot; never opens a live user database. */
internal object RimeUserDictionarySnapshot {
    const val DIRECTORY = "userdb-import"
    private const val SUFFIX = ".userdb.txt"
    private const val MAX_BYTES = 128L * 1024 * 1024
    private const val MAX_LINE = 64 * 1024
    data class Info(val dictionary: String, val entries: Int)
    data class Prepared(val file: File, val info: Info)

    fun prepare(input: InputStream, cache: File, checkCancelled: () -> Unit = {}): Prepared {
        val directory = File(cache, DIRECTORY).apply { check(isDirectory || mkdirs()) { "无法创建词库导入临时目录" } }
        val file = File.createTempFile("snapshot-", SUFFIX, directory)
        try {
            file.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                var bytes = 0L
                while (true) {
                    checkCancelled()
                    val count = input.read(buffer)
                    if (count < 0) break
                    bytes += count
                    require(bytes <= MAX_BYTES) { "词库文件不能超过 128 MiB" }
                    output.write(buffer, 0, count)
                }
            }
            return Prepared(file, inspect(file, checkCancelled = checkCancelled))
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
    }

    fun cachedFile(cache: File, path: String): File {
        val file = File(path)
        require(file.isFile && file.name.startsWith("snapshot-") && file.name.endsWith(SUFFIX) &&
            file.canonicalFile.parentFile == File(cache, DIRECTORY).canonicalFile) { "所选词库已失效，请重新选择文件" }
        return file.canonicalFile
    }

    fun inspect(file: File, allowEmpty: Boolean = false, checkCancelled: () -> Unit = {}): Info {
        require(file.length() in 1..MAX_BYTES) { "词库文件为空或超过 128 MiB" }
        val metadata = mutableMapOf<String, String>()
        var entries = 0
        var comments = true
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        InputStreamReader(file.inputStream(), decoder).buffered().use { reader ->
            val line = StringBuilder()
            var number = 0
            fun consume() {
                checkCancelled()
                number++
                // Match Rime's TSV reader without silently normalizing Unicode in metadata.
                val text = line.toString().trimEnd(' ', '\t', '\r', '\u000B', '\u000C')
                line.setLength(0)
                require('\u0000' !in text) { "词库含有无效字符（第 $number 行）" }
                if (text.isEmpty()) return
                if (comments && text.startsWith('#')) {
                    require(text != "# Rime user dictionary export") { "请选择 userdb.txt 同步快照，不能导入导出的 TSV 词表" }
                    if (text == "# no comment") comments = false
                    else if (text.startsWith("#@")) {
                        val fields = text.drop(2).split('\t')
                        require(fields.size == 2) { "词库元数据无效（第 $number 行）" }
                        require(metadata.put(fields[0], fields[1]) == null) { "词库元数据重复：${fields[0]}" }
                    }
                    return
                }
                val fields = text.split('\t')
                require(fields.size in 2..3 && fields[0].isNotBlank() && fields[1].isNotEmpty()) {
                    "不是有效的 userdb.txt 词条（第 $number 行）"
                }
                require(fields.size == 2 || fields[2].split(' ').all { token ->
                    val value = token.substringAfter('=', "")
                    when (token.substringBefore('=')) {
                        "c" -> value.toIntOrNull() != null
                        "d" -> value.toDoubleOrNull()?.isFinite() == true
                        "t" -> value.toULongOrNull() != null
                        else -> false
                    }
                }) { "词频记录无效（第 $number 行）" }
                entries++
            }
            val buffer = CharArray(8192)
            while (true) {
                checkCancelled()
                val count = reader.read(buffer)
                if (count < 0) break
                for (i in 0 until count) {
                    if (buffer[i] == '\n') consume()
                    else {
                        require(line.length < MAX_LINE) { "词库单行过长" }
                        line.append(buffer[i])
                    }
                }
            }
            if (line.isNotEmpty()) consume()
        }
        require(metadata["/db_type"] == "userdb") { "请选择 Rime 同步生成的 userdb.txt 快照" }
        val name = metadata["/db_name"].orEmpty()
        val dictionary = name.substringBeforeLast(".userdb", name)
        // Rime derives the destination path from /db_name. Reject paths and its .temp database.
        require(dictionary.isNotBlank() && !dictionary.startsWith('.') &&
            name.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() } &&
            name == name.trim() && dictionary != "." && dictionary != "..") { "词库名称无效" }
        require(allowEmpty || entries > 0) { "词库中没有可导入的词条" }
        return Info(dictionary, entries)
    }
}
