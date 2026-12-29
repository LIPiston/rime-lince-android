/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.update

import android.content.Context
import android.content.res.ColorStateList
import android.text.format.Formatter
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.utils.Const

/** M3 Expressive in-place update card hosted by the settings home preference screen. */
internal class AppUpdateCardPreference(context: Context) : Preference(context) {
    var onPrimary: (() -> Unit)? = null
    var onSecondary: (() -> Unit)? = null
    var onToggleMirror: (() -> Unit)? = null
    var isSearchActive: () -> Boolean = { false }
    private var state: InAppUpdateState = InAppUpdateState.Hidden

    init {
        key = KEY
        isPersistent = false
        isSelectable = false
        isIconSpaceReserved = false
        layoutResource = R.layout.preference_app_update_card
        isVisible = false
    }

    fun showState(next: InAppUpdateState) {
        state = next
        isVisible = next !is InAppUpdateState.Hidden && !isSearchActive()
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val item = holder.itemView
        val title = item.findViewById<TextView>(R.id.app_update_title)
        val subtitle = item.findViewById<TextView>(R.id.app_update_subtitle)
        val detail = item.findViewById<TextView>(R.id.app_update_detail)
        val mirror = item.findViewById<TextView>(R.id.app_update_mirror)
        val icon = item.findViewById<ImageView>(R.id.app_update_icon)
        val waveProgress = item.findViewById<WavyCircularProgressView>(R.id.app_update_wave_progress)
        val primary = item.findViewById<MaterialButton>(R.id.app_update_primary)
        val secondary = item.findViewById<MaterialButton>(R.id.app_update_secondary)
        mirror.visibility = View.GONE
        icon.visibility = View.VISIBLE
        icon.setImageResource(R.drawable.ic_settings_download)
        icon.imageTintList = colorTint(item, com.google.android.material.R.attr.colorOnPrimaryContainer)
        waveProgress.visibility = View.GONE
        secondary.visibility = View.GONE

        fun actions(primaryText: Int, secondaryText: Int? = null) {
            primary.setText(primaryText)
            primary.visibility = View.VISIBLE
            primary.setOnClickListener { onPrimary?.invoke() }
            if (secondaryText != null) {
                secondary.setText(secondaryText)
                secondary.visibility = View.VISIBLE
                secondary.setOnClickListener { onSecondary?.invoke() }
            }
        }

        when (val current = state) {
            InAppUpdateState.Hidden -> Unit
            is InAppUpdateState.Available -> {
                val asset = current.selection.asset
                title.text = context.getString(R.string.update_card_available_title, current.release.tagName)
                subtitle.text = context.getString(R.string.update_card_available_summary,
                    Const.versionName, current.release.tagName, architecture(current.selection),
                    Formatter.formatShortFileSize(context, asset.sizeBytes.coerceAtLeast(0L)))
                detail.setText(R.string.update_card_available_detail)
                mirror.visibility = View.VISIBLE
                mirror.text = context.getString(R.string.update_card_mirror_choice,
                    current.mirrorChoice?.name ?: context.getString(R.string.update_card_original_source))
                mirror.setOnClickListener { onToggleMirror?.invoke() }
                actions(R.string.update_card_download, R.string.update_card_ignore)
            }
            is InAppUpdateState.Downloading -> {
                title.setText(R.string.update_card_downloading_title)
                subtitle.text = current.release.tagName
                detail.text = if (current.totalBytes > 0L) {
                    context.getString(R.string.update_card_download_progress,
                        Formatter.formatShortFileSize(context, current.downloadedBytes),
                        Formatter.formatShortFileSize(context, current.totalBytes),
                        Formatter.formatShortFileSize(context, current.speedBytesPerSec) + "/s")
                } else {
                    context.getString(R.string.update_card_download_unknown_progress,
                        Formatter.formatShortFileSize(context, current.downloadedBytes),
                        Formatter.formatShortFileSize(context, current.speedBytesPerSec) + "/s")
                }
                icon.visibility = View.GONE
                waveProgress.visibility = View.VISIBLE
                waveProgress.showDownloadProgress(current.downloadedBytes, current.totalBytes)
                actions(R.string.update_card_cancel)
            }
            is InAppUpdateState.Verifying -> {
                title.setText(R.string.update_card_verifying_title)
                subtitle.text = current.release.tagName
                detail.setText(R.string.update_card_verifying_detail)
                icon.visibility = View.GONE
                waveProgress.visibility = View.VISIBLE
                waveProgress.showVerifying()
            }
            is InAppUpdateState.ReadyToInstall -> {
                setIcon(item, icon, R.drawable.ic_baseline_done_24,
                    androidx.appcompat.R.attr.colorPrimary)
                title.setText(R.string.update_card_ready_title)
                subtitle.text = context.getString(R.string.update_card_ready_summary,
                    current.release.tagName, Formatter.formatShortFileSize(context, current.apkFile.length()))
                detail.setText(R.string.update_card_ready_detail)
                actions(R.string.update_card_install, R.string.update_card_delete)
            }
            is InAppUpdateState.Error -> {
                title.setText(R.string.update_card_error_title)
                subtitle.text = current.release.tagName
                detail.setText(R.string.update_card_error_detail)
                actions(R.string.update_card_retry, R.string.update_card_close)
            }
            is InAppUpdateState.CleanupPending -> {
                setIcon(item, icon, R.drawable.ic_baseline_delete_24,
                    com.google.android.material.R.attr.colorOnSurfaceVariant)
                title.setText(R.string.update_card_cleanup_title)
                subtitle.text = context.getString(R.string.update_card_cleanup_summary,
                    Formatter.formatShortFileSize(context, current.totalBytes), current.targetVersion)
                detail.setText(R.string.update_card_cleanup_detail)
                actions(R.string.update_card_cleanup, R.string.update_card_later)
            }
        }
        val visible = state !is InAppUpdateState.Hidden && !isSearchActive()
        if (visible != isVisible) isVisible = visible
    }

    private fun setIcon(item: View, icon: ImageView, drawable: Int, tintAttribute: Int) {
        icon.visibility = View.VISIBLE
        icon.setImageResource(drawable)
        icon.imageTintList = colorTint(item, tintAttribute)
    }

    private fun colorTint(item: View, tintAttribute: Int) = ColorStateList.valueOf(
        MaterialColors.getColor(item, tintAttribute)
    )

    private fun architecture(selection: InstalledApkAbiResolver.Selection): String = when {
        selection.universal -> context.getString(R.string.update_card_arch_universal)
        selection.selectedAbi != null -> selection.selectedAbi
        else -> context.getString(R.string.update_card_arch_fallback)
    }

    companion object { const val KEY = "app_update_card" }
}
