/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.spatial

import android.content.Context
import android.os.Build
import android.os.UserManager
import org.fcitx.fcitx5.android.core.SpatialLearningPermit
import org.fcitx.fcitx5.android.core.SpatialSessionIdentity
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialKeyId
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialLayoutVariant
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialModel
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialOneHandMode
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialOrientation
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialProfileKey
import org.fcitx.fcitx5.android.input.keyboard.spatial.SpatialSide
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.CRC32

/**
 * Synchronous bounded aggregate IO; never call from the touch path. The caller serializes model
 * access, or supplies a detached model on its existing IO scope. No executor, engine state, text,
 * raw input, touch coordinates, consent setting or backup registration is owned by this class.
 * A File constructor is for JVM tests or an already verified credential-protected directory only.
 */
internal class SpatialModelStore(
    private val directory: File,
    val model: SpatialModel = SpatialModel(),
    private val maximumBytes: Int = 256 * 1024,
) {
    constructor(context: Context, model: SpatialModel = SpatialModel(), maximumBytes: Int = 256 * 1024) :
        this(protectedDirectory(context), model, maximumBytes)

    private val storageFile = File(directory, FILE_NAME)
    private val temporaryFile = File(directory, "$FILE_NAME.tmp")
    private val maximumPayloadBytes = maximumBytes / 2 // Old file plus atomic staging share this total budget.
    private var revoked = false

    init { require(maximumBytes in 128..1024 * 1024) }

    /** Returns false for absent, revoked, unsupported or corrupt data; corrupt known files are erased. */
    @Synchronized
    fun load(): Boolean {
        model.clear()
        if (revoked) return false
        try {
            checkPaths()
            erase(temporaryFile) // An interrupted write never supersedes a complete previous snapshot.
            if (!storageFile.exists()) return false
            val bytes = storageFile.inputStream().use { input ->
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(4096)
                while (buffer.size() <= maximumPayloadBytes) {
                    val read = input.read(chunk, 0, minOf(chunk.size, maximumPayloadBytes + 1 - buffer.size()))
                    if (read == -1) break
                    buffer.write(chunk, 0, read)
                }
                buffer.toByteArray()
            }
            if (bytes.size > maximumPayloadBytes || bytes.size < 20) throw IOException("Invalid spatial snapshot size")
            val payloadLength = bytes.size - java.lang.Long.BYTES
            val checksum = CRC32().also { it.update(bytes, 0, payloadLength) }.value
            val expected = DataInputStream(ByteArrayInputStream(bytes, payloadLength, java.lang.Long.BYTES)).use { it.readLong() }
            if (checksum != expected) throw IOException("Invalid spatial snapshot checksum")
            val records = DataInputStream(ByteArrayInputStream(bytes, 0, payloadLength)).use { input ->
                if (input.readInt() != MAGIC || input.readInt() != SCHEMA_VERSION) throw IOException("Unsupported spatial snapshot")
                val size = input.readInt()
                if (size !in 0..model.config.maxProfiles * model.config.maxKeysPerProfile) throw IOException("Invalid spatial record count")
                val result = ArrayList<SpatialModel.Record>(size)
                repeat(size) {
                    val profile = SpatialProfileKey(enumValue(input.readUnsignedByte()), enumValue(input.readUnsignedByte()),
                        enumValue(input.readUnsignedByte()), readBoolean(input), input.readUTF())
                    val key = readKey(input)
                    val dx = input.readFloat()
                    val dy = input.readFloat()
                    val count = input.readLong()
                    val confusionSize = input.readUnsignedByte()
                    if (confusionSize > model.config.maxConfusionsPerKey) throw IOException("Invalid spatial confusion count")
                    val confusions = LinkedHashMap<SpatialKeyId, Int>()
                    repeat(confusionSize) {
                        if (confusions.put(readKey(input), input.readInt()) != null) throw IOException("Duplicate spatial confusion")
                    }
                    result.add(SpatialModel.Record(profile, key, SpatialModel.KeyState(dx, dy, count, confusions)))
                }
                if (input.read() != -1) throw IOException("Unexpected spatial snapshot suffix")
                result
            }
            if (!model.replaceRecords(records)) throw IOException("Invalid spatial aggregates")
            return true
        } catch (_: IOException) {
            clear()
        } catch (_: IllegalArgumentException) {
            clear()
        }
        return false
    }

    @Synchronized
    fun save(permit: SpatialLearningPermit, identity: SpatialSessionIdentity): Boolean {
        if (revoked || !permit.matches(identity)) return false
        try {
            checkPaths()
            val bytes = encode()
            if (bytes.size > maximumPayloadBytes || storageFile.length() > maximumPayloadBytes) return false
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create spatial directory")
            checkPaths()
            FileOutputStream(temporaryFile).use { output -> output.write(bytes); output.fd.sync() }
            if (!temporaryFile.renameTo(storageFile)) throw IOException("Cannot replace spatial snapshot")
            return true
        } catch (_: IOException) {
            return false
        } finally {
            // Only a known, unlinked staging path is ever touched.
            if (directory.canonicalFile == directory.absoluteFile && temporaryFile.canonicalFile == temporaryFile.absoluteFile) {
                erase(temporaryFile)
            }
        }
    }

    /** Erasure failures propagate: callers must not report a successful privacy reset after an IO error. */
    @Synchronized
    fun clear() {
        model.clear()
        checkPaths()
        erase(temporaryFile)
        erase(storageFile)
    }

    /** A revoked instance can never write again, including a delayed save queued before revoke. */
    @Synchronized
    fun revoke() {
        revoked = true
        clear()
    }

    private fun encode(): ByteArray {
        val buffer = ByteArrayOutputStream()
        DataOutputStream(buffer).use { output ->
            val records = model.records()
            output.writeInt(MAGIC)
            output.writeInt(SCHEMA_VERSION)
            output.writeInt(records.size)
            for ((profile, key, state) in records) {
                output.writeByte(profile.orientation.ordinal)
                output.writeByte(profile.layoutVariant.ordinal)
                output.writeByte(profile.oneHandMode.ordinal)
                output.writeBoolean(profile.floating)
                output.writeUTF(profile.layoutFingerprint)
                writeKey(output, key)
                output.writeFloat(state.dx)
                output.writeFloat(state.dy)
                output.writeLong(state.count)
                output.writeByte(state.confusionCounts.size)
                for ((target, count) in state.confusionCounts) {
                    writeKey(output, target)
                    output.writeInt(count)
                }
                if (buffer.size() + java.lang.Long.BYTES > maximumPayloadBytes) throw IOException("Spatial snapshot capacity exceeded")
            }
        }
        val payload = buffer.toByteArray()
        val checksum = CRC32().also { it.update(payload) }.value
        DataOutputStream(buffer).use { it.writeLong(checksum) }
        return buffer.toByteArray()
    }

    private fun checkPaths() {
        if (directory.absoluteFile != directory.canonicalFile ||
            storageFile.absoluteFile != storageFile.canonicalFile ||
            temporaryFile.absoluteFile != temporaryFile.canonicalFile
        ) throw IOException("Spatial directory must not contain links")
    }

    private fun erase(file: File) {
        if (file.exists() && !file.delete()) throw IOException("Cannot erase spatial snapshot")
    }

    private inline fun <reified T : Enum<T>> enumValue(ordinal: Int): T =
        enumValues<T>().getOrNull(ordinal) ?: throw IOException("Invalid spatial enum")

    private fun readBoolean(input: DataInputStream): Boolean = when (input.readUnsignedByte()) {
        0 -> false
        1 -> true
        else -> throw IOException("Invalid spatial boolean")
    }

    private fun readKey(input: DataInputStream): SpatialKeyId =
        SpatialKeyId(input.readUnsignedByte(), input.readUnsignedShort(), enumValue(input.readUnsignedByte()), input.readUnsignedByte())

    private fun writeKey(output: DataOutputStream, key: SpatialKeyId) {
        output.writeByte(key.row)
        output.writeShort(key.column)
        output.writeByte(key.side.ordinal)
        output.writeByte(key.occurrence)
    }

    companion object {
        const val DIRECTORY_NAME = "keyboard-spatial"
        const val FILE_NAME = "model-v1"
        private const val MAGIC = 0x4c53504d
        private const val SCHEMA_VERSION = 1

        private fun protectedDirectory(context: Context): File {
            // Check the supplied Context before obtaining an application Context or touching storage.
            if (Build.VERSION.SDK_INT >= 24) {
                check(!context.isDeviceProtectedStorage) { "Spatial learning requires credential-protected storage" }
                check(runCatching { context.getSystemService(UserManager::class.java)?.isUserUnlocked == true }.getOrDefault(false)) {
                    "Spatial learning is unavailable before unlock"
                }
            }
            val application = context.applicationContext ?: context
            if (Build.VERSION.SDK_INT >= 24) {
                check(!application.isDeviceProtectedStorage) { "Spatial learning requires a protected application Context" }
            }
            return File(application.noBackupFilesDir, DIRECTORY_NAME)
        }
    }
}
