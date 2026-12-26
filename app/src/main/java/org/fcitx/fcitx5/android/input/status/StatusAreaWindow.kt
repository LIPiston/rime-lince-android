/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2025 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.input.status

import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import org.fcitx.fcitx5.android.input.bar.ui.EditHintRipple
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.Action
import org.fcitx.fcitx5.android.core.RimeSwitchTarget
import org.fcitx.fcitx5.android.core.RimeSwitches
import org.fcitx.fcitx5.android.core.SubtypeManager
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.daemon.launchOnReady
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.action.ButtonAction
import org.fcitx.fcitx5.android.input.action.executeMacroSteps
import org.fcitx.fcitx5.android.input.broadcast.InputBroadcastReceiver
import org.fcitx.fcitx5.android.input.config.ButtonsLayoutConfig
import org.fcitx.fcitx5.android.input.config.ConfigChangeListener
import org.fcitx.fcitx5.android.input.config.ConfigProviders
import org.fcitx.fcitx5.android.input.config.ConfigurableButton
import org.fcitx.fcitx5.android.input.config.ToolbarLayout
import org.fcitx.fcitx5.android.input.config.visibleButtons
import org.fcitx.fcitx5.android.input.dependency.fcitx
import org.fcitx.fcitx5.android.input.dependency.inputMethodService
import org.fcitx.fcitx5.android.input.dependency.theme
import org.fcitx.fcitx5.android.input.keyboard.KeyboardWindow
import org.fcitx.fcitx5.android.input.bar.ui.ToolButton
import org.fcitx.fcitx5.android.input.popup.ThemedPopupMenu
import org.fcitx.fcitx5.android.input.status.StatusAreaEntry.ActionEntry
import org.fcitx.fcitx5.android.input.wm.InputWindow
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.utils.AppUtil
import org.mechdancer.dependency.manager.must
import splitties.dimensions.dp
import splitties.views.backgroundColor
import splitties.views.dsl.recyclerview.recyclerView
import splitties.views.recyclerview.gridLayoutManager
import timber.log.Timber
import java.util.IdentityHashMap

