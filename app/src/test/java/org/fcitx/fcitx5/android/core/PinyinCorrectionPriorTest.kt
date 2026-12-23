/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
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

    @Test fun `only full pinyin opens the prior once off the caller thread`() = runBlocking {
        val caller = Thread.currentThread()
        val bytes = fixture()
        val opens = mutableListOf<Thread>()
        val search = PinyinCorrectionSearch(
            openPrior = {
                opens.add(Thread.currentThread())
                bytes.inputStream()
            },
            onUnavailable = { throw it },
        )
        assertEquals(PinyinCorrection.rankedVariants("ni'hc", "double_pinyin"),
            search.rankedVariants("ni'hc", "double_pinyin"))
        assertTrue(opens.isEmpty())

        val expected = PinyinCorrection.rankedVariants("niho", "lince",
            PinyinCorrectionPrior.read(bytes.inputStream()))
        repeat(2) {
            assertEquals(expected, search.rankedVariants("niho", "lince"))
            assertSame(caller, Thread.currentThread())
        }
        assertNotSame(caller, opens.single())
    }

    @Test fun `a broken bundled prior falls back without retrying every edit`() = runBlocking {
        var failures = 0
        val search = PinyinCorrectionSearch(
            openPrior = { fixture().copyOf(5).inputStream() },
            onUnavailable = { failures++ },
        )
        for (raw in listOf("niho", "nihao")) {
            assertEquals(PinyinCorrection.rankedVariants(raw, "lince"), search.rankedVariants(raw, "lince"))
        }
        assertEquals(1, failures)
    }

    @Test fun `cancelled first load does not cache an unavailable prior`() = runBlocking {
        var attempts = 0
        val search = PinyinCorrectionSearch(
            openPrior = {
                if (++attempts == 1) throw CancellationException("obsolete edit")
                fixture().inputStream()
            },
            onUnavailable = { fail("Cancellation reported as a broken prior") },
        )
        try {
            search.rankedVariants("niho", "lince")
            fail("Cancelled search returned variants")
        } catch (_: CancellationException) {
        }
        val prior = PinyinCorrectionPrior.read(fixture().inputStream())
        assertEquals(PinyinCorrection.rankedVariants("niho", "lince", prior),
            search.rankedVariants("niho", "lince"))
    }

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
        val cancelled = CancellationException()
        try {
            PinyinCorrection.rankedVariants("niho", "lince",
                PinyinCorrectionPrior.read(fixture().inputStream())) {
                if (++checks > originalChecks) throw cancelled
            }
            fail("Cancelled reranking returned a result")
        } catch (error: CancellationException) {
            assertSame(cancelled, error)
        }
    }
}
