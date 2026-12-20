/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import org.junit.Assert.*
import org.junit.Test

class RimeSwitchesTest {
    private val rows = listOf(
        listOf("ascii_mode", "中 → Ａ", "0", ""),
        listOf("prediction", "联想开 → 联想关", "1", ""),
        listOf("ascii_punct", "¥ → $", "0", ""),
        listOf("traditionalization", "简 → 繁", "0", ""),
        listOf("emoji", "😄 → 💀", "1", ""),
        listOf("full_shape", "半角 → 全角", "0", ""),
        listOf("search_single_char", "正常 → 单字", "0", ""),
        listOf("tone", "声调", "0", "7"),
        listOf("comment_off", "无注释", "1", "7"),
    )
    private fun actions(options: List<List<String>> = rows) = DirectRimeStatusMenu.build(
        DirectRimeStatusMenu.State("lince", "猞猁拼音", false), listOf("lince" to "猞猁拼音"),
        options, DirectRimeStatusMenu.Labels("英文", "中文", "猞猁拼音"))

    @Test fun allSchemaSwitchesAreVisibleByDefaultWithTheirActualCheckedState() {
        val actions = actions()
        assertTrue(RimeSwitches.toolbarActions(actions, 4).isEmpty())
        val controls = RimeSwitches.controls(actions, 4)
        assertEquals(8, controls.size)
        assertEquals(listOf(false, true, false, false, true, false, false),
            controls.take(7).map { it.action.isChecked })
        assertTrue(controls.take(7).all { it.action.isCheckable })
        assertEquals(listOf("lince"), controls.flatMap { it.targets }.map { it.schema }.distinct())
        assertEquals(listOf(4L), controls.flatMap { it.targets }.map { it.inputSession }.distinct())
    }

    @Test fun toolbarNeverContainsSchemeSelectionOrSwitchesAfterReordering() {
        assertTrue(RimeSwitches.toolbarActions(actions(), 4).isEmpty())
        val reordered = actions(rows.reversed().map { if (it[3].isEmpty()) it else it.take(3) + "0" })
        assertTrue(RimeSwitches.toolbarActions(reordered, 5).isEmpty())
        assertEquals(8, RimeSwitches.controls(reordered, 5).size)
    }

    @Test fun namedTargetsRejectChangedGroupsAndNeverResolveThroughAnOldRowNumber() {
        val controls = RimeSwitches.controls(actions(), 4)
        val binary = controls.first { it.action.name == "prediction" }.targets.single()
        assertEquals(listOf(DirectRimeStatusMenu.OptionChange("prediction", false)),
            RimeSwitches.changes(binary, false, rows.reversed()))
        assertNull(RimeSwitches.changes(binary, true, rows.filter { it[0] != "prediction" }))
        val grouped = controls.last().targets.first()
        assertEquals(setOf(DirectRimeStatusMenu.OptionChange("comment_off", false),
            DirectRimeStatusMenu.OptionChange("tone", true)), RimeSwitches.changes(grouped, true, rows)!!.toSet())
        assertNull(RimeSwitches.changes(grouped, false, rows))
        assertNull(RimeSwitches.changes(grouped, true, rows.filter { it[0] != "comment_off" }))
    }
}
