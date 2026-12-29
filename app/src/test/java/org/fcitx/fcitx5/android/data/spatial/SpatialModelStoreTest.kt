/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.spatial

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.UserManager
import org.fcitx.fcitx5.android.core.SpatialLearningPermit
import org.fcitx.fcitx5.android.core.SpatialSessionIdentity
import org.fcitx.fcitx5.android.input.keyboard.spatial.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.util.zip.CRC32

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class SpatialModelStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val profile = SpatialProfileKey(SpatialOrientation.PORTRAIT, SpatialLayoutVariant.DOCKED,
        SpatialOneHandMode.OFF, false, "0123456789abcdef")
    private val a = SpatialKeyId(0, 0)
    private val b = SpatialKeyId(0, 1, SpatialSide.RIGHT, 1)
    private val identity = SpatialSessionIdentity(1, 2, 3, 4)
    private val permit = SpatialLearningPermit(true, 1, 2, 3, 4)
    private fun trained(): SpatialModel = SpatialModel().also { model ->
        repeat(35) {
            assertTrue(model.update(SpatialSample(profile, 7, a, b, -0.51f, 0.03f, listOf(b)), 7))
        }
    }
    private fun file(directory: File) = File(directory, SpatialModelStore.FILE_NAME)
    private fun staging(directory: File) = File(directory, SpatialModelStore.FILE_NAME + ".tmp")
    private fun repairChecksum(bytes: ByteArray): ByteArray {
        val end = bytes.size - java.lang.Long.BYTES
        ByteBuffer.wrap(bytes, end, java.lang.Long.BYTES).putLong(CRC32().also { it.update(bytes, 0, end) }.value)
        return bytes
    }

    @Test fun fileConstructorRoundTripsOnlyDetachedAggregates() {
        val directory = temporary.newFolder()
        val model = trained()
        val expected = model.records()
        val store = SpatialModelStore(directory, model)
        assertTrue(store.save(permit, identity))
        assertTrue(file(directory).isFile)
        assertFalse(staging(directory).exists())
        val loaded = SpatialModelStore(directory)
        assertTrue(loaded.load())
        assertEquals(expected, loaded.model.records())
        assertTrue(loaded.model.isActive(profile, b))
        val bytes = file(directory).readBytes().toString(Charsets.ISO_8859_1)
        for (forbidden in listOf("rawX", "rawY", "rawInput", "chosenText", "touchId", "packageName")) {
            assertFalse(bytes.contains(forbidden))
        }
    }

    @Test fun missingFileAndStaleTemporarySnapshotDoNotRestoreEvidence() {
        val directory = temporary.newFolder()
        staging(directory).writeBytes(byteArrayOf(1, 2, 3))
        val store = SpatialModelStore(directory, trained())
        assertFalse(store.load())
        assertTrue(store.model.records().isEmpty())
        assertFalse(staging(directory).exists())
    }

    @Test fun interruptedWriteKeepsPreviousCompleteSnapshot() {
        val directory = temporary.newFolder()
        val store = SpatialModelStore(directory, trained())
        assertTrue(store.save(permit, identity))
        val expected = store.model.records()
        staging(directory).writeText("incomplete")
        val loaded = SpatialModelStore(directory)
        assertTrue(loaded.load())
        assertEquals(expected, loaded.model.records())
        assertFalse(staging(directory).exists())
    }

    @Test fun corruptedUnsupportedAndTruncatedDataRecoverToEmpty() {
        for (mode in 0..5) {
            val directory = temporary.newFolder()
            val store = SpatialModelStore(directory, trained())
            assertTrue(store.save(permit, identity))
            val original = file(directory).readBytes()
            val invalid = when (mode) {
                0 -> original.copyOf(10)
                1 -> original.copyOf().also { it[15] = (it[15].toInt() xor 0x40).toByte() }
                2 -> repairChecksum(original.copyOf().also { ByteBuffer.wrap(it, 4, 4).putInt(999) })
                3 -> repairChecksum(original.copyOf().also { ByteBuffer.wrap(it, 8, 4).putInt(Int.MAX_VALUE) })
                4 -> repairChecksum(original.copyOf().also { it[12] = 99 })
                else -> repairChecksum(original.copyOf().also { it[15] = 2 })
            }
            file(directory).writeBytes(invalid)
            assertFalse(store.load())
            assertTrue(store.model.records().isEmpty())
            assertFalse(file(directory).exists())
            assertFalse(staging(directory).exists())
        }
    }

    @Test fun malformedValuesWithValidChecksumAreStillRejected() {
        val directory = temporary.newFolder()
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(0x4c53504d)
            out.writeInt(1)
            out.writeInt(1)
            out.writeByte(0)
            out.writeByte(0)
            out.writeByte(0)
            out.writeBoolean(false)
            out.writeUTF("0123456789abcdef")
            out.writeByte(0)
            out.writeShort(0)
            out.writeByte(0)
            out.writeByte(0)
            out.writeFloat(Float.NaN)
            out.writeFloat(0f)
            out.writeLong(30)
            out.writeByte(0)
        }
        val payload = bytes.toByteArray()
        DataOutputStream(bytes).use { it.writeLong(CRC32().also { crc -> crc.update(payload) }.value) }
        file(directory).writeBytes(bytes.toByteArray())
        val store = SpatialModelStore(directory, trained())
        assertFalse(store.load())
        assertTrue(store.model.records().isEmpty())
        assertFalse(file(directory).exists())
    }

    @Test fun staleDeniedAndUnknownPermissionsCannotCreateDirectories() {
        val directory = File(temporary.root, "absent")
        val store = SpatialModelStore(directory, trained())
        assertFalse(store.save(SpatialLearningPermit.DENIED, identity))
        for (current in listOf(identity.copy(generation = 2), identity.copy(inputEpoch = 3),
            identity.copy(policyRevision = 4), identity.copy(consentToken = 5), identity.copy(consentToken = 0))) {
            assertFalse(store.save(permit, current))
        }
        assertFalse(directory.exists())
    }

    @Test fun revokeImmediatelyErasesMemoryAndKnownFilesAndFencesDelayedSave() {
        val directory = temporary.newFolder()
        val store = SpatialModelStore(directory, trained())
        assertTrue(store.save(permit, identity))
        staging(directory).writeText("unfinished")
        val unrelated = File(directory, "unrelated")
        unrelated.writeText("preserve")
        store.revoke()
        assertTrue(store.model.records().isEmpty())
        assertFalse(file(directory).exists())
        assertFalse(staging(directory).exists())
        store.model.replaceRecords(trained().records())
        assertFalse(store.save(permit, identity))
        assertFalse(store.load())
        assertTrue(store.model.records().isEmpty())
        assertEquals("preserve", unrelated.readText())
    }

    @Test fun clearErasesAggregatesButPermitsAFutureExplicitSave() {
        val directory = temporary.newFolder()
        val store = SpatialModelStore(directory, trained())
        assertTrue(store.save(permit, identity))
        store.clear()
        assertTrue(store.model.records().isEmpty())
        assertFalse(file(directory).exists())
        store.model.replaceRecords(trained().records())
        assertTrue(store.save(permit, identity))
    }

    @Test fun totalBudgetIncludesBothOldSnapshotAndStaging() {
        val directory = temporary.newFolder()
        val initial = SpatialModelStore(directory, trained())
        assertTrue(initial.save(permit, identity))
        val original = file(directory).readBytes()
        val limited = SpatialModelStore(directory, trained(), maximumBytes = 128)
        assertFalse(limited.save(permit, identity))
        assertArrayEquals(original, file(directory).readBytes())
        assertFalse(staging(directory).exists())
        file(directory).writeBytes(ByteArray(1025))
        val bounded = SpatialModelStore(directory, maximumBytes = 1024)
        assertFalse(bounded.load())
        assertFalse(file(directory).exists())
    }

    @Test fun linkedStorageIsRefusedWithoutChangingExternalFiles() {
        val directory = temporary.newFolder()
        val outside = temporary.newFile()
        outside.writeText("keep")
        Files.createSymbolicLink(file(directory).toPath(), outside.toPath())
        val store = SpatialModelStore(directory, trained())
        assertFalse(store.save(permit, identity))
        assertThrows(IOException::class.java) { store.clear() }
        assertEquals("keep", outside.readText())
        assertTrue(store.model.records().isEmpty())
    }

    @Test fun applicationContextUsesProtectedNoBackupDirectory() {
        val application = RuntimeEnvironment.getApplication()
        val user = application.getSystemService(UserManager::class.java)
        shadowOf(user).setUserUnlocked(true)
        val root = temporary.newFolder()
        val context = object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = root
        }
        val store = SpatialModelStore(context, trained())
        assertTrue(store.save(permit, identity))
        assertTrue(File(File(root, "keyboard-spatial"), "model-v1").isFile)
    }

    @Test fun lockedUserAndDeviceProtectedContextAreRejectedBeforeStorageAccess() {
        val application = RuntimeEnvironment.getApplication()
        val user = application.getSystemService(UserManager::class.java)
        val context = object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = this
            override fun getNoBackupFilesDir(): File = throw AssertionError("Storage accessed before permission")
        }
        shadowOf(user).setUserUnlocked(false)
        try {
            assertThrows(IllegalStateException::class.java) { SpatialModelStore(context) }
        } finally {
            shadowOf(user).setUserUnlocked(true)
        }
        val device = object : ContextWrapper(context) {
            override fun isDeviceProtectedStorage(): Boolean = true
        }
        assertThrows(IllegalStateException::class.java) { SpatialModelStore(device) }
    }
}
