/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.content.Context
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.config.ConfigurableButton
import org.fcitx.fcitx5.android.input.voice.js.JsAppButtonBinding
import org.fcitx.fcitx5.android.input.voice.js.JsAppSelection

internal fun Context.selectJsApp(selected: (ConfigurableButton) -> Unit) {
    val apps = JsAppSelection.available().sortedWith(compareBy(
        { it.first.label.lowercase() }, { it.second.label.lowercase() }, { it.first.id }, { it.second.id }
    ))
    if (apps.isEmpty()) {
        Toast.makeText(this, R.string.js_app_none, Toast.LENGTH_SHORT).show()
        return
    }
    val labels = apps.map { (spec, app) ->
        "${app.label} · ${spec.label}\n${spec.id}/${app.id}"
    }.toTypedArray()
    MaterialAlertDialogBuilder(this)
        .setTitle(R.string.js_tools_select_title)
        .setItems(labels) { _, index ->
            val (spec, app) = apps[index]
            selected(ConfigurableButton(
                id = requireNotNull(JsAppButtonBinding.encode(spec.id, app.id)),
                label = app.label,
            ))
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
}
