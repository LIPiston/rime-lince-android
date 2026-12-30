/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard.spatial

import org.fcitx.fcitx5.android.core.CorrectionKeyLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardSpatialRuntimeCorrectionLayoutTest {
    private fun geometries(): List<KeyHitGeometry> = ('a'..'z').mapIndexed { index, letter ->
        KeyHitGeometry(
            SpatialKeyId(index / 10, index % 10, if (index < 13) SpatialSide.LEFT else SpatialSide.RIGHT),
            letter, 20f + index * 20f, 20f + (index / 10) * 20f, 20f, 20f,
            participatesInLetterCompetition = true,
        )
    }

    private fun setField(runtime: KeyboardSpatialRuntime, name: String, value: Any?) {
        KeyboardSpatialRuntime::class.java.getDeclaredField(name).apply {
            isAccessible = true
            set(runtime, value)
        }
    }

    @Test fun correctionLayoutMapsStaticLettersAndSidesOnly() {
        val runtime = KeyboardSpatialRuntime()
        setField(runtime, "geometries", geometries())
        setField(runtime, "geometryEpoch", 7L)
        val layout = checkNotNull(runtime.correctionLayout())
        assertEquals(7L, layout.geometryEpoch)
        assertTrue(layout.distance('a', 'b').isFinite())
        assertTrue(layout.distance('n', 'o').isFinite())
        assertTrue(layout.distance('m', 'n').isInfinite())
        assertEquals(0.0, layout.distance('a', 'a'), 0.0)
    }

    @Test fun incompleteOrNonLetterOrInvalidatedGeometryReturnsNull() {
        val runtime = KeyboardSpatialRuntime()
        var notified: CorrectionKeyLayout? = null
        var callbacks = 0
        runtime.onCorrectionLayoutChanged = { notified = it; callbacks++ }
        setField(runtime, "geometries", geometries().dropLast(1))
        assertNull(runtime.correctionLayout())
        setField(runtime, "geometries", geometries().map { if (it.character == 'a') it.copy(character = '1') else it })
        assertNull(runtime.correctionLayout())
        runtime.invalidateGeometry()
        assertEquals(1, callbacks)
        assertNull(notified)
        assertNull(runtime.correctionLayout())
    }
}
