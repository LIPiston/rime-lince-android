/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.assistant.layout

import kotlinx.serialization.json.*
import org.fcitx.fcitx5.android.input.voice.js.JsAppPermissions
import org.fcitx.fcitx5.android.input.voice.js.JsPluginApp
import org.fcitx.fcitx5.android.input.voice.js.JsServiceDescriptor
import org.fcitx.fcitx5.android.input.voice.js.JsVoiceServices
import org.fcitx.fcitx5.android.utils.Locales

/** Only declarations and App permission state are visible to the layout model. */
internal object LayoutPluginCapabilities {
    val types = setOf("plugins", "pluginApps", "pluginServices", "pluginHostCapabilities")

    suspend fun read(
        catalog: LayoutAssistantJsAppCatalog,
        type: String,
        name: String?,
        grants: (String, String) -> Set<String> = JsAppPermissions::granted,
        services: suspend () -> List<JsServiceDescriptor> = { JsVoiceServices.catalog(Locales.uiLanguageTag) },
    ): JsonObject {
        val plugins = catalog.plugins.associateBy { it.id }
        val apps = catalog.actions.associateBy { it.id }
        val registered = if (type == "pluginServices") services().associateBy {
            "${it.pluginId}:${it.serviceId}:v${it.version}"
        } else emptyMap()
        val names = when (type) {
            "plugins" -> plugins.keys
            "pluginApps" -> apps.keys
            "pluginServices" -> registered.keys
            "pluginHostCapabilities" -> JsPluginApp.PERMISSIONS
            else -> error("Unknown plugin capability")
        }
        if (name == null) return buildJsonObject {
            put("type", type)
            put("names", strings(names))
        }
        require(name in names) { "Unknown plugin capability identifier" }
        fun permissions(action: LayoutAssistantJsAppAction) = plugins.getValue(action.pluginId)
            .apps.single { it.id == action.appId }.permissions
        val item = when (type) {
            "plugins" -> buildJsonObject {
                val plugin = plugins.getValue(name)
                put("id", plugin.id)
                put("label", plugin.label)
                put("version", plugin.version)
                put("builtIn", plugin.builtIn)
                put("hasVoice", plugin.hasVoice)
                put("apps", strings(catalog.actions.filter { it.pluginId == name }.map { it.id }))
            }
            "pluginApps" -> buildJsonObject {
                val action = apps.getValue(name)
                val required = permissions(action)
                val granted = grants(action.pluginId, action.appId).intersect(required)
                action.json().forEach { (field, value) -> put(field, value) }
                put("required", strings(required))
                put("granted", strings(granted))
                put("missing", strings(required - granted))
            }
            "pluginServices" -> registered.getValue(name).toJson()
            else -> buildJsonObject {
                put("id", name)
                put("apps", strings(catalog.actions.filter { name in permissions(it) }.map { it.id }))
            }
        }
        return buildJsonObject {
            put("type", type)
            put("name", name)
            put("item", item)
        }
    }

    private fun strings(values: Collection<String>) = JsonArray(values.sorted().map(::JsonPrimitive))
}
