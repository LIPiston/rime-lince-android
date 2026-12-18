/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data.theme

import android.graphics.drawable.Drawable
import androidx.appcompat.content.res.AppCompatResources
import org.fcitx.fcitx5.android.utils.appContext

/** The only icon source. No disk imports, selected pack, background scan or listeners. */
object DefaultIcons {
    data class IconDrawableInfo(val drawable: Drawable, val tintWithTheme: Boolean = true)
    data class KeyFaceIconInfo(val drawable: Drawable, val tintWithTheme: Boolean,
        val widthPx: Int, val heightPx: Int, val fittingLetterSizePx: Int? = null)
    internal const val iconRevision = 0
    fun resolveIconDrawable(slot: String): Drawable? = getDefaultIconResForSlot(slot)
        .takeIf { it != 0 }?.let { AppCompatResources.getDrawable(appContext, it)?.mutate() }
    @Suppress("UNUSED_PARAMETER")
    fun resolveIconDrawableInfo(slot: String, sizePx: Int? = null, inkColor: Int? = null): IconDrawableInfo? =
        resolveIconDrawable(slot)?.let(::IconDrawableInfo)
    fun resolveIconText(slot: String): String? = defaultIconSlotGlyph(slot)
    @Suppress("UNUSED_PARAMETER")
    fun resolveKeyFaceIcon(slot: String?, letterSlots: List<String>?, sizePx: Int, availableWidthPx: Int,
        inkColor: Int, allowWideSlot: Boolean, sharedLetterSizePx: Int? = null): KeyFaceIconInfo? {
        // Default letters use the configured font and keep normal measurement/case handling.
        if (slot == null || slot in IconSlots.LETTER_SLOTS || sizePx <= 0) return null
        val drawable = resolveIconDrawable(slot) ?: return null
        return KeyFaceIconInfo(drawable, true, sizePx, sizePx)
    }
}
