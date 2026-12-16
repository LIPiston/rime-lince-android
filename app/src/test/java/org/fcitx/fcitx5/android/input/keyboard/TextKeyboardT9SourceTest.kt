/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.keyboard

import org.junit.Assert.*
import org.junit.Test

class TextKeyboardT9SourceTest {
    private val context = TextKeyboardLayoutState.AuxBarKeyContext("schema", "id", "name", false)
    private val legacy = listOf(mapOf<String, Any?>("label" to "old"))
    private val t9Keys = listOf(mapOf<String, Any?>("label" to "function"))

    @Test fun verticalT9UsesOnlyIndependentKeysAndNeverMigratesLegacy() {
        val state = TextKeyboardLayoutState()
        state.auxBarKeys = legacy
        state.auxBarConfig = AuxBarConfig(AuxBarPosition.Left, 15f, pinLastKey = true)
        assertTrue(state.effectiveAuxBarKeys.isEmpty())
        assertSame(legacy, state.auxBarKeys)
        state.auxBarConfig = state.auxBarConfig!!.copy(t9 = AuxBarT9Config(keys = t9Keys))
        assertSame(t9Keys, state.effectiveAuxBarKeys)
        state.auxBarConfig = state.auxBarConfig!!.copy(pinLastKey = false)
        assertSame(legacy, state.effectiveAuxBarKeys)
        assertEquals(t9Keys, state.auxBarConfig!!.t9!!.keys)
    }

    @Test fun horizontalBarsKeepLegacySourceEvenWhenTheFlagIsSaved() {
        val state = TextKeyboardLayoutState()
        state.auxBarKeys = legacy
        for (position in listOf(AuxBarPosition.Top, AuxBarPosition.Bottom, AuxBarPosition.AbovePreedit)) {
            state.auxBarConfig = AuxBarConfig(position, 15f, pinLastKey = true, t9 = AuxBarT9Config(keys = t9Keys))
            assertSame(legacy, state.effectiveAuxBarKeys)
        }
    }

    @Test fun cacheChangesWithModeAndEffectiveT9KeyIdentity() {
        val state = TextKeyboardLayoutState()
        state.auxBarKeys = legacy
        state.auxBarConfig = AuxBarConfig(AuxBarPosition.Right, 15f, t9 = AuxBarT9Config(keys = t9Keys))
        var calls = 0
        fun resolve() = state.resolveAuxBarKeyDefs(context) { calls++; emptyList() }
        resolve(); resolve()
        assertEquals(1, calls)
        state.auxBarConfig = state.auxBarConfig!!.copy(pinLastKey = true)
        resolve(); resolve()
        assertEquals(2, calls)
        state.auxBarConfig = state.auxBarConfig!!.copy(t9 = AuxBarT9Config(keys = t9Keys.toMutableList()))
        resolve()
        assertEquals(3, calls)
        state.auxBarConfig = state.auxBarConfig!!.copy(pinLastKey = false)
        resolve()
        assertEquals(4, calls)
        assertSame(legacy, state.auxBarKeys)
    }

    @Test fun equalEmptySourcesStillInvalidateWhenT9ModeChanges() {
        val state = TextKeyboardLayoutState()
        state.auxBarConfig = AuxBarConfig(AuxBarPosition.Left, 15f)
        var calls = 0
        state.resolveAuxBarKeyDefs(context) { calls++; emptyList() }
        state.auxBarConfig = state.auxBarConfig!!.copy(pinLastKey = true)
        state.resolveAuxBarKeyDefs(context) { calls++; emptyList() }
        assertEquals(2, calls)
    }
}
