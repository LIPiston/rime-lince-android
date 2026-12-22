/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.*
import org.junit.Test

class PinyinCorrectionPriorTest {
    private fun fixture(): ByteArray = ByteArrayOutputStream().also { bytes ->
        DataOutputStream(bytes).use { data ->
            data.writeInt(0x4c435031)
            data.writeShort(4)
            listOf("ni", "hao", "na", "ho").forEach {
                data.writeByte(it.length)
                data.writeBytes(it)
            }
            repeat(5) { previous -> repeat(4) { current ->
                data.writeShort(if (previous == 1 && current == 1) 256 else 2560)
            } }
        }
    }.toByteArray()

    @Test fun `bigrams preserve boundaries and do not invent an unparsed suffix`() {
        val prior = PinyinCorrectionPrior.read(fixture().inputStream())
        assertEquals(11.0, prior.cost("nihao"), 0.0)
        assertEquals(prior.cost("nihao"), prior.cost("ni'hao"), 0.0)
        assertEquals(20.0, prior.cost("naho"), 0.0)
        assertTrue(prior.cost("nihaoz").isInfinite())
    }

    @Test fun `prior changes search order while keeping spellings and final keyboard costs`() {
        val prior = PinyinCorrectionPrior.read(fixture().inputStream())
        val before = PinyinCorrection.rankedVariants("niho", "lince")
        val after = PinyinCorrection.rankedVariants("niho", "lince", prior)
        assertEquals(before.associate { it.input to it.editCost }, after.associate { it.input to it.editCost })
        assertEquals("The keyboard's strongest path must remain reachable with one probe",
            before.first().input, after.first().input)
        assertTrue(after.indexOfFirst { it.input == "nihao" } < before.indexOfFirst { it.input == "nihao" })
        assertEquals(PinyinCorrection.rankedVariants("ni'hc", "double_pinyin"),
            PinyinCorrection.rankedVariants("ni'hc", "double_pinyin", prior))
    }

    @Test fun `ambiguous segmentation compares complete paths across syllable boundaries`() {
        val bytes = ByteArrayOutputStream().also { output ->
            DataOutputStream(output).use { data ->
                data.writeInt(0x4c435031)
                data.writeShort(3)
                listOf("a", "an", "na").forEach {
                    data.writeByte(it.length)
                    data.writeBytes(it)
                }
                listOf(5, 1, 5, 8, 8, 1, 1, 8, 8, 8, 8, 1).forEach {
                    data.writeShort(it * 256)
                }
            }
        }.toByteArray()
        val prior = PinyinCorrectionPrior.read(bytes.inputStream())
        assertEquals(3.0, prior.cost("anana"), 0.0) // an + a + na
        assertEquals(7.0, prior.cost("a'nana"), 0.0) // a + na + na
    }

    @Test fun `corrupt truncated oversized and trailing prior data are rejected`() {
        val bytes = fixture()
        for (bad in listOf(bytes.copyOf(5), bytes.copyOf(bytes.size - 1), bytes + 0,
            bytes.clone().also { it[0] = 0 }, bytes.clone().also { it[4] = 127 },
            bytes.clone().also { it[6] = 7 }, bytes.clone().also { it[7] = 65 },
            bytes.clone().also { it[15] = 'i'.code.toByte() },
            bytes.clone().also { it[it.lastIndex - 1] = 127 })) {
            try {
                PinyinCorrectionPrior.read(bad.inputStream())
                fail("Invalid prior was accepted")
            } catch (_: java.io.EOFException) {
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test fun `cancellation is checked while reranking with a prior`() {
        var originalChecks = 0
        PinyinCorrection.rankedVariants("niho", "lince") { originalChecks++ }
        var checks = 0
        val cancelled = java.util.concurrent.CancellationException()
        try {
            PinyinCorrection.rankedVariants("niho", "lince",
                PinyinCorrectionPrior.read(fixture().inputStream())) {
                if (++checks > originalChecks) throw cancelled
            }
            fail("Cancelled reranking returned a result")
        } catch (error: java.util.concurrent.CancellationException) {
            assertSame(cancelled, error)
        }
    }
}