class StatusAreaWindow : InputWindow.ExtendedInputWindow<StatusAreaWindow>(StatusAreaWindow::class),
    InputBroadcastReceiver {

    private val service: FcitxInputMethodService by manager.inputMethodService()
    private val fcitx: FcitxConnection by manager.fcitx()
    private val theme by manager.theme()
    private val windowManager: InputWindowManager by manager.must()

    // Load buttons config from file or use default
    private fun loadButtonsConfig(): List<ConfigurableButton> {
        return try {
            ToolbarLayout.load().statusAreaButtons
        } catch (e: Exception) {
            ButtonsLayoutConfig.default().statusAreaButtons
        }
    }

    private var currentButtonsConfig: List<ConfigurableButton> = emptyList()
    private var currentActions = emptyArray<Action>()
    private val buttonsChanged: ConfigChangeListener = {
        service.toolbarFolderPopup.dismiss()
        currentButtonsConfig = loadButtonsConfig()
        if (editMode) editLayout = ToolbarLayout.load()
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
        if (button.macroSteps != null) {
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
        menuPreviewTargets.clear()
        val session = fcitx.runImmediately { inputSession }
        val controls = RimeSwitches.controls(actions, session)
        val visible = RimeSwitches.toolbarActions(actions, session)
        adapter.entries = arrayOf(
            StatusAreaEntry.Android(
                context.getString(if (editMode) R.string.done else R.string.edit_buttons),
                R.drawable.ic_baseline_edit_24,
                StatusAreaEntry.Android.Type.EditButtons,
                active = editMode
            ),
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
    private var editLayout: ButtonsLayoutConfig? = null
    private var editSourceId: String? = null
    private var editSourceView: View? = null
    private var editDownX = 0f
    private var editDownY = 0f
    private var editDragMoved = false
    private var pendingEditPop = false
    private val menuPreviewTargets = IdentityHashMap<View, MenuPreviewTarget>()
    private val editHintRipple: EditHintRipple.Controller by lazy { EditHintRipple.Controller(view) }
    private val editHintDecoration by lazy {
        object : RecyclerView.ItemDecoration() {
            private val targetRect = Rect()

            override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
                if (!editMode) return
                val layout = editLayout ?: return
                val inactiveRings = editHintRipple.currentRings(isActive = false)
                val activeRings = editHintRipple.currentRings(isActive = true)
                if (inactiveRings.isEmpty() && activeRings.isEmpty()) return
                val accent = theme.genericActiveBackgroundColor
                for (i in 0 until parent.childCount) {
                    val tile = parent.getChildAt(i) ?: continue
                    if (tile === editSourceView && editDragMoved) continue
                    val holder = parent.getChildViewHolder(tile) as? StatusAreaAdapter.Holder ?: continue
                    val pos = holder.bindingAdapterPosition
                    if (pos == RecyclerView.NO_POSITION || pos !in adapter.entries.indices) continue
                    val entry = adapter.entries[pos]
                    val id = entryButtonId(entry) ?: continue
                    if (layout.statusAreaButtons.none { it.id == id }) continue
                    val isActive = entry.active
                    val rings = if (isActive) activeRings else inactiveRings
                    if (rings.isEmpty()) continue
                    val bkg = holder.ui.bkg
                    targetRect.set(0, 0, bkg.width, bkg.height)
                    parent.offsetDescendantRectToMyCoords(bkg, targetRect)
                    val cx = targetRect.exactCenterX()
                    val cy = targetRect.exactCenterY()
                    val baseRadius = minOf(targetRect.width(), targetRect.height()) / 2f
                    editHintRipple.drawAt(c, cx, cy, baseRadius, accent, rings, isActive)
                }
            }
        }
    }

    private fun popEditableMenuTiles() {
        val layout = editLayout ?: return
        for (i in 0 until view.childCount) {
            val tile = view.getChildAt(i) ?: continue
            val holder = view.getChildViewHolder(tile) as? StatusAreaAdapter.Holder ?: continue
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION || pos !in adapter.entries.indices) continue
            val id = entryButtonId(adapter.entries[pos]) ?: continue
            if (layout.statusAreaButtons.none { it.id == id }) continue
            EditHintRipple.playPopAnimation(tile)
        }
    }

    private data class MenuPreviewTarget(val translationX: Float, val translationY: Float)

    private val editAnimationDuration: Long
        get() = if (ToolButton.disableAnimation) 0L else 140L
    private val editAnimationInterpolator = DecelerateInterpolator()

    private fun editTouch(sourceId: String, sourceView: View, event: MotionEvent): Boolean {
        if (!editMode) return false
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                resetEditTouch()
                editSourceId = sourceId
                editSourceView = sourceView
                sourceView.parent?.requestDisallowInterceptTouchEvent(true)
                editDownX = event.rawX
                editDownY = event.rawY
                editDragMoved = false
                return true
            }
            android.view.MotionEvent.ACTION_UP -> {
                val sourceId = editSourceId
                val wasDrag = editDragMoved
                resetEditTouch()
                if (sourceId == null) return false
                if (wasDrag) applyEditDrop(sourceId, event.rawX, event.rawY)
                return true
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                if (editSourceId == null) return false
                if (kotlin.math.hypot(
                        (event.rawX - editDownX).toDouble(),
                        (event.rawY - editDownY).toDouble()
                    ) > android.view.ViewConfiguration.get(context).scaledTouchSlop
                ) {
                    if (!editDragMoved) {
                        editHintRipple.setPaused(true)
                        service.inputView?.toolbarRow?.setEditRipplePaused(true)
                        editSourceView?.animate()?.cancel()
                        editSourceView?.animate()
                            ?.alpha(0.72f)
                            ?.scaleX(1.06f)
                            ?.scaleY(1.06f)
                            ?.setDuration(editAnimationDuration)
                            ?.setInterpolator(editAnimationInterpolator)
                            ?.start()
                    }
                    editDragMoved = true
                    editSourceView?.alpha = 0.72f
                    editSourceView?.elevation = context.dp(8).toFloat()
                    editSourceView?.translationX = event.rawX - editDownX
                    editSourceView?.translationY = event.rawY - editDownY
                    updateMenuEditPreview(sourceId = editSourceId!!, x = event.rawX, y = event.rawY)
                }
                return true
            }
            android.view.MotionEvent.ACTION_CANCEL -> {
                val hadSource = editSourceId != null
                resetEditTouch(animateBack = hadSource && editDragMoved)
                return hadSource
            }
        }
        return true
    }

    private fun resetEditTouch(animateBack: Boolean = false) {
        editHintRipple.setPaused(false)
        service.inputView?.toolbarRow?.setEditRipplePaused(false)
        service.inputView?.toolbarRow?.clearExternalDropPreview()
        service.inputView?.clearToolbarDragPreview()
        if (animateBack && editAnimationDuration > 0L) {
            view.animateMenuTilesToOrigin(editAnimationDuration, editAnimationInterpolator)
            editSourceView?.animate()?.cancel()
            editSourceView?.animate()
                ?.translationX(0f)
                ?.translationY(0f)
                ?.alpha(1f)
                ?.scaleX(1f)
                ?.scaleY(1f)
                ?.setDuration(editAnimationDuration)
                ?.setInterpolator(editAnimationInterpolator)
                ?.start()
        } else {
            view.resetMenuTileTransforms()
            editSourceView?.animate()?.cancel()
            editSourceView?.alpha = 1f
            editSourceView?.translationX = 0f
            editSourceView?.translationY = 0f
            editSourceView?.scaleX = 1f
            editSourceView?.scaleY = 1f
        }
        menuPreviewTargets.clear()
        editSourceView?.parent?.requestDisallowInterceptTouchEvent(false)
        editSourceView?.elevation = 0f
        editSourceView = null
        editSourceId = null
        editDragMoved = false
    }

    private fun setEditMode(enabled: Boolean, redraw: Boolean = true) {
        editMode = enabled
        editLayout = if (enabled) ToolbarLayout.load() else null
        resetEditTouch()
        pendingEditPop = enabled
        if (enabled) {
            editHintRipple.start(SystemClock.uptimeMillis())
        } else {
            editHintRipple.stop()
            for (i in 0 until view.childCount) {
                EditHintRipple.resetPopAnimation(view.getChildAt(i))
            }
        }
        service.inputView?.let { inputView ->
            inputView.setToolbarEditing(enabled)
            inputView.toolbarRow.let { row ->
                row.onButtonDrop = if (enabled) ({ id, gap, rawX, rawY ->
                    applyEditDrop(id, rawX, rawY, gap)
                }) else null
                row.onButtonDrag = if (enabled) ({ id, rawX, rawY ->
                    editHintRipple.setPaused(true)
                    updateMenuEditPreview(id, rawX, rawY)
                }) else null
                row.onButtonDragFinished = if (enabled) ({
                    editHintRipple.setPaused(false)
                    inputView.clearToolbarDragPreview()
                    row.clearExternalDropPreview()
                    view.resetMenuTileTransforms()
                }) else null
            }
        }
        if (redraw) {
            renderEntries(fcitx.runImmediately { statusAreaActionsCached })
            if (enabled) {
                view.post {
                    if (editMode && pendingEditPop) {
                        pendingEditPop = false
                        popEditableMenuTiles()
                    }
                }
            }
        } else if (enabled) {
            view.post {
                if (editMode && pendingEditPop) {
                    pendingEditPop = false
                    popEditableMenuTiles()
                }
            }
        }
    }

    private fun entryButtonId(entry: StatusAreaEntry): String? = when (entry) {
        is StatusAreaEntry.ActionEntry -> entry.buttonAction.id
        is StatusAreaEntry.CustomEntry -> entry.buttonId
        is StatusAreaEntry.Folder -> entry.button.id
        else -> null
    }

    private fun toolbarChildIndexes(layout: ButtonsLayoutConfig, row: View): List<Int> {
        val group = row as ViewGroup
        val fullIds = layout.kawaiiBarButtons.map { it.id }
        return (0 until group.childCount).mapNotNull { position ->
            val id = group.getChildAt(position).tag as? String ?: return@mapNotNull null
            fullIds.indexOf(id).takeIf { it >= 0 }
        }
    }

    /** Convert a gap among currently visible toolbar children to the complete config index. */
    private fun toolbarInsertionIndex(
        layout: ButtonsLayoutConfig,
        row: View,
        visibleGap: Int
    ): Int {
        val visibleIds = toolbarChildIndexes(layout, row).map { index ->
            layout.kawaiiBarButtons[index].id
        }
        return ToolbarLayout.insertionIndex(layout.kawaiiBarButtons, visibleIds, visibleGap)
    }

    /** Find the complete config slot nearest to a screen-space drop point. */
    private fun toolbarNearestIndex(
        layout: ButtonsLayoutConfig,
        row: View,
        rowLocation: IntArray,
        x: Float
    ): Int? {
        val group = row as ViewGroup
        return (0 until group.childCount).mapNotNull { position ->
            val child = group.getChildAt(position)
            val id = child.tag as? String ?: return@mapNotNull null
            val index = layout.kawaiiBarButtons.indexOfFirst { it.id == id }
                .takeIf { it >= 0 } ?: return@mapNotNull null
            val center = rowLocation[0] +
                (child.left + child.right) / 2f - group.scrollX
            Pair(kotlin.math.abs(x - center), index)
        }.minByOrNull { it.first }?.second
    }

    private fun toolbarDropGap(row: View, rowLocation: IntArray, x: Float): Int {
        val group = row as ViewGroup
        return (0 until group.childCount).count { position ->
            val child = group.getChildAt(position)
            val center = rowLocation[0] +
                (child.left + child.right) / 2f - group.scrollX
            x >= center
        }
    }

    private data class MenuTile(val position: Int, val id: String, val view: View)

    private fun menuTiles(layout: ButtonsLayoutConfig, excludingId: String? = null): List<MenuTile> =
        (0 until adapter.itemCount).mapNotNull { position ->
            val id = entryButtonId(adapter.entries[position]) ?: return@mapNotNull null
            if (id == excludingId || layout.statusAreaButtons.none { it.id == id }) return@mapNotNull null
            val tile = view.findViewHolderForAdapterPosition(position)?.itemView
                ?: return@mapNotNull null
            MenuTile(position, id, tile)
        }

    private fun visibleMenuButtonIds(layout: ButtonsLayoutConfig, excludingId: String? = null): List<String> =
        adapter.entries.mapNotNull(::entryButtonId)
            .filter { id -> id != excludingId && layout.statusAreaButtons.any { it.id == id } }
            .distinct()

    private fun menuDropGap(menuIds: List<String>, tiles: List<MenuTile>, x: Float, y: Float): Int {
        data class Target(val tile: MenuTile, val distance: Float, val after: Boolean)
        val targets = tiles.map { tile ->
            val location = IntArray(2).also { tile.view.getLocationOnScreen(it) }
            // The hit target follows the animated tile, while its adapter order remains stable.
            val centerX = location[0] - tile.view.translationX + tile.view.width / 2f
            val centerY = location[1] - tile.view.translationY + tile.view.height / 2f
            val after = if (kotlin.math.abs(x - centerX) > kotlin.math.abs(y - centerY)) {
                if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) x <= centerX else x >= centerX
            } else {
                y >= centerY
            }
            Target(tile, kotlin.math.abs(x - centerX) + kotlin.math.abs(y - centerY), after)
        }
        val target = targets.minByOrNull { it.distance } ?: return menuIds.size
        val ordinal = menuIds.indexOf(target.tile.id)
        if (ordinal < 0) return menuIds.size
        return (ordinal + if (target.after) 1 else 0).coerceIn(0, menuIds.size)
    }

    private fun menuInsertionIndex(
        layout: ButtonsLayoutConfig,
        x: Float,
        y: Float,
        sourceId: String? = null
    ): Int {
        val menuIds = visibleMenuButtonIds(layout, sourceId)
        val tiles = menuTiles(layout, sourceId)
        return ToolbarLayout.insertionIndex(
            layout.statusAreaButtons,
            menuIds,
            menuDropGap(menuIds, tiles, x, y)
        )
    }

    /** Preview the final grid order while the finger is still down. */
    private fun updateMenuEditPreview(sourceId: String, x: Float, y: Float) {
        val layout = editLayout ?: return
        val row = service.inputView?.toolbarRow
        val rowLocation = row?.let { IntArray(2).also { location -> it.getLocationOnScreen(location) } }
        val inToolbar = row != null && rowLocation != null &&
            x >= rowLocation[0] && x <= rowLocation[0] + row.width &&
            y >= rowLocation[1] && y <= rowLocation[1] + row.height
        if (inToolbar) {
            if (layout.statusAreaButtons.any { it.id == sourceId }) {
                row.previewExternalDrop(
                    sourceId,
                    x,
                    y,
                    toolbarIsFull = layout.kawaiiBarButtons.size >= ToolbarLayout.LIMIT
                )
            }
            view.resetMenuTileTransforms(excluding = editSourceView)
            findToolbarDragSource(sourceId)?.let { service.inputView?.updateToolbarDragPreview(it) }
            return
        }
        val menuLocation = IntArray(2).also { view.getLocationOnScreen(it) }
        val inMenu = x >= menuLocation[0] && x <= menuLocation[0] + view.width &&
            y >= menuLocation[1] && y <= menuLocation[1] + view.height
        if (layout.kawaiiBarButtons.any { it.id == sourceId }) {
            row?.clearInternalDropPreview()
        } else {
            row?.clearExternalDropPreview()
        }

        if (!inMenu) {
            view.resetMenuTileTransforms(excluding = editSourceView)
            findToolbarDragSource(sourceId)?.let { service.inputView?.updateToolbarDragPreview(it) }
            return
        }

        findToolbarDragSource(sourceId)?.let { service.inputView?.updateToolbarDragPreview(it) }
        val menuIds = visibleMenuButtonIds(layout, sourceId)
        val tiles = menuTiles(layout, sourceId)
        val gap = menuDropGap(menuIds, tiles, x, y)
        val desiredIds = menuIds.toMutableList().apply { add(gap, sourceId) }
        val anchor = tiles.firstOrNull() ?: return
        val spanCount = 4
        val cellWidth = ((view.width - view.paddingLeft - view.paddingRight) / spanCount)
            .takeIf { it > 0 } ?: return
        val cellHeight = anchor.view.height.takeIf { it > 0 } ?: return
        fun physicalColumn(position: Int) = if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            spanCount - 1 - position % spanCount
        } else {
            position % spanCount
        }
        val baseLeft = anchor.view.left - physicalColumn(anchor.position) * cellWidth
        val baseTop = anchor.view.top - (anchor.position / spanCount) * cellHeight
        val firstMenuPosition = 2 // The edit and app-settings entries are fixed at adapter positions 0 and 1.

        tiles.forEach { tile ->
            val targetPosition = firstMenuPosition + desiredIds.indexOf(tile.id)
            val targetLeft = baseLeft + physicalColumn(targetPosition) * cellWidth
            val targetTop = baseTop + (targetPosition / spanCount) * cellHeight
            val targetX = targetLeft - tile.view.left.toFloat()
            val targetY = targetTop - tile.view.top.toFloat()
            animateMenuTile(tile.view, targetX, targetY)
        }
    }

    private fun animateMenuTile(tile: View, targetX: Float, targetY: Float) {
        val target = MenuPreviewTarget(targetX, targetY)
        if (menuPreviewTargets[tile] == target) return
        menuPreviewTargets[tile] = target
        if (editAnimationDuration == 0L) {
            tile.animate().cancel()
            tile.translationX = targetX
            tile.translationY = targetY
        } else {
            tile.animate().cancel()
            tile.animate()
                .translationX(targetX)
                .translationY(targetY)
                .setDuration(editAnimationDuration)
                .setInterpolator(editAnimationInterpolator)
                .start()
        }
    }

    private fun findToolbarDragSource(sourceId: String): View? {
        val row = service.inputView?.toolbarRow as? ViewGroup
        return (0 until (row?.childCount ?: 0)).asSequence()
            .mapNotNull { row?.getChildAt(it) }
            .firstOrNull { it.tag == sourceId }
            ?: editSourceView?.takeIf { editSourceId == sourceId }
    }

    private fun androidx.recyclerview.widget.RecyclerView.resetMenuTileTransforms(excluding: View? = null) {
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            if (child === excluding) continue
            val hadPreviewTarget = menuPreviewTargets.remove(child) != null
            if (!hadPreviewTarget && kotlin.math.abs(child.translationX) <= 0.5f &&
                kotlin.math.abs(child.translationY) <= 0.5f && kotlin.math.abs(child.alpha - 1f) <= 0.005f &&
                kotlin.math.abs(child.scaleX - 1f) <= 0.005f && kotlin.math.abs(child.scaleY - 1f) <= 0.005f &&
                child.elevation == 0f
            ) continue
            child.animate().cancel()
            child.translationX = 0f
            child.translationY = 0f
            child.alpha = 1f
            child.scaleX = 1f
            child.scaleY = 1f
            child.elevation = 0f
        }
    }

    private fun androidx.recyclerview.widget.RecyclerView.animateMenuTilesToOrigin(
        duration: Long,
        interpolator: DecelerateInterpolator
    ) {
        menuPreviewTargets.clear()
        for (index in 0 until childCount) {
            getChildAt(index).animate().cancel()
            getChildAt(index).animate()
                .translationX(0f)
                .translationY(0f)
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(duration)
                .setInterpolator(interpolator)
                .start()
        }
    }

    private fun applyEditDrop(sourceId: String, x: Float, y: Float, toolbarGap: Int? = null) {
        val row = service.inputView?.toolbarRow
        val rowLocation = row?.let { location ->
            IntArray(2).also { location.getLocationOnScreen(it) }
        }
        val toToolbar = row != null && rowLocation != null &&
            x >= rowLocation[0] && x <= rowLocation[0] + row.width &&
            y >= rowLocation[1] && y <= rowLocation[1] + row.height
        val menuLocation = IntArray(2).also { view.getLocationOnScreen(it) }
        val toMenu = x >= menuLocation[0] && x <= menuLocation[0] + view.width &&
            y >= menuLocation[1] && y <= menuLocation[1] + view.height
        if (!toToolbar && !toMenu) return
        val layout = ToolbarLayout.load()
        val next = if (toToolbar) {
            val targetRow = requireNotNull(row)
            val targetLocation = requireNotNull(rowLocation)
            val sourceIsMenu = layout.statusAreaButtons.any { it.id == sourceId }
            val visibleGap = toolbarGap ?: toolbarDropGap(targetRow, targetLocation, x)
            val index = if (sourceIsMenu && layout.kawaiiBarButtons.size >= ToolbarLayout.LIMIT) {
                toolbarNearestIndex(layout, targetRow, targetLocation, x)
                    ?: layout.kawaiiBarButtons.lastIndex
            } else {
                toolbarInsertionIndex(layout, targetRow, visibleGap)
            }
            ToolbarLayout.move(layout, sourceId, true, index)
        } else {
            val index = menuInsertionIndex(layout, x, y, sourceId)
            ToolbarLayout.move(layout, sourceId, false, index)
        }
        AppPrefs.getInstance().internal.toolbarOrder.setValue(
            ToolbarLayout.encode(next)
        )
        service.inputView?.refreshToolbarOrder()
        editLayout = next
        currentButtonsConfig = loadButtonsConfig()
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
                // The edit entry must remain clickable while editing so the user can leave
                // edit mode. All other menu actions are disabled until the layout is saved by
                // a drop gesture.
                if (editMode && !(entry is StatusAreaEntry.Android &&
                            entry.type == StatusAreaEntry.Android.Type.EditButtons)) return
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
                            setEditMode(!editMode)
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

            override fun onItemTouch(view: View, entry: StatusAreaEntry, event: MotionEvent): Boolean {
                if (!editMode || (entry is StatusAreaEntry.Android &&
                            entry.type == StatusAreaEntry.Android.Type.EditButtons)) return false
                val id = when (entry) {
                    is StatusAreaEntry.ActionEntry -> entry.buttonAction.id
                    is StatusAreaEntry.CustomEntry -> entry.buttonId
                    is StatusAreaEntry.Folder -> entry.button.id
                    else -> return false
                }
                return editTouch(id, view, event)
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
            // Leave headroom above row 0 so the expanding edit-hint ripple isn't clipped by the toolbar.
            clipToPadding = false
            setPadding(paddingLeft, dp(12), paddingRight, paddingBottom)
            layoutManager = gridLayoutManager(4)
            adapter = this@StatusAreaWindow.adapter
            addItemDecoration(editHintDecoration)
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
        setEditMode(false, redraw = false)
        service.toolbarFolderPopup.dismiss()
        ConfigProviders.removeButtonsLayoutListener(buttonsChanged)
        popupMenu?.dismiss()
        popupMenu = null
    }

}
