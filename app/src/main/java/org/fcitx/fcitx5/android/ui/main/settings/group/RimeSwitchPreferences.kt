/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.group

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.SwitchPreferenceCompat
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.RimeSwitches
import org.fcitx.fcitx5.android.ui.main.settings.RimeSettingsState
import splitties.resources.drawable
import splitties.resources.styledColor

/** Stable widgets over the settings activity's shared display state. */
internal class RimeSwitchPreferences(
    private val category: PreferenceCategory,
    private val model: RimeSettingsState,
    private val schemeOnly: Boolean = false,
) {
    private val context get() = category.context
    private val widgets = linkedMapOf<String, Preference>()

    init {
        // PreferenceFragment retains its screen when a child page replaces only its view.
        repeat(category.preferenceCount) { index ->
            val preference = category.getPreference(index)
            preference.key?.let { widgets[it] = preference }
        }
        // Populate before PreferenceFragment binds its adapter, not after the empty group is shown.
        render(model.state.value)
    }

    fun bind(owner: LifecycleOwner) {
        model.start()
        model.ensureLoaded()
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        owner.lifecycleScope.launch {
            model.state.collect { state ->
                // Never mutate Preference enabled/checked state synchronously inside a
                // RecyclerView layout or scroll callback (causes IllegalStateException).
                mainHandler.post {
                    if (owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.CREATED)) {
                        render(state)
                    }
                }
            }
        }
    }

    private fun render(state: RimeSettingsState.State) {
        val error = state.error ?: if (state.rejected) context.getString(R.string.rime_switch_stale) else null
        val enabled = state.available && !state.loading && !state.busy
        val emptySummary = error ?: context.getString(if (state.loading)
            R.string.loading else R.string.rime_switch_unavailable)
        if (schemeOnly) {
            val schemas = state.settings?.actions?.firstOrNull { it.name == "rime" }?.menu.orEmpty()
                .filter { it.isCheckable && it.name != "ascii_mode" }
            val keys = schemas.map { "rime_schema_${it.name}" }.toSet() + "rime_schema_selection"
            widgets.keys.filter { it !in keys }.forEach { key ->
                widgets.remove(key)?.let(category::removePreference)
            }
            widget("rime_schema_selection").apply {
                order = 0
                setTitle(R.string.lince_input_schema)
                summary = error ?: schemas.firstOrNull { it.isChecked }?.shortText ?: emptySummary
                isSelectable = false
            }
            // Keep selection in the Activity window: dismissing a list dialog changes the
            // TYPE_NULL input epoch while the native owner is opening its settings session.
            schemas.forEachIndexed { index, schema ->
                widget("rime_schema_${schema.name}").apply {
                    order = index + 1
                    title = schema.shortText
                    isIconSpaceReserved = true
                    icon = if (schema.isChecked) {
                        context.drawable(R.drawable.ic_baseline_check_circle_24)?.apply {
                            setTint(context.styledColor(com.google.android.material.R.attr.colorOnSurfaceVariant))
                        }
                    } else null
                    isEnabled = enabled
                    setOnPreferenceClickListener {
                        state.settings?.let { model.selectSchema(schema.name, it.inputSession) }
                        true
                    }
                }
            }
            return
        }
        // Presentation only: keep ascii_mode in native state and toolbar filtering, but do
        // not expose a second Chinese/English toggle in the scheme settings page.
        val controls = state.settings?.let { RimeSwitches.controls(it.actions, it.inputSession) }.orEmpty()
            .filterNot { it.action.name == "ascii_mode" }
        val keys = controls.map { "rime_switch_${it.key}" }.toSet() + "rime_switch_scope"
        val obsolete = widgets.keys.filter { it !in keys }
        obsolete.forEach { key -> widgets.remove(key)?.let(category::removePreference) }
        widget("rime_switch_scope").apply {
            order = 0
            setTitle(R.string.rime_switch_scope)
            summary = error ?: if (controls.isEmpty()) emptySummary else context.getString(R.string.rime_switch_scope_summary)
            isSelectable = false
        }
        controls.forEachIndexed { index, control ->
            val action = control.action
            val choices = action.menu.orEmpty().filter { it.isCheckable && !it.isSeparator }
            widget("rime_switch_${control.key}", list = choices.isNotEmpty(), toggle = choices.isEmpty()).apply {
                order = index + 1
                title = title(control)
                isEnabled = enabled
                if (this is SwitchPreferenceCompat) {
                    // Keep the submitted target visible while the owner applies it. A fresh
                    // owner readback replaces it when the operation finishes.
                    if (!state.busy && !state.loading && state.available) isChecked = action.isChecked
                    summary = action.shortText.substringBefore(" → ")
                    if (action.name == "double_pinyin_preedit")
                        setSummary(R.string.rime_switch_double_pinyin_preedit_summary)
                    setOnPreferenceChangeListener { _, next ->
                        model.setSwitch(control.targets.single(), next as Boolean)
                    }
                } else if (this is ListPreference) {
                    updateChoices(choices.map { it.shortText }, choices.map { it.name })
                    if (!state.busy && !state.loading && state.available)
                        value = choices.firstOrNull { it.isChecked }?.name
                    summary = choices.firstOrNull { it.isChecked }?.shortText.orEmpty()
                    setOnPreferenceChangeListener { _, next ->
                        val target = control.targets.firstOrNull { it.option == next }
                        target != null && model.setSwitch(target, true)
                    }
                }
            }
        }
    }

    private fun widget(key: String, list: Boolean = false, toggle: Boolean = false): Preference {
        val previous = widgets[key]
        if (previous != null && (previous is ListPreference) == list &&
            (previous is SwitchPreferenceCompat) == toggle) return previous
        previous?.let(category::removePreference)
        return (if (list) ListPreference(context) else if (toggle) SwitchPreferenceCompat(context)
            else Preference(context)).apply {
            this.key = key
            isPersistent = false
            isIconSpaceReserved = false
            widgets[key] = this
            category.addPreference(this)
        }
    }

    private fun ListPreference.updateChoices(labels: List<String>, values: List<String>) {
        if (entries?.map { it.toString() } != labels) entries = labels.toTypedArray()
        if (entryValues?.map { it.toString() } != values) entryValues = values.toTypedArray()
    }

    private fun title(control: RimeSwitches.Control): String = when (control.action.name) {
        "ascii_punct" -> context.getString(R.string.rime_switch_ascii_punct)
        "traditionalization" -> context.getString(R.string.rime_switch_traditionalization)
        "emoji" -> context.getString(R.string.rime_switch_emoji)
        "full_shape" -> context.getString(R.string.rime_switch_full_shape)
        "search_single_char" -> context.getString(R.string.rime_switch_single_char)
        "prediction" -> context.getString(R.string.rime_switch_prediction)
        "double_pinyin_preedit" -> context.getString(R.string.rime_switch_double_pinyin_preedit)
        else -> control.action.menu?.joinToString(" / ") { it.shortText }
            ?: control.action.shortText.let { if (" → " in it) {
                val states = it.split(" → ", limit = 2)
                if (control.action.isChecked) states.reversed().joinToString(" / ") else states.joinToString(" / ")
            } else it }
    }

}
