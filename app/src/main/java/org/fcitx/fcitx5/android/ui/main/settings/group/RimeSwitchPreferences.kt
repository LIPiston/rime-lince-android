/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.group

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxEvent
import org.fcitx.fcitx5.android.core.RimeSwitchTarget
import org.fcitx.fcitx5.android.core.RimeSwitches
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import java.util.UUID

/** Settings read and mutate scheme state through the single native owner. */
internal class RimeSwitchPreferences(private val category: PreferenceCategory, private val schemeOnly: Boolean = false) {
    private val context get() = category.context
    private val connectionName = "RimeSwitchSettings-${UUID.randomUUID()}"
    private val connection = FcitxDaemon.connect(connectionName)
    private var lifecycleOwner: LifecycleOwner? = null
    private var busy = false
    private var error: String? = null
    private var controls = emptyList<RimeSwitches.Control>()
    private var refreshVersion = 0
    private var state: org.fcitx.fcitx5.android.core.RimeSwitchSettings? = null

    fun bind(owner: LifecycleOwner) {
        lifecycleOwner = owner
        render()
        refresh()
        owner.lifecycleScope.launch {
            connection.runImmediately { eventFlow }.collect { event ->
                if (event is FcitxEvent.StatusAreaEvent || event is FcitxEvent.ReadyEvent) refresh()
            }
        }
    }

    fun refresh() {
        val owner = lifecycleOwner ?: return
        val version = ++refreshVersion
        owner.lifecycleScope.launch {
            try {
                val state = connection.runOnReady { rimeSwitchSettings() }
                if (version != refreshVersion || lifecycleOwner == null) return@launch
                this@RimeSwitchPreferences.state = state
                error = null
                controls = state?.let { RimeSwitches.controls(it.actions, it.inputSession) }.orEmpty()
                render()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (version == refreshVersion && lifecycleOwner != null) {
                    error = failure.message ?: context.getString(R.string.unknown_error)
                    render()
                }
            }
        }
    }

    private fun render() {
        category.removeAll()
        if (schemeOnly) {
            val schemas = state?.actions?.firstOrNull { it.name == "rime" }?.menu.orEmpty()
                .filter { it.isCheckable && it.name != "ascii_mode" }
            category.addPreference(ListPreference(context).apply {
                key = "rime_schema_selection"
                setTitle(R.string.lince_input_schema)
                isPersistent = false
                isIconSpaceReserved = false
                entries = schemas.map { it.shortText }.toTypedArray()
                entryValues = schemas.map { it.name }.toTypedArray()
                value = schemas.firstOrNull { it.isChecked }?.name
                summary = error ?: schemas.firstOrNull { it.isChecked }?.shortText
                    ?: context.getString(R.string.rime_switch_unavailable)
                isEnabled = !busy && schemas.isNotEmpty()
                setOnPreferenceChangeListener { _, next ->
                    val session = state?.inputSession
                    if (session != null) mutate {
                        selectRimeSchemaIfCurrent(next as String, session)
                    }
                    false
                }
            })
            return
        }
        category.addPreference(Preference(context).apply {
            key = "rime_switch_scope"
            setTitle(R.string.rime_switch_scope)
            summary = error ?: context.getString(if (controls.isEmpty())
                R.string.rime_switch_unavailable else R.string.rime_switch_scope_summary)
            isSelectable = false
            isIconSpaceReserved = false
        })
        controls.forEach { control ->
            val action = control.action
            val label = title(control)
            val choices = action.menu.orEmpty().filter { it.isCheckable && !it.isSeparator }
            val preference = if (choices.isEmpty()) SwitchPreferenceCompat(context).apply {
                isPersistent = false
                isChecked = action.isChecked
                summary = action.shortText.substringBefore(" → ")
                setOnPreferenceChangeListener { _, next ->
                    change(control.targets.single(), next as Boolean)
                    false
                }
            } else ListPreference(context).apply {
                isPersistent = false
                entries = choices.map { it.shortText }.toTypedArray()
                entryValues = choices.map { it.name }.toTypedArray()
                value = choices.firstOrNull { it.isChecked }?.name
                summary = choices.firstOrNull { it.isChecked }?.shortText.orEmpty()
                setOnPreferenceChangeListener { _, next ->
                    control.targets.firstOrNull { it.option == next }?.let { change(it, true) }
                    false
                }
            }
            category.addPreference(preference.apply {
                key = "rime_switch_${control.key}"
                title = label
                isIconSpaceReserved = false
                isEnabled = !busy
            })

        }
    }

    private fun title(control: RimeSwitches.Control): String = when (control.action.name) {
        "ascii_mode" -> context.getString(R.string.rime_switch_ascii_mode)
        "ascii_punct" -> context.getString(R.string.rime_switch_ascii_punct)
        "traditionalization" -> context.getString(R.string.rime_switch_traditionalization)
        "emoji" -> context.getString(R.string.rime_switch_emoji)
        "full_shape" -> context.getString(R.string.rime_switch_full_shape)
        "search_single_char" -> context.getString(R.string.rime_switch_single_char)
        "prediction" -> context.getString(R.string.rime_switch_prediction)
        else -> control.action.menu?.joinToString(" / ") { it.shortText }
            ?: control.action.shortText.let { if (" → " in it) {
                val states = it.split(" → ", limit = 2)
                if (control.action.isChecked) states.reversed().joinToString(" / ") else states.joinToString(" / ")
            } else it }
    }

    private fun change(target: RimeSwitchTarget, enabled: Boolean) = mutate {
        setRimeSwitchIfCurrent(target, enabled)
    }

    private fun mutate(operation: suspend org.fcitx.fcitx5.android.core.FcitxAPI.() -> Boolean) {
        if (busy) return
        val owner = lifecycleOwner ?: return
        busy = true
        error = null
        render()
        owner.lifecycleScope.launch {
            try {
                if (!connection.runOnReady { operation() })
                    error = context.getString(R.string.rime_switch_stale)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: context.getString(R.string.unknown_error)
            } finally {
                busy = false
                if (lifecycleOwner != null) refresh()
            }
        }
    }

    fun close() {
        lifecycleOwner = null
        FcitxDaemon.disconnect(connectionName)
    }
}
