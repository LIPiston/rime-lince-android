/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PinyinCorrectionGeometryTest {
    private fun qwertyGeometry(): List<CorrectionKeyGeometry> = buildList {
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { row, keys ->
            keys.forEachIndexed { column, key ->
                add(CorrectionKeyGeometry(
                    character = key,
                    side = 0,
                    centerX = 1f + column + row * 0.5f,
                    centerY = 1f + row,
                    width = 1f,
                    height = 1f,
                ))
            }
        }
    }

    private fun buildLayout(
        geometries: List<CorrectionKeyGeometry> = qwertyGeometry(),
    ): CorrectionKeyLayout = requireNotNull(CorrectionKeyLayout.fromGeometries(7L, geometries))

    private fun phoneGeometry(
        density: Float = 2.625f,
        widthPx: Float = 1080f,
        horizontalMarginDp: Float = 2f,
        verticalMarginDp: Float = 3f,
        rowHeightDp: Float = 44f,
    ): List<CorrectionKeyGeometry> {
        val pitchX = widthPx / 10f
        val keyWidth = pitchX - horizontalMarginDp * 2f * density
        val pitchY = rowHeightDp * density
        val keyHeight = pitchY - verticalMarginDp * 2f * density
        return buildList {
            listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEachIndexed { row, letters ->
                letters.forEachIndexed { column, key ->
                    add(CorrectionKeyGeometry(
                        character = key,
                        side = 0,
                        centerX = (column + 0.5f + row * 0.5f) * pitchX,
                        centerY = (row + 0.5f) * pitchY,
                        width = keyWidth,
                        height = keyHeight,
                    ))
                }
            }
        }
    }

    @Test fun `phone margins normalize by adjacent key center pitch`() {
        for ((density, rowHeight) in listOf(2.625f to 44f, 3.0f to 44f, 2.625f to 48f)) {
            val layout = buildLayout(phoneGeometry(density = density, rowHeightDp = rowHeight))
            assertEquals(1.0, layout.distance('j', 'h'), 1e-6)
            assertEquals(1.0, layout.distance('m', 'n'), 1e-6)
            assertEquals(1.75, layout.distance('e', 'd'), 1e-6)
            for ((a, b) in listOf('e' to 'd', 'r' to 'f', 'i' to 'k', 'j' to 'n', 'z' to 'a', 's' to 'x')) {
                val distance = layout.distance(a, b)
                assertTrue("$a-$b=$distance", distance <= 2.0)
                assertEquals(1.75, distance, 1e-6)
            }
            assertTrue(PinyinCorrection.rankedVariants("zhd", "lince", layout = layout)
                .any { it.input == "zhe" })
            assertTrue(PinyinCorrection.rankedVariants("nje", "lince", layout = layout)
                .any { it.input == "nie" })
            assertTrue(PinyinCorrection.rankedVariants("zje", "lince", layout = layout)
                .any { it.input == "zie" })

            // Residual projection uses the same pitch-normalized center delta as distance.
            val delta = requireNotNull(layout.delta('u', 'i'))
            assertEquals(1.0, delta.first, 1e-6)
            assertEquals(0.0, delta.second, 1e-6)
            val raw = "numenhao"
            fun residualCost(dx: Float): Double {
                val residuals = raw.mapIndexed { index, letter ->
                    TapResidual(letter, if (index == 1) dx else 0f, 0f)
                }
                return PinyinCorrection.rankedVariants(raw, "lince", layout = layout,
                    tapResiduals = residuals).single { it.input == "nimenhao" }.editCost
            }
            assertEquals(0.8, residualCost(0.4f), 1e-6)
            assertEquals(1.2, residualCost(-0.4f), 1e-6)
        }
    }

    @Test fun `split and narrow layouts normalize by same-side center pitch`() {
        val base = phoneGeometry()
        val split = base.map {
            if (it.centerX >= 540f) it.copy(side = 1, centerX = it.centerX + 60f)
            else it.copy(side = 0)
        }
        val splitLayout = buildLayout(split)
        assertEquals(1.0, splitLayout.distance('a', 's'), 1e-6)
        assertEquals(1.0, splitLayout.distance('j', 'k'), 1e-6)
        assertEquals(1.75, splitLayout.distance('e', 'd'), 1e-6)
        assertTrue(splitLayout.distance('t', 'y').isInfinite())
        assertTrue(splitLayout.distance('f', 'g').isInfinite())

        val narrow = buildLayout(phoneGeometry(widthPx = 1080f * 0.8f))
        assertEquals(1.0, narrow.distance('j', 'h'), 1e-6)
        assertEquals(1.75, narrow.distance('e', 'd'), 1e-6)
    }

    @Test fun `null layout keeps the built-in qwerty costs`() {
        val expected = PinyinCorrection.rankedVariants("numenhao", "lince")
        assertEquals("nimenhao", expected.first().input)
        assertEquals(1.0, expected.single { it.input == "nimenhao" }.editCost, 1e-9)
        assertEquals(expected, PinyinCorrection.rankedVariants("numenhao", "lince", layout = null))
        assertEquals(expected, PinyinCorrection.rankedVariants("numenhao", "lince", layout = buildLayout()))
    }

    @Test fun `invalid geometries are rejected and fall back to qwerty`() {
        val base = qwertyGeometry()
        assertNotNull(CorrectionKeyLayout.fromGeometries(1L, base))
        assertNull(CorrectionKeyLayout.fromGeometries(1L, base.filter { it.character != 'q' }))
        assertNull(CorrectionKeyLayout.fromGeometries(1L, base.map {
            if (it.character == 'a') it.copy(width = 0f) else it
        }))
        assertNull(CorrectionKeyLayout.fromGeometries(1L, base.map {
            if (it.character == 'a') it.copy(height = -1f) else it
        }))
        assertNull(CorrectionKeyLayout.fromGeometries(1L, base.map {
            if (it.character == 'a') it.copy(width = Float.NaN) else it
        }))
        assertNull(CorrectionKeyLayout.fromGeometries(1L, base.map {
            if (it.character == 'a') it.copy(centerX = Float.NaN) else it
        }))
        assertNull(CorrectionKeyLayout.fromGeometries(1L, base.map {
            if (it.character == 'a') it.copy(centerY = Float.POSITIVE_INFINITY) else it
        }))
        assertNull(CorrectionKeyLayout.fromGeometries(1L, base.map {
            if (it.character == 'a') it.copy(centerX = 0f) else it
        }))
        // A rejected layout leaves callers on the built-in QWERTY fallback.
        val fallback = PinyinCorrection.rankedVariants(
            "numenhao", "lince", layout = CorrectionKeyLayout.fromGeometries(1L, emptyList()),
        )
        assertEquals(PinyinCorrection.rankedVariants("numenhao", "lince"), fallback)
    }

    @Test fun `moving a key closer changes substitution cost and farther removes it`() {
        val base = qwertyGeometry()
        val closer = buildLayout(base.map {
            if (it.character == 'i') it.copy(centerX = it.centerX - 0.5f) else it
        })
        val far = buildLayout(base.map {
            if (it.character == 'i') it.copy(centerX = it.centerX + 12f) else it
        })
        val defaultCost = PinyinCorrection.rankedVariants("numenhao", "lince")
            .single { it.input == "nimenhao" }.editCost
        val closerCost = PinyinCorrection.rankedVariants("numenhao", "lince", layout = closer)
            .single { it.input == "nimenhao" }.editCost
        assertEquals(0.625, closerCost, 1e-9)
        assertTrue(closerCost < defaultCost)
        val farVariants = PinyinCorrection.rankedVariants("numenhao", "lince", layout = far)
        assertFalse(farVariants.any { it.input == "nimenhao" })
    }

    @Test fun `split layout never matches keys across sides`() {
        val base = qwertyGeometry()
        // Split between 'u' (left half) and 'i' (right half); 'a' and 's' stay left.
        val splitGeometries = base.map {
            if (it.centerX >= 7.5f) it.copy(side = 1) else it
        }
        val split = buildLayout(splitGeometries)
        assertEquals(Double.POSITIVE_INFINITY, split.distance('u', 'i'), 0.0)
        assertEquals(1.0, split.distance('a', 's'), 1e-9)
        val variants = PinyinCorrection.rankedVariants("numenhao", "lince", layout = split)
        assertFalse(variants.any { it.input == "nimenhao" })

        // The same letter on both halves only matches within one side; the adjacent
        // left-side 'u' must not neighbor the right-side 'i'.
        val bothSides = buildLayout(splitGeometries + listOf(
            CorrectionKeyGeometry('u', side = 1, centerX = 25f, centerY = 1f, width = 1f, height = 1f),
        ))
        val distance = bothSides.distance('u', 'i')
        assertTrue(distance.isFinite())
        assertTrue(distance > 2.0)
        assertFalse(PinyinCorrection.rankedVariants("numenhao", "lince", layout = bothSides)
            .any { it.input == "nimenhao" })
    }

    @Test fun `double pinyin length edits stay disabled by default`() {
        val raw = "ni'hc"
        val defaults = PinyinCorrection.rankedVariants(raw, "double_pinyin")
        assertTrue(defaults.isNotEmpty())
        assertEquals(defaults, PinyinCorrection.rankedVariants(
            raw, "double_pinyin", allowDoublePinyinLengthEdits = false,
        ))
        assertTrue(defaults.all { variant -> variant.input.split('\'').all { it.length % 2 == 0 } })
        assertFalse(defaults.any { it.input == "n'hc" })
    }

    @Test fun `double pinyin length edits use an independent quota after equal length variants`() {
        val raw = "ni'hc"
        val equal = PinyinCorrection.rankedVariants(raw, "double_pinyin")
        val allowed = PinyinCorrection.rankedVariants(
            raw, "double_pinyin", allowDoublePinyinLengthEdits = true,
        )
        assertEquals(equal, allowed.take(equal.size))
        val lengthEdits = allowed.drop(equal.size)
        assertTrue(lengthEdits.isNotEmpty())
        assertEquals(PinyinCorrection.MAX_DOUBLE_PINYIN_LENGTH_VARIANTS, lengthEdits.size)
        assertEquals(equal.size + lengthEdits.size, allowed.size)
        assertTrue(allowed.size <= PinyinCorrection.MAX_VARIANTS)
        assertTrue(lengthEdits.all { variant -> variant.input.split('\'').any { it.length % 2 != 0 } })
        assertTrue(allowed.all { variant ->
            val parts = variant.input.split('\'')
            parts.isNotEmpty() && parts.none { it.isEmpty() } &&
                !variant.input.startsWith("'") && !variant.input.endsWith("'") &&
                "''" !in variant.input && variant.input.length in 2..25
        })
        assertTrue("n'hc" in allowed.map { it.input })
        assertEquals(3.0, lengthEdits.first().cost, 1e-9)
        assertEquals(lengthEdits.map { it.cost }, lengthEdits.map { it.cost }.sorted())
    }

    @Test fun `double pinyin length edits never displace complete pair variants`() {
        val raw = "qwertyuiopasdfghjklzxcvb"
        val equal = PinyinCorrection.rankedVariants(raw, "double_pinyin_flypy")
        assertEquals(PinyinCorrection.MAX_VARIANTS, equal.size)
        val allowed = PinyinCorrection.rankedVariants(
            raw, "double_pinyin_flypy", allowDoublePinyinLengthEdits = true,
        )
        assertEquals(equal, allowed)
        assertTrue(allowed.all { variant -> variant.input.split('\'').all { it.length % 2 == 0 } })
    }

    @Test fun `double pinyin length edits reject empty segments and out of range lengths`() {
        val oddRaw = PinyinCorrection.rankedVariants(
            "a'hc", "double_pinyin", allowDoublePinyinLengthEdits = true,
        )
        assertTrue(oddRaw.isNotEmpty())
        assertTrue(oddRaw.all { variant ->
            val parts = variant.input.split('\'')
            parts.none { it.isEmpty() } && !variant.input.startsWith("'") &&
                !variant.input.endsWith("'") && "''" !in variant.input &&
                variant.input.length in 2..25
        })
        assertFalse(oddRaw.any { it.input.startsWith("'") || it.input.endsWith("'") })

        val short = PinyinCorrection.rankedVariants(
            "nh", "double_pinyin", allowDoublePinyinLengthEdits = true,
        )
        assertTrue(short.isNotEmpty())
        val shortEqual = PinyinCorrection.rankedVariants("nh", "double_pinyin")
        assertEquals(shortEqual, short.take(shortEqual.size))
        val shortLength = short.drop(shortEqual.size)
        assertTrue(shortLength.isNotEmpty())
        assertTrue(shortLength.all { it.input.length == 3 })
        assertTrue(shortLength.size <= PinyinCorrection.MAX_DOUBLE_PINYIN_LENGTH_VARIANTS)

        assertTrue(PinyinCorrection.rankedVariants(
            "a", "double_pinyin", allowDoublePinyinLengthEdits = true,
        ).isEmpty())
        assertTrue(PinyinCorrection.rankedVariants(
            "a".repeat(25), "double_pinyin", allowDoublePinyinLengthEdits = true,
        ).isEmpty())
        val long = PinyinCorrection.rankedVariants(
            "qwertyuiopasdfghjklzxcvb", "double_pinyin_flypy", allowDoublePinyinLengthEdits = true,
        )
        assertTrue(long.isNotEmpty())
        assertTrue(long.all { it.input.length in 2..25 })
    }

    @Test fun `search forwards layout and double pinyin length edits`() = runBlocking {
        val caller = Thread.currentThread()
        val search = PinyinCorrectionSearch(
            openPrior = { throw IllegalStateException("prior unavailable") },
            onUnavailable = {},
        )
        val raw = "ni'hc"
        val expected = PinyinCorrection.rankedVariants(raw, "double_pinyin", null, null, true)
        val viaSearch = search.rankedVariants(
            raw, "double_pinyin", allowDoublePinyinLengthEdits = true,
        )
        assertEquals(expected, viaSearch)
        assertTrue(viaSearch.any { it.input == "n'hc" })
        assertEquals(
            PinyinCorrection.rankedVariants(raw, "double_pinyin"),
            search.rankedVariants(raw, "double_pinyin"),
        )
        assertSame(caller, Thread.currentThread())

        val closer = buildLayout(qwertyGeometry().map {
            if (it.character == 'i') it.copy(centerX = it.centerX - 0.5f) else it
        })
        val linceExpected = PinyinCorrection.rankedVariants("numenhao", "lince", null, closer)
        val linceViaSearch = search.rankedVariants("numenhao", "lince", layout = closer)
        assertEquals(linceExpected, linceViaSearch)
        assertEquals(0.625, linceViaSearch.single { it.input == "nimenhao" }.editCost, 1e-9)
    }

    @Test fun `diagonal slope scales nearby substitution costs and invalid values fall back`() = runBlocking {
        assertEquals(0.5, PinyinCorrection.DEFAULT_DIAGONAL_SLOPE, 0.0)
        assertEquals(0.15, PinyinCorrection.MODEL_DIAGONAL_SLOPE, 0.0)
        val raw = "zhd"
        fun cost(layout: CorrectionKeyLayout?, slope: Double?): Double {
            val variants = if (slope == null) PinyinCorrection.rankedVariants(raw, "lince", layout = layout)
                else PinyinCorrection.rankedVariants(raw, "lince", layout = layout, diagonalSlope = slope)
            return variants.single { it.input == "zhe" }.editCost
        }
        val layout = buildLayout()
        // d/e are 1.75 apart: 1 + 0.75 * slope.
        assertEquals(1.0 + 0.75 * PinyinCorrection.DEFAULT_DIAGONAL_SLOPE, cost(null, null), 1e-9)
        assertEquals(1.0 + 0.75 * PinyinCorrection.DEFAULT_DIAGONAL_SLOPE,
            cost(layout, PinyinCorrection.DEFAULT_DIAGONAL_SLOPE), 1e-9)
        val model = PinyinCorrection.MODEL_DIAGONAL_SLOPE
        assertEquals(1.0 + 0.75 * model, cost(null, model), 1e-9)
        assertEquals(1.0 + 0.75 * model, cost(layout, model), 1e-9)
        val defaultVariants = PinyinCorrection.rankedVariants(raw, "lince", layout = layout)
        for (invalid in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, -0.1)) {
            assertEquals(defaultVariants,
                PinyinCorrection.rankedVariants(raw, "lince", layout = layout, diagonalSlope = invalid))
        }
        val search = PinyinCorrectionSearch(
            openPrior = { throw IllegalStateException("prior unavailable") },
            onUnavailable = {},
        )
        assertEquals(
            PinyinCorrection.rankedVariants(raw, "lince", layout = layout, diagonalSlope = model),
            search.rankedVariants(raw, "lince", layout = layout, diagonalSlope = model),
        )
    }

    @Test fun `tap residual redacts numeric offsets in string form`() {
        assertEquals("TapResidual(redacted)", TapResidual('a', 0.25f, -0.5f).toString())
    }

    @Test fun `tap residuals bias adjacent substitutions toward the touched side and clamp`() {
        val raw = "numenhao"
        val staticCost = PinyinCorrection.rankedVariants(raw, "lince")
            .single { it.input == "nimenhao" }.editCost
        fun cost(dx: Float, dy: Float = 0f): Double {
            val residuals = raw.mapIndexed { index, letter ->
                if (index == 1) TapResidual(letter, dx, dy) else TapResidual(letter, 0f, 0f)
            }
            return PinyinCorrection.rankedVariants(raw, "lince", tapResiduals = residuals)
                .single { it.input == "nimenhao" }.editCost
        }
        assertEquals(1.0, staticCost, 1e-6)
        val toward = cost(0.4f)
        val away = cost(-0.4f)
        assertEquals(0.8, toward, 1e-6)
        assertEquals(1.2, away, 1e-6)
        assertTrue(toward < staticCost && staticCost < away)
        // Extreme residuals clamp projection to [-0.5, 0.5] and keep a strictly positive cost.
        assertEquals(0.75, cost(0.75f), 1e-6)
        assertEquals(1.25, cost(-0.75f), 1e-6)
        assertTrue(cost(0.75f) >= 0.5)
        assertTrue(cost(0.75f) < cost(-0.75f))
        // A residual perpendicular to the key vector contributes nothing.
        assertEquals(1.0, cost(0f, 0.5f), 1e-6)
        // Residuals never make a far key eligible.
        val extreme = raw.mapIndexed { index, letter ->
            TapResidual(letter, if (index == 1) 0.75f else 0f, 0f)
        }
        assertFalse(PinyinCorrection.rankedVariants(raw, "lince", tapResiduals = extreme)
            .any { it.input == "nomenhao" })
    }

    @Test fun `invalid or misaligned tap residuals fall back to static geometry`() {
        val raw = "numenhao"
        val expected = PinyinCorrection.rankedVariants(raw, "lince")
        val valid = raw.map { TapResidual(it, 0.4f, 0f) }
        val invalid = listOf(
            null,
            valid.dropLast(1),
            valid.toMutableList().also { it[1] = TapResidual('x', 0.4f, 0f) },
            valid.toMutableList().also { it[1] = TapResidual('u', Float.NaN, 0f) },
            valid.toMutableList().also { it[1] = TapResidual('u', 0.4f, Float.POSITIVE_INFINITY) },
            valid.toMutableList().also { it[1] = TapResidual('u', 0.76f, 0f) },
            valid.toMutableList().also { it[1] = TapResidual('\'', 0.4f, 0f) },
        )
        for (residuals in invalid) {
            assertEquals(expected, PinyinCorrection.rankedVariants(raw, "lince", tapResiduals = residuals))
        }
        val apostropheRaw = "nu'menhao"
        val apostropheExpected = PinyinCorrection.rankedVariants(apostropheRaw, "lince")
        val apostropheResiduals = apostropheRaw.map { TapResidual(it, 0.4f, 0f) }
        assertEquals(apostropheExpected,
            PinyinCorrection.rankedVariants(apostropheRaw, "lince", tapResiduals = apostropheResiduals))
        assertTrue(expected != PinyinCorrection.rankedVariants(raw, "lince", tapResiduals = valid))
    }

    @Test fun `tap residuals adjust double pinyin substitutions without changing eligibility`() = runBlocking {
        val raw = "nihc"
        val static = PinyinCorrection.rankedVariants(raw, "double_pinyin")
        assertEquals(1.0, static.single { it.input == "nihv" }.cost, 1e-6)
        val residuals = raw.mapIndexed { index, letter ->
            TapResidual(letter, if (index == 3) 0.4f else 0f, 0f)
        }
        val biased = PinyinCorrection.rankedVariants(raw, "double_pinyin", tapResiduals = residuals)
        assertEquals(0.8, biased.single { it.input == "nihv" }.cost, 1e-6)
        assertFalse(biased.any { it.input == "niho" })
        val search = PinyinCorrectionSearch(
            openPrior = { throw IllegalStateException("prior unavailable") },
            onUnavailable = {},
        )
        assertEquals(biased,
            search.rankedVariants(raw, "double_pinyin", tapResiduals = residuals))
    }

    @Test fun `explicit substitutions stay eligible across layouts and ignore residuals`() {
        val far = buildLayout(qwertyGeometry().map {
            if (it.character == 'h') it.copy(centerX = it.centerX + 12f) else it
        })
        assertTrue(far.distance('h', 'f') > 2.0)
        val raw = "han"
        val residuals = raw.mapIndexed { index, letter ->
            TapResidual(letter, if (index == 0) 0.4f else 0f, 0f)
        }
        fun cost(
            layout: CorrectionKeyLayout?,
            slope: Double? = null,
            tapResiduals: List<TapResidual>? = null,
        ): Double {
            val variants = PinyinCorrection.rankedVariants(raw, "lince", layout = layout,
                diagonalSlope = slope ?: PinyinCorrection.DEFAULT_DIAGONAL_SLOPE,
                tapResiduals = tapResiduals)
            return variants.single { it.input == "fan" }.editCost
        }
        assertEquals(1.25, cost(far), 0.0)
        assertEquals(1.25, cost(far, tapResiduals = residuals), 0.0)
        assertEquals(1.25, cost(far, PinyinCorrection.MODEL_DIAGONAL_SLOPE, residuals), 0.0)
        assertEquals(1.25, cost(null), 0.0)
        // Double pinyin single edits also keep the fixed cost without residual projection.
        val doubleRaw = "lh"
        val doubleResiduals = doubleRaw.mapIndexed { index, letter ->
            TapResidual(letter, if (index == 0) 0.4f else 0f, 0f)
        }
        val doubleVariants = PinyinCorrection.rankedVariants(doubleRaw, "double_pinyin_flypy",
            layout = far, tapResiduals = doubleResiduals)
        assertEquals(1.25, doubleVariants.single { it.input == "nh" }.cost, 0.0)
    }

    @Test fun `nearby explicit keys use keyboard geometry and residual instead of fixed cost`() {
        // Move 'f' beside 'h' (distance 1.75) so keyboard geometry wins over the explicit pair.
        val near = buildLayout(qwertyGeometry().map {
            if (it.character == 'f') it.copy(centerX = 6f, centerY = 1f) else it
        })
        assertEquals(1.75, near.distance('h', 'f'), 1e-9)
        val raw = "han"
        fun cost(slope: Double? = null, residuals: List<TapResidual>? = null): Double {
            val variants = PinyinCorrection.rankedVariants(raw, "lince", layout = near,
                diagonalSlope = slope ?: PinyinCorrection.DEFAULT_DIAGONAL_SLOPE,
                tapResiduals = residuals)
            return variants.single { it.input == "fan" }.editCost
        }
        assertEquals(1.0 + 0.75 * PinyinCorrection.DEFAULT_DIAGONAL_SLOPE, cost(), 1e-9)
        assertEquals(1.0 + 0.75 * PinyinCorrection.MODEL_DIAGONAL_SLOPE,
            cost(PinyinCorrection.MODEL_DIAGONAL_SLOPE), 1e-9)
        fun residualCost(dx: Float, dy: Float): Double {
            val residuals = raw.mapIndexed { index, letter ->
                if (index == 0) TapResidual(letter, dx, dy) else TapResidual(letter, 0f, 0f)
            }
            return cost(residuals = residuals)
        }
        // Residual projection along h->f moves the keyboard cost, not the fixed 1.25.
        assertEquals(1.175, residualCost(-0.2f, -0.4f), 1e-6)
        assertEquals(1.575, residualCost(0.2f, 0.4f), 1e-6)
    }

    @Test fun `scored key candidates keep explicit confusions and x to s at model slope`() {
        val model = PinyinCorrection.MODEL_DIAGONAL_SLOPE
        fun keyCandidates(letter: Char, slope: Double): List<PinyinCorrection.KeyCandidate> =
            PinyinCorrection.keyCandidates(letter.toString(), null, null, slope).single()
        for (slope in listOf(model, PinyinCorrection.DEFAULT_DIAGONAL_SLOPE)) {
            val x = keyCandidates('x', slope)
            val s = x.single { it.char == 's' }
            assertEquals(1.0 + 0.75 * slope, s.cost, 1e-9)
            assertEquals(PinyinCorrection.KEY_FLAG_ADJACENT, s.flags)
            assertTrue(x.any { it.char == 'd' })
        }
        for ((raw, expected) in listOf('h' to 'f', 'l' to 'n', 'n' to 'l')) {
            val candidates = keyCandidates(raw, model)
            val explicit = candidates.single { it.char == expected }
            assertEquals(1.25, explicit.cost, 0.0)
            assertEquals(PinyinCorrection.KEY_FLAG_EXPLICIT, explicit.flags)
        }
        val keys = PinyinCorrection.keyCandidates("xhl", null, null, model)
        assertEquals(3, keys.size)
        for ((index, candidates) in keys.withIndex()) {
            assertTrue(candidates.size in 1..8)
            val actual = candidates.filter { it.flags and PinyinCorrection.KEY_FLAG_ACTUAL != 0 }
            assertEquals(1, actual.size)
            assertEquals("xhl"[index], actual.single().char)
            assertEquals(0.0, actual.single().cost, 0.0)
        }
    }
}
