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

    private fun priorBytes(labels: List<String>, cost: (Int, Int) -> Int): ByteArray =
        ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { data ->
                data.writeInt(0x4c435031)
                data.writeShort(labels.size)
                for (label in labels) {
                    data.writeByte(label.length)
                    data.writeBytes(label)
                }
                for (previous in 0..labels.size) for (id in labels.indices) {
                    data.writeShort(cost(previous, id))
                }
            }
        }.toByteArray()

    private fun referenceCost(labels: List<String>, cost: (Int, Int) -> Int, raw: String): Double {
        val ids = labels.withIndex().associate { it.value to it.index }
        val width = labels.size
        val paths = Array(raw.length + 1) { mutableMapOf<Int, Double>() }
        paths[0][0] = 0.0
        for (start in raw.indices) {
            if (raw[start] == '\'') {
                paths[start + 1].putAll(paths[start])
                continue
            }
            for (end in start + 1..minOf(raw.length, start + 6)) {
                val id = ids[raw.substring(start, end)] ?: continue
                for ((previous, score) in paths[start]) {
                    val next = score + cost(previous, id) / 256.0
                    val row = paths[end]
                    row[id + 1] = minOf(row[id + 1] ?: Double.POSITIVE_INFINITY, next)
                }
            }
        }
        return paths.last().values.minOrNull() ?: Double.POSITIVE_INFINITY
    }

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

    @Test fun `syllable ids and pair costs expose the raw table with strict bounds`() {
        val prior = PinyinCorrectionPrior.read(fixture().inputStream())
        assertEquals(0, prior.syllableId("ni"))
        assertEquals(1, prior.syllableId("hao"))
        assertEquals(2, prior.syllableId("na"))
        assertEquals(3, prior.syllableId("ho"))
        assertEquals(-1, prior.syllableId("zz"))
        assertEquals(-1, prior.syllableId(""))
        assertEquals(2560, prior.pairCostUnits(0, 0))
        assertEquals(256, prior.pairCostUnits(1, 1))
        assertEquals(2560, prior.pairCostUnits(4, 3))
        assertEquals(10.0, prior.pairCost(0, 0), 0.0)
        assertEquals(1.0, prior.pairCost(1, 1), 0.0)
        for ((previous, id) in listOf(-1 to 0, 5 to 0, 0 to -1, 0 to 4)) {
            try {
                prior.pairCostUnits(previous, id)
                fail("Accepted invalid pair ($previous, $id)")
            } catch (_: IllegalArgumentException) {
            }
        }
    }

    @Test fun `integer cost matches the reference DP including apostrophes and unknown input`() {
        val labels = listOf("a", "ai", "an", "na", "n", "i", "ni", "hao", "ho", "o")
        fun cost(previous: Int, id: Int): Int = (previous * 37 + id * 17 + 5) % 60 + 1
        val prior = PinyinCorrectionPrior.read(priorBytes(labels, ::cost).inputStream())
        val raws = mutableListOf(
            "", "'", "''", "a", "an", "anana", "a'nana", "ni", "nihao", "ni'hao", "ni''hao",
            "ni'hao'na", "nihaoz", "zz", "haoni", "ha'o", "o'ni'hao", "n'ih'ao", "aian",
            "a'an", "nihaoni", "nihaonihao", "niHao", "ni2",
        )
        val random = kotlin.random.Random(42)
        val alphabet = "anih'o"
        repeat(300) {
            raws.add(buildString {
                repeat(random.nextInt(0, 14)) { append(alphabet[random.nextInt(alphabet.length)]) }
            })
        }
        for (raw in raws) {
            val expected = referenceCost(labels, ::cost, raw)
            val actual = prior.cost(raw)
            if (expected.isInfinite()) assertTrue("$raw -> $actual", actual.isInfinite())
            else assertEquals(raw, expected, actual, 0.0)
        }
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
