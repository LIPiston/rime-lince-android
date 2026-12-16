/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.input.popup

import kotlinx.serialization.json.*
import org.fcitx.fcitx5.android.data.BundledPresets
import org.fcitx.fcitx5.android.input.config.ConfigProviders

internal fun JsonObject.popupString(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Editing a state preserves the rest of the profile, including popup-local definitions. */
internal class PopupProfiles(val document: JsonObject) {
    val profiles = document["profiles"] as? JsonObject ?: JsonObject(mapOf("default" to document))
    val selected = if (document["profiles"] is JsonObject) requireNotNull(document.popupString("selected")) else "default"
    val active = profiles.getValue(selected).jsonObject
    val schemas = active["schemas"] as? JsonObject ?: JsonObject(mapOf("default" to active))
    val names get() = schemas.values.flatMap { it.jsonObject.keys }.distinct().sorted()
    val definitions by lazy {
        buildMap<String, JsonElement> {
            val libraries = listOf(document["definitions"], active["definitions"], active)
            for (kind in listOf("keys", "actions", "macros", "icons")) {
                for (library in libraries) {
                    val group = (library as? JsonObject)?.get(kind) as? JsonObject ?: continue
                    for ((name, value) in group) put("$kind:$name", value)
                }
            }
        }
    }

    fun select(name: String, profile: JsonObject = profiles.getValue(name).jsonObject): JsonObject {
        require(name.isNotBlank())
        if (document["profiles"] !is JsonObject && name == "default") return profile
        val base = if (document["profiles"] is JsonObject) document else emptyMap()
        return JsonObject(base + mapOf("selected" to JsonPrimitive(name), "profiles" to JsonObject(profiles + (name to profile))))
    }

    fun removeSelected(): JsonObject {
        require(profiles.size > 1)
        val remaining = profiles - selected
        val next = if ("default" in remaining) "default" else remaining.keys.first()
        return JsonObject(document + mapOf("selected" to JsonPrimitive(next), "profiles" to JsonObject(remaining)))
    }

    fun entries(schema: String, shifted: Boolean): Map<String, JsonArray> {
        val state = if (shifted) "shifted" else "normal"
        return (schemas[schema] as? JsonObject).orEmpty().mapNotNull { (key, item) ->
            val value = if (item is JsonObject) item[state] else item.takeUnless { shifted }
            value?.let { key to if (it == JsonNull) JsonArray(emptyList()) else it.jsonArray }
        }.toMap()
    }

    fun replace(schema: String, shifted: Boolean, entries: Map<String, List<JsonElement>>): JsonObject {
        val previous = (schemas[schema] as? JsonObject).orEmpty()
        val state = if (shifted) "shifted" else "normal"
        val changed = previous.toMutableMap()
        for (key in previous.keys + entries.keys) {
            val old = previous[key]
            // JsonArray retains its list. The editor can keep mutating it during an async save.
            val items = entries[key]?.let { JsonArray(it.toList()) }
            val states = when (old) {
                is JsonObject -> old.toMutableMap()
                null -> mutableMapOf()
                else -> mutableMapOf("normal" to old)
            }
            if (items == null) states.remove(state)
            else if (states[state] != JsonNull || items.isNotEmpty()) states[state] = items
            when {
                states.isEmpty() -> changed.remove(key)
                old !is JsonObject && states.keys == setOf("normal") -> changed[key] = states.getValue("normal")
                else -> changed[key] = JsonObject(states)
            }
        }
        val table = JsonObject(changed)
        if (active["schemas"] !is JsonObject && schema == "default") return select(selected, table)
        if (table.isEmpty() && schema !in schemas) return document
        val base = if (active["schemas"] is JsonObject) active else emptyMap()
        return select(selected, JsonObject(base + ("schemas" to JsonObject(schemas + (schema to table)))))
    }

    /** A missing state inherits. Explicit null and [] both suppress the fallback. */
    fun resolve(key: String, schema: String, shifted: Boolean, literal: String = key): JsonArray? {
        fun lookup(name: String, shift: Boolean): JsonArray? {
            val table = schemas[name] as? JsonObject ?: return null
            val item = table[key]
            // Earlier presets stored the uppercase literal as a separate row, even after
            // a lowercase row is edited into a state object. An explicit state wins.
            val result = if (shift) {
                (item as? JsonObject)?.get("shifted") ?: if (literal != key) table[literal] else null
            } else if (item is JsonObject) item["normal"] else item
            return if (result == JsonNull) JsonArray(emptyList()) else result as? JsonArray
        }
        return lookup(schema, shifted) ?: lookup("default", shifted) ?: if (shifted) {
            lookup(schema, false) ?: lookup("default", false)
        } else null
    }

    companion object {
        fun fromText(entries: Map<String, List<String>>) = JsonObject(entries.mapValues { (_, values) ->
            JsonArray(values.map(::JsonPrimitive))
        })

        fun load(): PopupProfiles {
            val file = ConfigProviders.readPopupPreset<JsonObject>()?.value
            if (file != null) runCatching { validate(file) }.getOrNull()?.let { return it }
            val defaults = PopupPreset.mapValues { it.value.asList() } + BundledPresets.readBundledPopupPreset().orEmpty()
            return PopupProfiles(fromText(defaults))
        }

        fun validate(document: JsonObject): PopupProfiles {
            val result = PopupProfiles(document)
            for ((name, value) in result.profiles) {
                require(name.isNotBlank() && value.jsonObject["profiles"] !is JsonObject)
                val profile = if (name == result.selected) result else PopupProfiles(result.select(name))
                for ((schema, table) in profile.schemas) {
                    require(schema.isNotBlank())
                    for ((key, state) in table.jsonObject) {
                        require(key.isNotBlank())
                        val arrays = if (state is JsonObject) {
                            require("normal" in state || "shifted" in state)
                            listOfNotNull(state["normal"], state["shifted"]).filter { it != JsonNull }
                        } else listOf(state)
                        for (array in arrays) array.jsonArray.forEach { profile.candidate(it) }
                    }
                }
            }
            return result
        }
    }
}
