/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior.data

import android.content.ContextWrapper
import org.fcitx.fcitx5.android.input.keyboard.*
import org.junit.Assert.*
import org.junit.Test

class LayoutAuxBarT9DataTest {
    private val owner = "rime:schema"
    private val split = "$owner:__variant__:split"
    private fun manager() = LayoutDataManager(ContextWrapper(null)).apply {
        entries[owner] = mutableListOf(mutableListOf(mutableMapOf<String, Any?>("type" to "AlphabetKey", "main" to "Q")))
    }

    @Test fun defaultsDoNotCreateConfigAndExplicitContentCreationUsesLeft15() {
        val manager = manager()
        assertEquals(AuxBarT9Config(), manager.getLayoutAuxBarT9Config(split))
        assertNull(manager.getLayoutAuxBarConfig(owner))
        manager.setLayoutAuxBarT9Config(split, AuxBarT9Config(emptyList(), 0))
        val main = manager.getLayoutAuxBarConfig(owner)!!
        assertEquals(AuxBarPosition.Left, main.position)
        assertEquals(15f, main.sizePercent)
        assertFalse(main.pinLastKey)
        assertEquals(0, main.t9!!.backgroundColor)
        assertFalse(manager.layoutAuxBarConfigs.containsKey(split))
    }

    @Test fun ownerSharingAndTurningT9OffKeepBothIndependentContents() {
        val manager = manager()
        val legacy = listOf(mapOf<String, Any?>("type" to "SymbolKey", "label" to "old"))
        val content = AuxBarT9Config(listOf("……", "ab"), keys = listOf(mapOf("type" to "ReturnKey")))
        manager.setLayoutAuxBarKeys(owner, legacy)
        manager.setLayoutAuxBarConfig(owner, AuxBarConfig(AuxBarPosition.Right, 20f, 5f, true))
        manager.setLayoutAuxBarT9Config(split, content)
        manager.setLayoutAuxBarConfig(split, manager.getLayoutAuxBarConfig(split)!!.copy(pinLastKey = false))
        assertEquals(content, manager.getLayoutAuxBarT9Config(owner))
        assertEquals(content, manager.getLayoutAuxBarT9Config(split))
        assertEquals(legacy, manager.getLayoutAuxBarKeys(split))
        val text = manager.exportCurrentJsonCompact()
        val parsed = manager()
        parsed.parseJsonText(text, "t9-test", fallbackToDefault = false)
        assertEquals(content, parsed.latestParsedLayoutAuxBarConfigs()[owner]!!.t9)
        assertFalse(parsed.latestParsedLayoutAuxBarConfigs()[owner]!!.pinLastKey)
        assertEquals(legacy, parsed.latestParsedLayoutAuxBarKeys()[owner])
    }

    @Test fun historyAndSaveSnapshotsCannotBePollutedByLaterFunctionKeyEdits() {
        val manager = manager()
        val step = mutableMapOf<String, Any?>("type" to "text", "text" to "before")
        val key = mutableMapOf<String, Any?>("type" to "MacroKey", "label" to "copy", "tap" to mutableMapOf("macro" to mutableListOf(step)))
        val symbols = mutableListOf("……")
        manager.setLayoutAuxBarT9Config(owner, AuxBarT9Config(symbols, 0, mutableListOf(key)))
        val history = LayoutDocument.capture(manager)
        val save = manager.captureSaveSnapshot()
        step["text"] = "external mutation"
        key.clear()
        symbols.clear()
        val before = manager.getLayoutAuxBarT9Config(owner)
        manager.setLayoutAuxBarT9Config(owner, before.copy(keys = listOf(mapOf("label" to "changed"))))
        assertEquals(before, save.getLayoutAuxBarT9Config(owner))
        history.restore(manager)
        assertEquals(before, manager.getLayoutAuxBarT9Config(owner))
        val savedStep = ((before.keys.single()["tap"] as Map<*, *>)["macro"] as List<*>).single() as Map<*, *>
        assertEquals("before", savedStep["text"])
        assertThrows(UnsupportedOperationException::class.java) { (savedStep as MutableMap<*, *>).clear() }
    }

    @Test fun mainConfigApiFreezesInputAndReturnsFrozenNestedData() {
        val manager = manager()
        val key = mutableMapOf<String, Any?>("label" to "original")
        manager.setLayoutAuxBarConfig(owner, AuxBarConfig(AuxBarPosition.Left, 15f,
            t9 = AuxBarT9Config(keys = mutableListOf(key))))
        val history = LayoutDocument.capture(manager)
        key["label"] = "changed outside"
        val returned = manager.getLayoutAuxBarConfig(owner)!!.t9!!.keys.single()
        assertEquals("original", returned["label"])
        assertThrows(UnsupportedOperationException::class.java) { (returned as MutableMap<*, *>).clear() }
        history.restore(manager)
        assertEquals("original", manager.getLayoutAuxBarT9Config(owner).keys.single()["label"])
    }

    @Test fun directConfigImportIsAlsoFrozenBeforeHistoryCapturesIt() {
        val manager = manager()
        val key = mutableMapOf<String, Any?>("label" to "original")
        manager.layoutAuxBarConfigs.putAll(mapOf(owner to AuxBarConfig(AuxBarPosition.Left, 15f,
            t9 = AuxBarT9Config(keys = mutableListOf(key)))))
        val history = LayoutDocument.capture(manager)
        key["label"] = "changed"
        history.restore(manager)
        assertEquals("original", manager.getLayoutAuxBarT9Config(owner).keys.single()["label"])
    }
}
