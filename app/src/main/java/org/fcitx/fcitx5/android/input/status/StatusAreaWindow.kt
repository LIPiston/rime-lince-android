/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.status

import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.Action
import org.fcitx.fcitx5.android.core.RimeSwitchTarget
import org.fcitx.fcitx5.android.core.RimeSwitches
import org.fcitx.fcitx5.android.core.SubtypeManager
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.DefaultIcons
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.action.ButtonAction
import org.fcitx.fcitx5.android.input.action.executeMacroSteps
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.config.ButtonsLayoutConfig
import org.fcitx.fcitx5.android.input.config.ConfigChangeListener
import org.fcitx.fcitx5.android.input.config.ConfigProviders
import org.fcitx.fcitx5.android.input.config.ConfigurableButton
import org.fcitx.fcitx5.android.input.config.visibleButtons
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.editorinfo.EditorInfoWindow
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.popup.ThemedPopupMenu
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.ActionEntry
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.AppUtil
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.core.add
import splitties.views.dsl.recyclerview.recyclerView
import splitties.views.recyclerview.gridLayoutManager
import timber.log.Timber

class StatusAreaWindow : InputWindow.ExtendedInputWindow<StatusAreaWindow>(StatusAreaWindow::class),
    InputBroadcastReceiver {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val fcitx: FcitxConnection by manager.fcitx()
    private val theme by manager.theme()
    private val windowManager: InputWindowManager by manager.must()

    private val editorInfoInspector by AppPrefs.getInstance().internal.editorInfoInspector

    // Load buttons config from file or use default
    private fun loadButtonsConfig(): List<ConfigurableButton> {
        return try {
            val snapshot = ConfigProviders.readButtonsLayoutConfig<ButtonsLayoutConfig>()
            val config = snapshot?.value ?: ButtonsLayoutConfig.default()
            val ordered = org.fcitx.fcitx5.android.input.config.ToolbarLayout.load()
            ordered.statusAreaButtons
        } catch (e: Exception) {
            ButtonsLayoutConfig.default().statusAreaButtons
        }
    }

    private var currentButtonsConfig: List<ConfigurableButton> = emptyList()
    private var currentActions = emptyArray<Action>()
    private val buttonsChanged: ConfigChangeListener = {
        service.toolbarFolderPopup.dismiss()
        currentButtonsConfig = loadButtonsConfig()
        renderEntries(currentActions)
    }



    private fun entryFor(button: ConfigurableButton): StatusAreaEntry? {
        if (button.isFolder) {
            val cover = entryFor(button.cover)
            return StatusAreaEntry.Folder(button, button.label ?: context.getString(R.string.toolbar_folder), cover)
        }
        val action = ButtonAction.fromId(button.id)
        val label = button.label ?: action?.let { context.getString(it.defaultLabelRes) } ?: button.id
        val icon = if (!button.text.isNullOrEmpty()) 0 else action?.defaultIcon ?: R.drawable.ic_baseline_more_horiz_24
        if (!button.macroSteps.isNullOrEmpty()) {
            return StatusAreaEntry.CustomEntry(button.id, button.macroSteps, label, icon,
                displayText = button.text, customIcon = button.icon)
        }
        action ?: return null
        return StatusAreaEntry.ActionEntry(action, label, icon, action.isActive(service), button.text, button.icon)
    }

    private fun staticEntries(): Array<StatusAreaEntry> {
        return currentButtonsConfig.visibleButtons(service.isPasswordEditor)
            .mapNotNull(::entryFor).toTypedArray()
    }

    private fun renderEntries(actions: Array<Action>) {
        currentActions = actions
        val session = fcitx.runImmediately { inputSession }
        val controls = RimeSwitches.controls(actions, session)
        val visible = RimeSwitches.toolbarActions(actions, session)
        adapter.entries = arrayOf(
            StatusAreaEntry.Android(context.getString(R.string.edit_buttons), R.drawable.ic_baseline_edit_24,
                StatusAreaEntry.Android.Type.EditButtons),
            StatusAreaEntry.Android(context.getString(R.string.open_app_settings),
                R.drawable.ic_baseline_settings_24, StatusAreaEntry.Android.Type.AppSettings),
            *staticEntries(),
            *visible.map { action -> StatusAreaEntry.fromAction(action,
                controls.firstOrNull { it.action === action }?.targets.orEmpty()) }.toTypedArray()
        )
    }

    private fun activateAction(action: Action, target: RimeSwitchTarget?) {
        if (target != null) {
            service.postFcitxJob {
                try {
                    check(setRimeSwitchIfCurrent(target, target.group.isNotEmpty() || !action.isChecked)) {
                        context.getString(R.string.rime_switch_stale)
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                        Toast.makeText(context, failure.message ?: context.getString(R.string.unknown_error),
                            Toast.LENGTH_LONG).show()
                    }
                }
            }
            return
        }
        // Check if this action opens addon config
        // Supports: fcitx://multiselect/addon/{addon}/{path}?option={option}&min={min}
        val addonConfigRoute = parseAddonConfigAction(action)
        if (addonConfigRoute != null) {
            AppUtil.launchMainToAddonMultiSelect(
                context = context,
                title = addonConfigRoute.title,
                addon = addonConfigRoute.addon,
                path = addonConfigRoute.path,
                option = addonConfigRoute.option,
                min = addonConfigRoute.min
            )
            return
        }
        
        service.postFcitxJob {
            activateStatusAreaAction(action.id) { failure ->
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                    android.widget.Toast.makeText(context,
                        failure.message ?: context.getString(org.fcitx.fcitx5.android.R.string.unknown_error),
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * Parse action name to check if it's an addon config action
     * Currently supports: fcitx://multiselect/addon/{addon}/{path}?option={option}&min={min}
     * Returns a Pair of (title, SettingsRoute.MultiSelect) if successful
     */
    private fun parseAddonConfigAction(action: Action): SettingsRoute.MultiSelect? {
        val actionName = action.name
        val prefix = "fcitx://multiselect/addon/"
        if (!actionName.startsWith(prefix)) return null
        
        return try {
            val uri = Uri.parse(actionName)
            val pathSegments = uri.pathSegments ?: return null
            
            // pathSegments: ["addon", "{addon}", "{path}..."]
            if (pathSegments.size < 3 || pathSegments[0] != "addon") return null
            
            val addon = pathSegments[1]
            val path = pathSegments.drop(2).joinToString("/")
            
            val option = uri.getQueryParameter("option") ?: return null
            val min = uri.getQueryParameter("min")?.toIntOrNull() ?: 0
            
            SettingsRoute.MultiSelect(
                title = action.shortText,
                addon = addon,
                path = path,
                option = option,
                min = min
            )
        } catch (e: Exception) {
            Timber.w("Failed to parse addon config action for $actionName: $e")
            null
        }
    }

    var popupMenu: ThemedPopupMenu? = null
    private var editMode = false
    private var editSourceId: String? = null

    fun editTouch(event: android.view.MotionEvent): Boolean {
        if (!editMode) return false
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                editSourceId = buttonIdAt(event.rawX, event.rawY)
                // Let the edit-mode toggle itself receive a normal click. Every other
                // configurable button becomes the source of a drag gesture.
                return editSourceId != null
            }
            android.view.MotionEvent.ACTION_UP -> {
                val sourceId = editSourceId
                editSourceId = null
                if (sourceId == null) return false
                applyEditDrop(sourceId, event.rawX, event.rawY)
                return true
            }
            android.view.MotionEvent.ACTION_MOVE -> return editSourceId != null
            android.view.MotionEvent.ACTION_CANCEL -> {
                val hadSource = editSourceId != null
                editSourceId = null
                return hadSource
            }
        }
        return true
    }

    private fun buttonIdAt(x: Float, y: Float): String? {
        val row = service.inputView?.toolbarRow
        if (row != null) {
            val location = IntArray(2).also { row.getLocationOnScreen(it) }
            if (x >= location[0] && x <= location[0] + row.width &&
                y >= location[1] && y <= location[1] + row.height) {
                for (i in 0 until row.childCount) {
                    val child = row.getChildAt(i)
                    if (x >= location[0] + child.left && x <= location[0] + child.right &&
                        y >= location[1] + child.top && y <= location[1] + child.bottom) {
                        return child.tag as? String
                    }
                }
            }
        }
        for (index in 0 until adapter.itemCount) {
            val tile = view.findViewHolderForAdapterPosition(index)?.itemView ?: continue
            val location = IntArray(2).also { tile.getLocationOnScreen(it) }
            if (x >= location[0] && x <= location[0] + tile.width &&
                y >= location[1] && y <= location[1] + tile.height) {
                return when (val entry = adapter.entries[index]) {
                    is StatusAreaEntry.ActionEntry -> entry.buttonAction.id
                    is StatusAreaEntry.CustomEntry -> entry.buttonId
                    is StatusAreaEntry.Folder -> entry.button.id
                    else -> null
                }
            }
        }
        return null
    }

    private fun applyEditDrop(sourceId: String, x: Float, y: Float) {
        val row = service.inputView?.toolbarRow
        val rowLocation = row?.let { location ->
            IntArray(2).also { location.getLocationOnScreen(it) }
        }
        val toToolbar = row != null && rowLocation != null &&
            x >= rowLocation[0] && x <= rowLocation[0] + row.width &&
            y >= rowLocation[1] && y <= rowLocation[1] + row.height
        val layout = org.fcitx.fcitx5.android.input.config.ToolbarLayout.load()
        val next = if (toToolbar) {
            val targetRow = row!!
            val targetLocation = rowLocation!!
            val index = (0 until targetRow.childCount).minByOrNull { i ->
                val child = targetRow.getChildAt(i)
                kotlin.math.abs(x - (targetLocation[0] + (child.left + child.right) / 2f))
            } ?: layout.kawaiiBarButtons.size
            org.fcitx.fcitx5.android.input.config.ToolbarLayout.move(layout, sourceId, true, index)
        } else {
            val menuIds = layout.statusAreaButtons.map { it.id }.toSet()
            val menuPositions = (0 until adapter.itemCount).filter { i ->
                when (val entry = adapter.entries[i]) {
                    is StatusAreaEntry.ActionEntry -> entry.buttonAction.id in menuIds
                    is StatusAreaEntry.CustomEntry -> entry.buttonId in menuIds
                    is StatusAreaEntry.Folder -> entry.button.id in menuIds
                    else -> false
                }
            }
            val index = menuPositions.minByOrNull { i ->
                val tile = view.findViewHolderForAdapterPosition(i)?.itemView
                if (tile == null) Float.MAX_VALUE else {
                    val location = IntArray(2).also { tile.getLocationOnScreen(it) }
                    kotlin.math.abs(x - (location[0] + tile.width / 2f)) +
                        kotlin.math.abs(y - (location[1] + tile.height / 2f))
                }
            }?.let { position -> menuPositions.indexOf(position) } ?: layout.statusAreaButtons.size
            org.fcitx.fcitx5.android.input.config.ToolbarLayout.move(layout, sourceId, false, index)
        }
        AppPrefs.getInstance().internal.toolbarOrder.setValue(
            org.fcitx.fcitx5.android.input.config.ToolbarLayout.encode(next)
        )
        service.inputView?.refreshToolbarOrder()
        renderEntries(fcitx.runImmediately { statusAreaActionsCached })
    }

    private val adapter: StatusAreaAdapter by lazy {
        object : StatusAreaAdapter() {
            private fun expand(view: View, folder: ConfigurableButton) {
                service.toolbarFolderPopup.show(view, theme, folder) { member, longPress ->
                    val entry = entryFor(member) ?: return@show
                    if (longPress) onItemLongClick(view, entry) else onItemClick(view, entry)
                }
            }

            override fun onItemClick(view: View, entry: StatusAreaEntry) {
                if (editMode) return
                when (entry) {
                    is StatusAreaEntry.Folder -> {
                        val target = entry.tapTarget
                        if (target == null) expand(view, entry.button) else onItemClick(view, target)
                    }
                    is StatusAreaEntry.Fcitx -> {
                        val actions = entry.action.menu
                        if (actions.isNullOrEmpty()) {
                            activateAction(entry.action, entry.switchTargets.singleOrNull())
                            return
                        }
                        lateinit var popup: ThemedPopupMenu
                        popup = ThemedPopupMenu(context, theme) {
                            if (popupMenu === popup) popupMenu = null
                        }
                        val items = buildList {
                            actions.forEach { action ->
                                val target = entry.switchTargets.firstOrNull { it.option == action.name }
                                if (action.isSeparator) {
                                    add(ThemedPopupMenu.Item.Divider)
                                } else {
                                    add(
                                        ThemedPopupMenu.Item.Action(
                                            label = action.shortText,
                                            onClick = { activateAction(action, target) },
                                            bold = action.isChecked,
                                        )
                                    )
                                }
                            }
                        }
                        popupMenu?.dismiss()
                        popupMenu = popup
                        popup.show(view, items)
                    }
                    is StatusAreaEntry.Android -> when (entry.type) {
                        StatusAreaEntry.Android.Type.InputMethod -> fcitx.runImmediately { inputMethodEntryCached }.let {
                            AppUtil.launchMainToInputMethodConfig(
                                context, it.uniqueName, it.displayName
                            )
                        }
                        StatusAreaEntry.Android.Type.ReloadConfig -> service.postFcitxJob {
                            // Same ordered queue as keys: a reload must not run between a queued
                            // key and its result.
                            reloadConfig()
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                SubtypeManager.syncWith(enabledIme())
                            }
                            service.lifecycleScope.launch {
                                Toast.makeText(service, R.string.done, Toast.LENGTH_SHORT).show()
                            }
                        }
                        StatusAreaEntry.Android.Type.Keyboard -> AppUtil.launchMainToKeyboard(context)
                        StatusAreaEntry.Android.Type.ThemeList -> AppUtil.launchMainToThemeList(context)
                        StatusAreaEntry.Android.Type.OneHandKeyboard -> {
                            service.toggleOneHandKeyboard()
                            renderEntries(fcitx.runImmediately { statusAreaActionsCached })
                        }
                        StatusAreaEntry.Android.Type.AppSettings -> AppUtil.launchMain(context)
                        StatusAreaEntry.Android.Type.EditButtons -> {
                            editMode = !editMode
                            service.inputView?.toolbarRow?.let { row ->
                                row.editing = editMode
                                row.onButtonDrop = if (editMode) ({ id, index ->
                                    val current = org.fcitx.fcitx5.android.input.config.ToolbarLayout.load()
                                    val next = org.fcitx.fcitx5.android.input.config.ToolbarLayout.move(current, id, true, index)
                                    org.fcitx.fcitx5.android.data.prefs.AppPrefs.getInstance().internal.toolbarOrder.setValue(
                                        org.fcitx.fcitx5.android.input.config.ToolbarLayout.encode(next)
                                    )
                                    service.inputView?.refreshToolbarOrder()
                                }) else null
                            }
                            renderEntries(fcitx.runImmediately { statusAreaActionsCached })
                        }
                    }
                    is StatusAreaEntry.ActionEntry -> {
                        // Execute the button action
                        entry.buttonAction.execute(
                            context = context,
                            service = service,
                            fcitx = fcitx,
                            windowManager = windowManager,
                            view = view,
                            onActionComplete = {
                                // Refresh UI state after action completion (for floating toggle, etc.)
                                if (entry.buttonAction.id == "floating_toggle") {
                                    renderEntries(fcitx.runImmediately { statusAreaActionsCached })
                                    // Close Status Area and return to keyboard
                                    windowManager.attachWindow(KeyboardWindow)
                                }
                            }
                        )
                        // Actions that open their own windows should not close Status Area
                        val opensOwnWindow = entry.buttonAction.id in listOf("cursor_move", "clipboard")
                        // For non-floating-toggle and non-window-opening actions that should close the Status Area
                        if (entry.buttonAction.id != "floating_toggle" && !opensOwnWindow) {
                            windowManager.attachWindow(KeyboardWindow)
                        }
                    }
                    is StatusAreaEntry.CustomEntry -> {
                        executeMacroSteps(entry.macroSteps, service, context)
                        windowManager.attachWindow(KeyboardWindow)
                    }
                }
            }

            override fun onItemLongClick(view: View, entry: StatusAreaEntry): Boolean {
                if (editMode) return true
                if (entry is StatusAreaEntry.Folder) {
                    expand(view, entry.button)
                    return true
                }
                if (entry !is StatusAreaEntry.ActionEntry) return false
                val action = entry.buttonAction
                if (!action.hasLongPress) return false
                action.onLongPress(
                    context = context,
                    service = service,
                    fcitx = fcitx,
                    windowManager = windowManager,
                    view = view
                )
                // Close Status Area window and return to text keyboard
                windowManager.attachWindow(KeyboardWindow)
                return true
            }

            override val theme = this@StatusAreaWindow.theme
        }
    }

    private val keyBorder by ThemeManager.prefs.keyBorder

    val view by lazy {
        context.recyclerView {
            if (!keyBorder) {
                backgroundColor = theme.barColor
            }
            layoutManager = gridLayoutManager(4)
            adapter = this@StatusAreaWindow.adapter
        }
    }

    override fun onStatusAreaUpdate(actions: Array<Action>) {
        renderEntries(actions)
    }

    override fun onCreateView() = view

    override fun onCreateBarExtension(): View? = null

    override fun onAttached() {
        // Load config when attached
        currentButtonsConfig = loadButtonsConfig()
        ConfigProviders.addButtonsLayoutListener(buttonsChanged)
        fcitx.launchOnReady {
            val data = it.statusArea()
            service.lifecycleScope.launch {
                onStatusAreaUpdate(data)
            }
        }
    }

    override fun onDetached() {
        service.toolbarFolderPopup.dismiss()
        ConfigProviders.removeButtonsLayoutListener(buttonsChanged)
        popupMenu?.dismiss()
        popupMenu = null
    }

}
