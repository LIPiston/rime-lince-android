/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.theme

import android.content.Context
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.data.theme.CustomThemeSerializer
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeFamily

/** Display classification only. Unknown or edited definitions always remain user themes. */
internal data class ThemeLibrarySections(val mine: List<ThemeFamily>, val presets: List<ThemeFamily>) {
    companion object {
        fun load(context: Context, families: List<ThemeFamily>): ThemeLibrarySections {
            val bundled = context.assets.list("bundled/themes").orEmpty().filter { it.endsWith(".json") }
                .mapNotNull { name -> runCatching {
                    context.assets.open("bundled/themes/$name").bufferedReader().use {
                        Json.decodeFromString(CustomThemeSerializer, it.readText())
                    }
                }.getOrNull() }
            return classify(families, bundled)
        }

        internal fun classify(families: List<ThemeFamily>, bundled: List<Theme.Custom>): ThemeLibrarySections {
            val (presets, mine) = families.partition { family ->
                listOfNotNull(family.light, family.dark).all { theme ->
                    theme !is Theme.Custom || bundled.any { it == theme }
                }
            }
            return ThemeLibrarySections(mine, presets.sortedBy {
                when { it.containsName("LIPiston") -> 0; it.primaryTheme is Theme.Monet -> 1; else -> 2 }
            })
        }
    }
}

/** Static full-width sections participate in the same recycler as theme cards. */
internal class ThemeLibraryViewAdapter(private val view: View) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    override fun getItemCount() = 1
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = object : RecyclerView.ViewHolder(
        android.widget.FrameLayout(parent.context).apply {
            layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    ) {}
    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        (view.parent as? ViewGroup)?.removeView(view)
        (holder.itemView as ViewGroup).addView(view)
    }
}
