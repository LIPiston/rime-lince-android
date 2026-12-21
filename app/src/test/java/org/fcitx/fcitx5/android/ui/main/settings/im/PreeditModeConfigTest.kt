/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.im

import org.fcitx.fcitx5.android.core.RawConfig
import org.junit.Assert.*
import org.junit.Test

class PreeditModeConfigTest {
    @Test fun splittingTheEditorKeepsAllThreeStoredValuesAndDoesNotMutateTheSource() {
        for (value in listOf("No", "ComposingText", "CommitPreview")) {
            val raw = RawConfig(arrayOf(
                RawConfig("cfg", arrayOf(RawConfig("PreeditMode", value), RawConfig("Other", "kept"))),
                RawConfig("desc", arrayOf(RawConfig("Rime", arrayOf(
                    RawConfig("PreeditMode", arrayOf(RawConfig("Type", "Enum"))),
                    RawConfig("Other", arrayOf(RawConfig("Type", "String")))
                ))))
            ))
            val editor = PreeditModeConfig.filter(raw, true)
            val engine = PreeditModeConfig.filter(raw, false)
            assertEquals(listOf("PreeditMode"), editor["cfg"].subItems!!.map { it.name })
            assertEquals(value, editor["cfg"]["PreeditMode"].value)
            assertEquals(listOf("Other"), engine["cfg"].subItems!!.map { it.name })
            assertEquals(listOf("PreeditMode"), editor["desc"].subItems!!.single().subItems!!.map { it.name })
            assertEquals(listOf("Other"), engine["desc"].subItems!!.single().subItems!!.map { it.name })
            editor["cfg"]["PreeditMode"].value = "changed"
            assertEquals(value, raw["cfg"]["PreeditMode"].value)
            assertEquals(2, raw["desc"].subItems!!.single().subItems!!.size)
        }
    }
}
