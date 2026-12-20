/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

/** A displayed switch targets a schema and option names, never the menu's temporary row IDs. */
data class RimeSwitchTarget(
    val inputSession: Long,
    val schema: String,
    val option: String,
    val group: Set<String> = emptySet(),
)

data class RimeSwitchSettings(val inputSession: Long, val actions: Array<Action>, val displayRevision: Long = 0)

/** Read back on the same owner/session as the attempted change, including rejected changes. */
data class RimeSwitchUpdate(val applied: Boolean, val settings: RimeSwitchSettings?)

/** Presentation only; the backend's native owner remains the authority for switch values. */
object RimeSwitches {
    data class Control(val action: Action, val key: String, val targets: List<RimeSwitchTarget>)

    fun controls(actions: Array<Action>, inputSession: Long): List<Control> {
        val root = actions.firstOrNull { it.name == "rime" } ?: return emptyList()
        val schema = root.menu?.firstOrNull {
            it.isCheckable && it.isChecked && it.name != "ascii_mode"
        }?.name ?: return emptyList()
        return actions.filter { it !== root && !it.isSeparator }.mapNotNull { action ->
            val members = action.menu?.filter { it.isCheckable && !it.isSeparator }.orEmpty()
            when {
                members.isNotEmpty() -> {
                    val group = members.map { it.name }.toSet()
                    Control(action, "group:${group.sorted().joinToString("|")}", members.map {
                        RimeSwitchTarget(inputSession, schema, it.name, group)
                    })
                }
                action.isCheckable -> Control(action, "option:${action.name}",
                    listOf(RimeSwitchTarget(inputSession, schema, action.name)))
                else -> null
            }
        }
    }

    /** Scheme selection and options live in settings, not the keyboard toolbar. */
    fun toolbarActions(actions: Array<Action>, inputSession: Long): Array<Action> {
        val names = controls(actions, inputSession).map { it.action.name }.toSet()
        return actions.filter { it.name != "rime" && it.name !in names }.toTypedArray()
    }

    internal fun changes(target: RimeSwitchTarget, enabled: Boolean, rows: List<List<String>>):
        List<DirectRimeStatusMenu.OptionChange>? {
        val row = rows.firstOrNull { it[0] == target.option } ?: return null
        val group = row[3]
        if (group.isEmpty()) {
            if (target.group.isNotEmpty()) return null
            return listOf(DirectRimeStatusMenu.OptionChange(target.option, enabled))
        }
        val members = rows.filter { it[3] == group }.map { it[0] }.toSet()
        if (!enabled || members != target.group) return null
        return members.filter { it != target.option }.map { DirectRimeStatusMenu.OptionChange(it, false) } +
            DirectRimeStatusMenu.OptionChange(target.option, true)
    }
}
