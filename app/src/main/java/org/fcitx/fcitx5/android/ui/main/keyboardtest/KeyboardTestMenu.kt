/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.keyboardtest

import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import androidx.appcompat.widget.Toolbar
import androidx.core.view.MenuItemCompat
import androidx.core.view.MenuProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.core.DirectRimeStatusMenu
import org.fcitx.fcitx5.android.utils.toast
import java.util.UUID
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import org.fcitx.fcitx5.android.utils.settingsColor

internal object KeyboardTestMenu {
    fun add(menu: Menu, activity: SettingsUiActivity) {
        if (menu.findItem(R.id.rime_redeploy_entry) == null) {
            menu.add(Menu.NONE, R.id.rime_redeploy_entry, 99, R.string.rime_redeploy).apply {
                icon = activity.getDrawable(R.drawable.ic_baseline_sync_24)?.mutate()?.apply {
                    setTint(activity.settingsColor(com.google.android.material.R.attr.colorOnSurface))
                }
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                MenuItemCompat.setContentDescription(this, activity.getString(R.string.rime_redeploy))
                MenuItemCompat.setTooltipText(this, activity.getString(R.string.rime_redeploy))
                setOnMenuItemClickListener {
                    if (isEnabled) {
                        isEnabled = false
                        activity.toast(R.string.rime_redeploying)
                        activity.lifecycleScope.launch {
                            val name = "settings-redeploy-${UUID.randomUUID()}"
                            try {
                                val (connection, lease) = FcitxDaemon.connectForControlPlane(name)
                                lease.use { connection.runOnReady { activateAction(DirectRimeStatusMenu.DEPLOY_ID) } }
                                activity.toast(R.string.done)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (failure: Exception) { activity.toast(failure) }
                            finally { FcitxDaemon.disconnect(name); isEnabled = true }
                        }
                    }
                    true
                }
            }
        }
        if (menu.findItem(R.id.keyboard_test_entry) != null) return
        menu.add(Menu.NONE, R.id.keyboard_test_entry, 100, R.string.keyboard_test_title).apply {
            icon = activity.getDrawable(R.drawable.ic_baseline_keyboard_24)?.mutate()?.apply {
                setTint(activity.settingsColor(com.google.android.material.R.attr.colorOnSurface))
            }
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            MenuItemCompat.setContentDescription(this, activity.getString(R.string.keyboard_test_title))
            MenuItemCompat.setTooltipText(this, activity.getString(R.string.keyboard_test_title))
            setOnMenuItemClickListener { activity.showKeyboardTest(); true }
        }
    }

    fun attach(toolbar: Toolbar, activity: SettingsUiActivity) {
        // Page-owned Toolbar providers survive another provider rebuilding its menu.
        toolbar.addMenuProvider(object : MenuProvider {
            override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) = add(menu, activity)
            override fun onMenuItemSelected(menuItem: MenuItem) = false
        })
    }
}
