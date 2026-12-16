/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.dialog.MaterialAlertDialogBuilder

import android.graphics.Typeface
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import com.google.android.material.appbar.MaterialToolbar as Toolbar
import androidx.lifecycle.lifecycleScope
import androidx.activity.result.ActivityResult
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.encodeToString
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.input.AutoScaleTextView
import org.fcitx.fcitx5.android.input.action.ButtonAction
import org.fcitx.fcitx5.android.input.action.TextProcessingAction
import org.fcitx.fcitx5.android.input.config.ButtonsLayoutConfig
import org.fcitx.fcitx5.android.input.config.ButtonIconFile
import org.fcitx.fcitx5.android.input.config.ConfigProviders
import org.fcitx.fcitx5.android.input.config.ConfigProvider
import org.fcitx.fcitx5.android.input.config.ConfigurableButton
import org.fcitx.fcitx5.android.input.config.displayedKawaiiBarButtons
import org.fcitx.fcitx5.android.input.config.includingMembers
import org.fcitx.fcitx5.android.input.config.visibleButtons
import org.fcitx.fcitx5.android.input.keyboard.KeyRef
import org.fcitx.fcitx5.android.input.keyboard.MacroStep
import org.fcitx.fcitx5.android.input.voice.js.JsAppButtonBinding
import org.fcitx.fcitx5.android.input.voice.js.JsServiceModeBinding
import org.fcitx.fcitx5.android.input.voice.js.JsServiceModePicker
import org.fcitx.fcitx5.android.utils.Locales
import org.fcitx.fcitx5.android.ui.main.settings.behavior.data.LayoutDataManager
import org.fcitx.fcitx5.android.ui.main.settings.behavior.dialog.MacroEditorDialogFragment
import org.fcitx.fcitx5.android.ui.main.settings.behavior.utils.LayoutJsonUtils
import org.fcitx.fcitx5.android.utils.serializable
import org.fcitx.fcitx5.android.utils.parcelable
import splitties.dimensions.dp
import splitties.resources.drawable
import org.fcitx.fcitx5.android.utils.settingsColor
import splitties.views.backgroundColor
import splitties.views.dsl.core.Ui
import splitties.views.dsl.core.add
import splitties.views.dsl.core.frameLayout
import splitties.views.dsl.core.imageView
import splitties.views.dsl.core.lParams
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.textView
import splitties.views.dsl.core.view
import splitties.views.dsl.core.wrapContent
import splitties.views.gravityCenter
import splitties.views.imageDrawable
import java.io.File

private val prettyJson = kotlinx.serialization.json.Json { prettyPrint = true }

private val ICON_PICKER_MIME_TYPES = arrayOf(
    "image/png", "image/webp", "image/svg+xml", "text/xml", "application/xml"
)

private fun ConfigurableButton.normalizedIcon(): ConfigurableButton {
    val normalizedIcon = if (ButtonIconFile.isFileIcon(icon)) ButtonIconFile.toRelative(icon!!) else icon
    val normalizedAscii = if (ButtonIconFile.isFileIcon(iconAscii)) ButtonIconFile.toRelative(iconAscii!!) else iconAscii
    return copy(icon = normalizedIcon, iconAscii = normalizedAscii, members = members.map { it.normalizedIcon() })
}

/**
 * Unified activity for customizing buttons in both Kawaii Bar and Status Area.
 * Uses a grid layout similar to Status Area for button display.
 */
class ButtonsCustomizerActivity : SettingsUiActivity() {

    private val toolbar by lazy {
        Toolbar(this).apply {
            backgroundColor = settingsColor(com.google.android.material.R.attr.colorSurfaceContainer)
            setTitleTextColor(settingsColor(android.R.attr.textColorPrimary))
            elevation = 0f
        }
    }

    private val scrollView by lazy {
        androidx.core.widget.NestedScrollView(this).apply {
            isFillViewport = true
            isNestedScrollingEnabled = true
        }
    }

    private val mainContainer by lazy {
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(0, pad, 0, pad)
        }
    }

    private val recyclerView by lazy {
        RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@ButtonsCustomizerActivity, 4).apply {
                spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(position: Int): Int =
                        if (items.getOrNull(position) is ListItem.SectionHeader) 4 else 1
                }
            }
            layoutParams = LinearLayout.LayoutParams(matchParent, wrapContent).apply {
                leftMargin = dp(16)
                rightMargin = dp(16)
            }
            isNestedScrollingEnabled = false
            itemAnimator = androidx.recyclerview.widget.DefaultItemAnimator().apply {
                supportsChangeAnimations = false
            }
        }
    }

    private val ui by lazy {
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(
                toolbar,
                LinearLayout.LayoutParams(matchParent, wrapContent)
            )
            addView(
                scrollView,
                LinearLayout.LayoutParams(matchParent, matchParent)
            )
        }
    }

    private val provider: ConfigProvider = ConfigProviders.provider
    private val theme: Theme by lazy { ThemeManager.activeTheme }

    /** Serializer for the draft config stashed in [onSaveInstanceState]. */
    private val configJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

    // System button configs (not part of the drag-and-drop list)
    private var toolbarToggleConfig: ConfigurableButton = ConfigurableButton("toolbar_toggle")
    private var hideKeyboardConfig: ConfigurableButton = ConfigurableButton("hide_keyboard")

    // Combined list: Section headers + buttons
    private val items = mutableListOf<ListItem>()
    private var originalItems = listOf<ListItem>()
    private var saveMenuItem: MenuItem? = null
    private var adapter: CombinedAdapter? = null
    private var positionEditor: ToolbarPositionEditor? = null
    private var buttonPosition: Int? = null
    private var originalPosition: Int? = null
    private lateinit var drag: ToolbarButtonDrag
    private val exitCallback by lazy {
        onBackPressedDispatcher.addCallback(this, enabled = false) { requestExit() }
    }

    // Share the runtime catalog so new actions appear in both settings add controls.
    // input_method_options remains fixed at the end of Status Area.
    private val availableButtons = ButtonAction.allConfigurableActions
        .filterNot { it.id == "input_method_options" }
        .map { ButtonDefinition(it.id, it.defaultIcon, it.defaultLabelRes) }

    /**
     * Set of built-in button IDs that cannot be deleted or have custom labels.
     * These are the core buttons that are always available in the app.
     */
    private val builtInButtonIds = (availableButtons.map { it.id } + listOf("toolbar_toggle", "hide_keyboard")).toSet()

    data class ButtonDefinition(
        val id: String,
        val iconRes: Int,
        val labelRes: Int
    )

    // Sealed class for list items
    sealed class ListItem {
        data class SectionHeader(val section: Section) : ListItem()
        data class ButtonItem(val button: ConfigurableButton, val section: Section) : ListItem()
        data class AddButtonItem(val buttonDef: ButtonDefinition) : ListItem()
        data object AddButtonPlaceholder : ListItem() // "+" button for Kawaii Bar
        data object StatusAreaAddButtonPlaceholder : ListItem() // "+" button for Status Area
    }

    enum class Section {
        SystemBar,
        KawaiiBar,
        StatusArea,
        AddButtons
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        supportFragmentManager.setFragmentResultListener(
            MacroEditorDialogFragment.RESULT_REQUEST_KEY, this
        ) { _, result ->
            handleMacroEditorResult(ActivityResult(
                result.getInt(MacroEditorDialogFragment.RESULT_CODE),
                result.parcelable<Intent>(MacroEditorDialogFragment.RESULT_DATA)
            ))
        }
        setContentView(ui)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setTitle(R.string.edit_buttons)


        loadState()
        // Restore the in-progress edit after a configuration change instead of silently
        // reverting to what is on disk.
        savedInstanceState?.let(::restoreDraft)
        buildUi()
        updateSaveButtonState()
    }

    private fun requestExit() {
        if (!exitCallback.isEnabled) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.toolbar_unsaved)
            .setPositiveButton(R.string.save) { _, _ ->
                saveConfig()
                if (!exitCallback.isEnabled) finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.text_keyboard_layout_discard_changes_positive) { _, _ -> finish() }
            .show()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        runCatching {
            outState.putString(STATE_DRAFT_CONFIG, configJson.encodeToString(buildDraftConfig()))
        }.onFailure { android.util.Log.w(TAG, "Failed to save draft buttons config", it) }
        outState.putString(STATE_PENDING_MACRO_BUTTON_ID, pendingMacroButtonId)
        outState.putString(STATE_PENDING_ICON_BUTTON_ID, pendingIconButtonId)
        outState.putString(STATE_PENDING_ICON_ASCII_BUTTON_ID, pendingIconAsciiButtonId)
    }

    private fun restoreDraft(state: Bundle) {
        pendingMacroButtonId = state.getString(STATE_PENDING_MACRO_BUTTON_ID)
        pendingIconButtonId = state.getString(STATE_PENDING_ICON_BUTTON_ID)
        pendingIconAsciiButtonId = state.getString(STATE_PENDING_ICON_ASCII_BUTTON_ID)
        val json = state.getString(STATE_DRAFT_CONFIG) ?: return
        val draft = runCatching { configJson.decodeFromString<ButtonsLayoutConfig>(json) }
            .onFailure { android.util.Log.w(TAG, "Failed to restore draft buttons config", it) }
            .getOrNull() ?: return
        applyConfigToItems(draft)
        // originalItems stays as loaded from disk, so "has unsaved changes" remains correct.
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        saveMenuItem = menu.add(Menu.NONE, MENU_SAVE_ID, Menu.NONE, "${getString(R.string.save)}")
        saveMenuItem?.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_WITH_TEXT)
        updateSaveButtonState()
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> {
            requestExit()
            true
        }
        MENU_SAVE_ID -> {
            saveConfig()
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun loadState() {
        // Load unified buttons layout config
        val snapshot = ConfigProviders.readButtonsLayoutConfig<ButtonsLayoutConfig>()
        val config = snapshot?.value ?: ButtonsLayoutConfig.default()
        applyConfigToItems(config)
        originalItems = items.toList()
        originalPosition = buttonPosition
    }

    private fun updateAddButtonsSection() {
        // Remove existing AddButtons section
        items.removeAll {
            it is ListItem.AddButtonItem ||
                (it is ListItem.SectionHeader && it.section == Section.AddButtons)
        }
        items.add(ListItem.SectionHeader(Section.AddButtons))

        // Get all current button IDs
        val currentIds = configuredIds()

        // Find buttons that can be added
        val availableIds = availableButtons.filter { it.id == TextProcessingAction.id || it.id !in currentIds }

        if (availableIds.isNotEmpty()) {
            availableIds.forEach { buttonDef ->
                items.add(ListItem.AddButtonItem(buttonDef))
            }
        }
    }

    private fun buildUi() {
        mainContainer.removeAllViews()

        positionEditor = ToolbarPositionEditor(this, theme, buttonPosition) {
            buttonPosition = it
            updateSaveButtonState()
        }.also { mainContainer.addView(it) }

        val usageHint = TextView(this).apply {
            text = getString(R.string.buttons_customizer_hint)
            textSize = 12f
            setTextColor(settingsColor(android.R.attr.textColorSecondary))
            setPadding(dp(16), 0, dp(16), dp(8))
        }
        mainContainer.addView(usageHint)

        // Setup RecyclerView
        adapter = CombinedAdapter()
        recyclerView.adapter = adapter
        recyclerView.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(outRect: android.graphics.Rect, view: android.view.View, parent: RecyclerView, state: RecyclerView.State) {
                val position = parent.getChildAdapterPosition(view)
                if (position >= 0 && position < items.size) {
                    when (items[position]) {
                        is ListItem.SectionHeader -> {
                            outRect.set(0, dp(12), 0, dp(4))
                        }
                        is ListItem.ButtonItem, is ListItem.AddButtonItem,
                        ListItem.AddButtonPlaceholder, ListItem.StatusAreaAddButtonPlaceholder -> {
                            outRect.top = dp(4)
                            outRect.bottom = dp(4)
                            outRect.left = dp(4)
                            outRect.right = dp(4)
                        }
                    }
                }
            }
        })

        mainContainer.addView(recyclerView)
        scrollView.addView(
            mainContainer,
            android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = android.view.Gravity.TOP
            }
        )

        drag = ToolbarButtonDrag(scrollView, recyclerView, items, ::dropButton)
    }

    private fun configuredIds() = items.filterIsInstance<ListItem.ButtonItem>()
        .map { it.button }.includingMembers().mapTo(mutableSetOf()) { it.id }

    private fun refreshDraft() {
        updateAddButtonsSection()
        adapter?.notifyDataSetChanged()
        updateSaveButtonState()
    }

    private fun sectionEnd(section: Section): Int = items.indexOfFirst {
        if (section == Section.KawaiiBar) it is ListItem.AddButtonPlaceholder
        else it is ListItem.StatusAreaAddButtonPlaceholder
    }

    private fun dropButton(source: ListItem.ButtonItem, target: ListItem, combine: Boolean, before: Boolean = true) {
        if (source == target || source.section == Section.SystemBar || source !in items || target !in items) return
        if (target is ListItem.AddButtonItem) {
            if (!source.button.isFolder) removeButton(source)
            return
        }
        val destination = when (target) {
            is ListItem.ButtonItem -> target.section
            ListItem.AddButtonPlaceholder -> Section.KawaiiBar
            ListItem.StatusAreaAddButtonPlaceholder -> Section.StatusArea
            else -> return
        }
        if (destination == Section.SystemBar) return
        if (combine && target is ListItem.ButtonItem) {
            if (source.button.isFolder || source.button.id == target.button.id) return
            val folder = if (target.button.isFolder) {
                target.button.copy(members = target.button.members + source.button)
            } else {
                ConfigurableButton(nextId("group"), label = getString(R.string.toolbar_folder),
                    members = listOf(target.button, source.button))
            }
            items[items.indexOf(target)] = target.copy(button = folder)
            items.remove(source)
        } else {
            items.remove(source)
            // The pointer chooses a side of a peer. The plus tile always appends.
            val targetAfterRemoval = items.indexOf(target)
            val index = if (target is ListItem.ButtonItem && !before) targetAfterRemoval + 1 else targetAfterRemoval
            items.add(index, source.copy(section = destination))
        }
        refreshDraft()
    }

    private fun displayName(button: ConfigurableButton): String = button.label ?: when (button.id) {
        "toolbar_toggle" -> getString(R.string.status_area)
        "hide_keyboard" -> getString(R.string.hide_keyboard)
        else -> ButtonAction.fromId(button.id)?.let { getString(it.defaultLabelRes) } ?: button.id
    }

    private fun openActions(item: ListItem.ButtonItem, position: Int) {
        val button = item.button
        if (item.section == Section.SystemBar || button.id == "js_tools") {
            openButtonEditor(button, position, item.section)
            return
        }
        val actions = buildList<Pair<Int, () -> Unit>> {
            if (button.isFolder) {
                add(R.string.toolbar_folder_edit to { editFolder(item) })
            } else {
                add(R.string.toolbar_button_edit to { openButtonEditor(button, position, item.section) })
                val choices = items.filterIsInstance<ListItem.ButtonItem>()
                    .filter { it != item && it.section != Section.SystemBar }
                if (choices.isNotEmpty()) add(R.string.toolbar_folder_join to { chooseFolder(item, choices) })
            }
            fun moveToPeer(offset: Int, label: Int) {
                val peer = items.getOrNull(position + offset) as? ListItem.ButtonItem ?: return
                if (peer.section == item.section) add(label to {
                    dropButton(item, peer, false, before = offset < 0)
                })
            }
            moveToPeer(-1, R.string.toolbar_button_previous)
            moveToPeer(1, R.string.toolbar_button_next)
            val toTop = item.section == Section.StatusArea
            val destination = if (toTop) Section.KawaiiBar else Section.StatusArea
            val label = if (toTop) R.string.toolbar_button_top else R.string.toolbar_button_menu
            add(label to { dropButton(item, items[sectionEnd(destination)], false) })
            if (button.isFolder) add(R.string.toolbar_folder_split to { replaceFolder(item, button.members) })
            else add(R.string.toolbar_button_remove to { removeButton(item) })
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(displayName(button))
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, i -> actions[i].second() }
            .show()
    }

    private fun removeButton(item: ListItem.ButtonItem) {
        fun remove() {
            items.remove(item)
            refreshDraft()
        }
        if (item.button == ConfigurableButton(item.button.id) && item.button.id in builtInButtonIds) {
            remove()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete_button_title)
            .setMessage(R.string.delete_button_confirm)
            .setPositiveButton(R.string.toolbar_button_remove) { _, _ -> remove() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun chooseFolder(item: ListItem.ButtonItem, choices: List<ListItem.ButtonItem>) {
        val labels = choices.map {
            val section = if (it.section == Section.KawaiiBar) R.string.kawaii_bar_section else R.string.status_area_section
            val title = if (it.button.isFolder) getString(R.string.toolbar_folder_count,
                displayName(it.button), it.button.members.size) else displayName(it.button)
            getString(R.string.toolbar_folder_target_label, title, getString(section))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.toolbar_folder_target)
            .setItems(labels.toTypedArray()) { _, index -> dropButton(item, choices[index], true) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun replaceFolder(item: ListItem.ButtonItem, replacements: List<ConfigurableButton>) {
        val index = items.indexOf(item)
        if (index < 0) return
        items.removeAt(index)
        items.addAll(index, replacements.map { item.copy(button = it) })
        refreshDraft()
    }

    private fun editFolder(item: ListItem.ButtonItem) {
        showToolbarFolderEditor(item.button, ::displayName) { replaceFolder(item, it) }
    }

    private fun openAddButtonDialog(buttonDef: ButtonDefinition) {
        if (buttonDef.id == "js_tools") {
            selectJsApp { selected -> openAddButtonSectionDialog(selected) }
            return
        }
        if (buttonDef.id == TextProcessingAction.id) {
            selectTextProcessing { selected -> openAddButtonSectionDialog(selected) }
            return
        }
        openAddButtonSectionDialog(ConfigurableButton(id = buttonDef.id))
    }

    private fun openAddButtonSectionDialog(newButton: ConfigurableButton) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.add_button_to_section_title))
            .setItems(arrayOf(getString(R.string.kawaii_bar_section), getString(R.string.status_area_section))) { _, which ->
                val targetSection = if (which == 0) Section.KawaiiBar else Section.StatusArea
                val insertPosition = if (targetSection == Section.KawaiiBar) {
                    val kawaiiBarEndIndex = items.indexOfFirst { it is ListItem.AddButtonPlaceholder }
                    if (kawaiiBarEndIndex >= 0) kawaiiBarEndIndex else items.size
                } else {
                    val statusAreaEndIndex = items.indexOfFirst { it is ListItem.StatusAreaAddButtonPlaceholder }
                    if (statusAreaEndIndex >= 0) statusAreaEndIndex else items.size
                }
                insertButton(insertPosition, targetSection, newButton)
            }
            .show()
    }

    private fun selectTextProcessing(selected: (ConfigurableButton) -> Unit) {
        lifecycleScope.launch {
            try {
                val configured = configuredIds()
                val choices = JsServiceModeBinding.available(Locales.uiLanguageTag)
                    .filter { choice ->
                        JsServiceModeBinding.encode(choice.target.pluginId, choice.target.serviceId, choice.target.modeId) !in configured
                    }
                if (isFinishing || isDestroyed) return@launch
                val genericAvailable = TextProcessingAction.id !in configured
                if (!genericAvailable && choices.isEmpty()) {
                    Toast.makeText(this@ButtonsCustomizerActivity, R.string.js_text_service_none, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                JsServiceModePicker.create(this@ButtonsCustomizerActivity, choices,
                    includeDefault = genericAvailable,
                ) { choice ->
                    if (!isFinishing && !isDestroyed) {
                        if (choice == null) {
                            selected(ConfigurableButton(TextProcessingAction.id))
                        } else {
                            selected(ConfigurableButton(
                                id = requireNotNull(JsServiceModeBinding.encode(
                                    choice.target.pluginId, choice.target.serviceId, choice.target.modeId,
                                )),
                                label = choice.label,
                            ))
                        }
                    }
                }.show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@ButtonsCustomizerActivity, R.string.js_text_service_none, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun insertButton(position: Int, section: Section, button: ConfigurableButton) {
        if (button.id in configuredIds()) {
            Toast.makeText(this, R.string.edit_button_id_duplicate, Toast.LENGTH_SHORT).show()
            return
        }
        items.add(position, ListItem.ButtonItem(button, section))
        adapter?.notifyItemInserted(position)
        updateAddButtonsSection()
        adapter?.notifyDataSetChanged()
        updateSaveButtonState()
    }

    // Macro editor launcher

    private val macroJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * In-dialog receiver for a macro edit result.
     *
     * Only valid while this Activity instance and its dialog are alive. The result is also
     * applied straight to [items] via [applyMacroResultToButton] using the button id echoed
     * back through the Intent, so a result that arrives after the host was recreated (rotation,
     * process death) is still persisted instead of silently dropped.
     */
    private var pendingMacroCallback: ((List<MacroStep>?) -> Unit)? = null

    /** Button id whose macro is being edited; survives recreation via onSaveInstanceState. */
    private var pendingMacroButtonId: String? = null

    /** Button id whose icon is being picked; survives recreation via onSaveInstanceState. */
    private var pendingIconButtonId: String? = null

    /**
     * Button id whose ASCII-mode icon is being picked (language switch only).
     *
     * Kept apart from [pendingIconButtonId] so a pick that arrives after the host was recreated
     * still lands on the right one of the two icons.
     */
    private var pendingIconAsciiButtonId: String? = null

    // File picker for custom icon
    private var pendingIconCallback: ((String?) -> Unit)? = null
    private val iconPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            try {
                // Get the original filename from the content provider
                var fileName = "icon"
                contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0) fileName = cursor.getString(nameIdx)
                    }
                }
                val extDir = getExternalFilesDir(null) ?: filesDir
                val iconDir = File(extDir, ButtonIconFile.DIR)
                iconDir.mkdirs()
                // A document provider controls DISPLAY_NAME; it is never a path component.
                val extension = fileName.substringAfterLast('.', "").takeIf {
                    it.matches(Regex("[A-Za-z0-9]{1,10}"))
                }?.let { ".$it" } ?: ""
                require(iconDir.canonicalFile.parentFile == extDir.canonicalFile)
                val destFile = File.createTempFile("icon_", extension, iconDir)
                try {
                    require(destFile.canonicalFile.parentFile == iconDir.canonicalFile)
                    requireNotNull(contentResolver.openInputStream(uri)).use { input ->
                        destFile.outputStream().use { output -> input.copyTo(output) }
                    }
                } catch (e: Exception) {
                    destFile.delete()
                    throw e
                }
                // Store a portable relative path so the config survives export/import
                // across build variants with different applicationIds.
                val value = "${ButtonIconFile.PREFIX}${ButtonIconFile.DIR}/${destFile.name}"
                val callback = pendingIconCallback
                if (callback != null) {
                    callback.invoke(value)
                } else {
                    // Dialog is gone (host recreated): apply straight to the item list so the
                    // pick is not silently discarded.
                    val asciiButtonId = pendingIconAsciiButtonId
                    if (asciiButtonId != null) {
                        applyIconToButton(asciiButtonId, value, ascii = true)
                    } else {
                        pendingIconButtonId?.let { applyIconToButton(it, value) }
                    }
                }
            } catch (_: Exception) {
                pendingIconCallback?.invoke(null)
            }
        } else {
            pendingIconCallback?.invoke(null)
        }
        pendingIconButtonId = null
        pendingIconAsciiButtonId = null
    }

    /**
     * Apply a picked icon path directly to [items]; see [applyMacroResultToButton].
     *
     * [ascii] selects the language switch button's ASCII-mode icon instead of its main icon.
     */
    private fun applyIconToButton(buttonId: String, iconValue: String, ascii: Boolean = false) {
        val index = items.indexOfFirst { it is ListItem.ButtonItem && it.button.id == buttonId }
        if (index < 0) return
        val current = items[index] as? ListItem.ButtonItem ?: return
        val button = current.button
        items[index] = current.copy(
            button = if (ascii) button.copy(iconAscii = iconValue) else button.copy(icon = iconValue)
        )
        adapter?.notifyItemChanged(index)
        updateSaveButtonState()
    }

    private fun openMacroEditor(
        steps: List<MacroStep>?,
        targetButtonId: String?,
        callback: (List<MacroStep>?) -> Unit
    ) {
        pendingMacroCallback = callback
        pendingMacroButtonId = targetButtonId
        // availableLayoutTargets() reads and parses the whole layout file, so it runs on IO
        // (see D7) and the editor is launched once the list is ready.
        lifecycleScope.launch {
            val layoutTargets = availableLayoutTargets()
            val intent = Intent().apply {
                val stepsList = steps ?: emptyList()
                putExtra(MacroEditorDialogFragment.EXTRA_MACRO_STEPS_JSON, macroJson.encodeToString(stepsList))
                // Also include Map format for backward compatibility
                putExtra(MacroEditorDialogFragment.EXTRA_MACRO_STEPS, MacroEditorDialogFragment.toStepsExtra(stepsList))
                putExtra(MacroEditorDialogFragment.EXTRA_EVENT_TYPE, getString(R.string.edit_button_macro_event_type))
                putStringArrayListExtra(MacroEditorDialogFragment.EXTRA_LAYOUT_TARGETS, ArrayList(layoutTargets))
                // Carried through the result so the edit can be applied even if this Activity is
                // recreated while the editor is open.
                targetButtonId?.let { putExtra(MacroEditorDialogFragment.EXTRA_TARGET_TOKEN, it) }
            }
            MacroEditorDialogFragment.newInstance(intent)
                .show(supportFragmentManager, MacroEditorDialogFragment.TAG)
        }
    }

    private fun handleMacroEditorResult(result: ActivityResult) {
        val targetId = result.data?.getStringExtra(MacroEditorDialogFragment.EXTRA_TARGET_TOKEN)
            ?: pendingMacroButtonId
        if (result.resultCode == RESULT_OK) {
            val json = result.data?.getStringExtra(MacroEditorDialogFragment.EXTRA_MACRO_RESULT_JSON)
            val steps = if (json != null) {
                try { macroJson.decodeFromString<List<MacroStep>>(json) } catch (_: Exception) { null }
            } else null
            val resolvedSteps = steps ?: MacroEditorDialogFragment.fromStepsExtra(
                result.data?.serializable<ArrayList<Map<*, *>>>(MacroEditorDialogFragment.EXTRA_MACRO_RESULT)
            )
            val callback = pendingMacroCallback
            if (callback != null) callback.invoke(resolvedSteps)
            else if (targetId != null) applyMacroResultToButton(targetId, resolvedSteps)
        }
        pendingMacroCallback = null
        pendingMacroButtonId = null
    }

    /**
     * Apply a macro edit result directly to [items], for the case where the dialog (and its
     * callback) no longer exists because this Activity was recreated.
     */
    private fun applyMacroResultToButton(buttonId: String, steps: List<MacroStep>?) {
        val index = items.indexOfFirst { it is ListItem.ButtonItem && it.button.id == buttonId }
        if (index < 0) return
        val current = items[index] as? ListItem.ButtonItem ?: return
        items[index] = current.copy(button = current.button.copy(macroSteps = steps))
        adapter?.notifyItemChanged(index)
        updateSaveButtonState()
    }

    private suspend fun availableLayoutTargets(): List<String> = runCatching {
        val dataManager = LayoutDataManager(this)
        dataManager.loadFromFileAsync(ConfigProviders.provider.textKeyboardLayoutFile())
        val entryKeys = dataManager.entries.keys.toList()
        val layerAliases = entryKeys.mapNotNull { key ->
            val subMode = key.substringAfter(':', "")
            if (subMode.isNotEmpty() && LayoutJsonUtils.isLayerSubModeLabel(subMode)) {
                LayoutJsonUtils.childNameFromLayerLabel(subMode)
            } else {
                null
            }
        }
        (layerAliases + entryKeys).distinct().sortedWith(
            compareBy<String> { if (it.contains(':')) 1 else 0 }.thenBy { it }
        )
    }.getOrDefault(emptyList())

    private fun labeledInput(label: String, hint: String, value: String?, parent: LinearLayout): EditText {
        val row = LinearLayout(parent.context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, 0)
        }
        TextView(parent.context).apply {
            text = label
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(wrapContent, wrapContent).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        }.also { row.addView(it) }
        val editText = TextInputEditText(parent.context).apply {
            this.hint = hint
            setText(value ?: "")
            layoutParams = LinearLayout.LayoutParams(0, wrapContent).apply { weight = 1f; marginStart = dp(8) }
        }
        row.addView(editText)
        parent.addView(row)
        return editText
    }

    private fun openButtonEditor(button: ConfigurableButton, position: Int, section: Section) {
        if (button.id == "js_tools") {
            // The early unreleased implementation stored a generic runtime picker. Rebind that
            // placeholder in the editor; never send the user through a second picker on each tap.
            selectJsApp { selected ->
                if (selected.id in configuredIds()) {
                    Toast.makeText(this, R.string.edit_button_id_duplicate, Toast.LENGTH_SHORT).show()
                    return@selectJsApp
                }
                items[position] = ListItem.ButtonItem(selected.copy(
                    icon = button.icon,
                    text = button.text,
                ), section)
                adapter?.notifyItemChanged(position)
                updateAddButtonsSection()
                adapter?.notifyDataSetChanged()
                updateSaveButtonState()
            }
            return
        }
        val isBuiltIn = button.id in builtInButtonIds
        val isJsApp = JsAppButtonBinding.decode(button.id) != null
        val isServiceMode = JsServiceModeBinding.decode(button.id) != null
        val fixedIdentity = isBuiltIn || isJsApp || isServiceMode
        val removable = !isBuiltIn

        val dialogView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        // Macro steps data
        var currentSteps = button.macroSteps
        lateinit var stepsSummaryText: TextView
        fun stepsSummary(): String {
            val s = currentSteps ?: return "(none)"
            if (s.isEmpty()) return "(none)"
            return s.joinToString(" → ") { step ->
                when (step) {
                    is MacroStep.Tap -> "Tap ${step.keys.joinToString { (it as? KeyRef.Fcitx)?.code ?: it.toString() }}"
                    is MacroStep.Text -> "Text: ${step.text.take(12)}"
                    is MacroStep.AppAction -> "App: ${step.id}"
                    is MacroStep.Shortcut -> "Shortcut: ${step.key}"
                    is MacroStep.Edit -> "Edit: ${step.action}"
                    is MacroStep.Down -> "Down: ${step.keys.size} key(s)"
                    is MacroStep.Up -> "Up: ${step.keys.size} key(s)"
                    is MacroStep.LayerSwitch -> "Layer: ${step.mode}→${step.target}"
                }
            }
        }

        // JS App shortcuts keep their exact provider/App identity but remain removable.
        var idInput: EditText? = null
        if (!fixedIdentity) {
            idInput = labeledInput(getString(R.string.edit_button_label_id), getString(R.string.edit_button_hint_id), button.id, dialogView)
        }

        // Text icon input
        val textInput = labeledInput(getString(R.string.edit_button_label_text), getString(R.string.edit_button_hint_text), button.text, dialogView)

        // Dynamic JS App shortcuts retain and may customize the App label.
        var labelInput: EditText? = null
        if (!isBuiltIn) {
            labelInput = labeledInput(getString(R.string.edit_button_label_label), getString(R.string.custom_label_hint), button.label, dialogView)
        }

        // File icon picker
        var iconPath = button.icon
        lateinit var iconPathText: TextView
        val iconBtnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val pickIconBtn = MaterialButton(this).apply {
            text = getString(R.string.edit_button_pick_icon)
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(0, wrapContent).apply { weight = 1f; topMargin = dp(4) }
            setOnClickListener {
                pendingIconCallback = { path ->
                    if (path != null) {
                        iconPath = path
                        iconPathText.text = path.removePrefix("file:").takeLast(30)
                    }
                }
                // Remember which button this is for, so the picked icon can still be applied
                // if this Activity is recreated while the document picker is in front.
                pendingIconButtonId = button.id
                pendingIconAsciiButtonId = null
                iconPickerLauncher.launch(ICON_PICKER_MIME_TYPES)
            }
        }
        val clearIconBtn = MaterialButton(this).apply {
            text = "✕"
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(wrapContent, wrapContent).apply { marginStart = dp(4); topMargin = dp(4) }
            setOnClickListener {
                iconPath = null
                iconPathText.text = getString(R.string.edit_button_no_custom_icon)
            }
        }
        iconBtnRow.addView(pickIconBtn)
        iconBtnRow.addView(clearIconBtn)
        dialogView.addView(iconBtnRow)
        iconPathText = TextView(this).apply {
            text = if (button.icon != null && button.icon.startsWith("file:"))
                button.icon.removePrefix("file:").takeLast(30) else getString(R.string.edit_button_no_custom_icon)
            textSize = 11f
            setTextColor(settingsColor(android.R.attr.textColorSecondary))
            setPadding(dp(8), dp(2), 0, 0)
        }
        dialogView.addView(iconPathText)

        // 语言切换按钮的 ASCII mode 图标：中文态用上面那套，这里单独配一个。
        // 留空时 ASCII mode 沿用中文态的图标，只配了一个图标的用户切换后也不会掉回内置图标。
        var asciiIconPath = button.iconAscii
        if (button.id == LANGUAGE_SWITCH_ID) {
            dialogView.addView(TextView(this).apply {
                text = getString(R.string.edit_button_icon_ascii)
                textSize = 12f
                setTextColor(settingsColor(android.R.attr.textColorPrimary))
                setPadding(0, dp(8), 0, 0)
            })
            lateinit var asciiPathText: TextView
            val asciiBtnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            val pickAsciiIconBtn = MaterialButton(this).apply {
                text = getString(R.string.edit_button_pick_icon)
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(0, wrapContent).apply { weight = 1f; topMargin = dp(4) }
                setOnClickListener {
                    pendingIconCallback = { path ->
                        if (path != null) {
                            asciiIconPath = path
                            asciiPathText.text = path.removePrefix("file:").takeLast(30)
                        }
                    }
                    pendingIconButtonId = null
                    pendingIconAsciiButtonId = button.id
                    iconPickerLauncher.launch(ICON_PICKER_MIME_TYPES)
                }
            }
            val clearAsciiIconBtn = MaterialButton(this).apply {
                text = "✕"
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(wrapContent, wrapContent).apply { marginStart = dp(4); topMargin = dp(4) }
                setOnClickListener {
                    asciiIconPath = null
                    asciiPathText.text = getString(R.string.edit_button_no_custom_icon)
                }
            }
            asciiBtnRow.addView(pickAsciiIconBtn)
            asciiBtnRow.addView(clearAsciiIconBtn)
            dialogView.addView(asciiBtnRow)
            asciiPathText = TextView(this).apply {
                text = asciiIconPath?.removePrefix("file:")?.takeLast(30)
                    ?: getString(R.string.edit_button_no_custom_icon)
                textSize = 11f
                setTextColor(settingsColor(android.R.attr.textColorSecondary))
                setPadding(dp(8), dp(2), 0, 0)
            }
            dialogView.addView(asciiPathText)
        }

        // Edit Macro Steps button
        if (!fixedIdentity) {
            val macroBtn = MaterialButton(this).apply {
                text = getString(R.string.edit_button_macro)
                textSize = 12f
                layoutParams = LinearLayout.LayoutParams(matchParent, wrapContent).apply { topMargin = dp(4) }
                setOnClickListener {
                    openMacroEditor(currentSteps, button.id) { newSteps ->
                        if (newSteps != null) {
                            currentSteps = newSteps.ifEmpty { null }
                            stepsSummaryText.text = stepsSummary()
                        }
                    }
                }
            }
            dialogView.addView(macroBtn)
        }

        // Macro steps summary
        if (!fixedIdentity) {
            stepsSummaryText = TextView(this).apply {
                text = stepsSummary()
                textSize = 11f
                setTextColor(settingsColor(android.R.attr.textColorSecondary))
                setPadding(dp(8), dp(4), 0, 0)
            }
            dialogView.addView(stepsSummaryText)
        }

        // Delete button (only for non-built-in buttons) - shown as neutral button in dialog
        if (removable) {
            dialogView.addView(View(this).apply { layoutParams = ViewGroup.LayoutParams(0, dp(8)) })
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("${getString(R.string.edit_button_title)} ${displayName(button)}")
            .setView(android.widget.ScrollView(this).apply { addView(dialogView) })
            .apply {
                if (removable) {
                    setNeutralButton(R.string.delete) { dialog, _ ->
                        MaterialAlertDialogBuilder(this@ButtonsCustomizerActivity)
                            .setTitle(R.string.delete_button_title)
                            .setMessage(R.string.delete_button_confirm)
                            .setPositiveButton(R.string.delete) { _, _ ->
                                items.removeAt(position)
                                adapter?.notifyItemRemoved(position)
                                updateAddButtonsSection()
                                adapter?.notifyDataSetChanged()
                                updateSaveButtonState()
                                dialog.dismiss()
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .show()
                    }
                }
            }
            .setPositiveButton(R.string.ok) { _, _ ->
                val customText = textInput.text?.toString()?.trim()?.ifEmpty { null }
                val customLabel = if (isBuiltIn) button.label
                    else labelInput?.text?.toString()?.trim()?.ifEmpty { null }

                val newId = idInput?.text?.toString()?.trim()?.takeIf { it.isNotEmpty() } ?: button.id
                // Validate ID
                val reservedIds = setOf("more", "input_method_options")
                if (newId.isEmpty()) {
                    Toast.makeText(this@ButtonsCustomizerActivity, R.string.edit_button_id_empty, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (newId in reservedIds) {
                    Toast.makeText(this@ButtonsCustomizerActivity, R.string.edit_button_id_reserved, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (newId != button.id) {
                    if (newId in configuredIds()) {
                        Toast.makeText(this@ButtonsCustomizerActivity, R.string.edit_button_id_duplicate, Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                }

                val updatedButton = button.copy(
                    id = newId,
                    icon = iconPath,
                    iconAscii = asciiIconPath,
                    label = customLabel,
                    text = customText,
                    macroSteps = currentSteps
                )

                items[position] = ListItem.ButtonItem(updatedButton, section)
                adapter?.notifyItemChanged(position)
                updateSaveButtonState()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Snapshot of the current (possibly unsaved) edit, for [onSaveInstanceState]. */
    private fun buildDraftConfig(): ButtonsLayoutConfig {
        val buttonItems = items.filterIsInstance<ListItem.ButtonItem>()
        val systemItems = buttonItems.filter { it.section == Section.SystemBar }
        return ButtonsLayoutConfig(
            kawaiiBarButtons = buttonItems.filter { it.section == Section.KawaiiBar }.map { it.button },
            statusAreaButtons = buttonItems.filter { it.section == Section.StatusArea }.map { it.button },
            toolbarToggleButton = systemItems.find { it.button.id == "toolbar_toggle" }?.button
                ?: toolbarToggleConfig,
            hideKeyboardButton = systemItems.find { it.button.id == "hide_keyboard" }?.button
                ?: hideKeyboardConfig,
            kawaiiBarPosition = buttonPosition
        )
    }

    /** Rebuild [items] from the saved config or the in-progress draft without adding buttons. */
    private fun applyConfigToItems(config: ButtonsLayoutConfig) {
        buttonPosition = config.kawaiiBarPosition?.coerceIn(0, 100)
        toolbarToggleConfig = config.toolbarToggleButton.normalizedIcon()
        hideKeyboardConfig = config.hideKeyboardButton.normalizedIcon()
        items.clear()
        val kawaiiBarButtons = config.displayedKawaiiBarButtons()
        items.add(ListItem.SectionHeader(Section.KawaiiBar))
        kawaiiBarButtons.forEach { items.add(ListItem.ButtonItem(it, Section.KawaiiBar)) }
        items.add(ListItem.AddButtonPlaceholder)
        items.add(ListItem.SectionHeader(Section.StatusArea))
        config.statusAreaButtons.visibleButtons()
            .forEach { items.add(ListItem.ButtonItem(it, Section.StatusArea)) }
        items.add(ListItem.StatusAreaAddButtonPlaceholder)
        items.add(ListItem.SectionHeader(Section.SystemBar))
        items.add(ListItem.ButtonItem(toolbarToggleConfig, Section.SystemBar))
        items.add(ListItem.ButtonItem(hideKeyboardConfig, Section.SystemBar))
        updateAddButtonsSection()
    }

    private fun nextId(prefix: String): String {
        val ids = configuredIds()
        var index = 1
        while ("${prefix}_$index" in ids) index++
        return "${prefix}_$index"
    }

    private fun saveConfig() {
        // Extract system button configs from items
        val systemItems = items.filterIsInstance<ListItem.ButtonItem>()
            .filter { it.section == Section.SystemBar }
        toolbarToggleConfig = systemItems.find { it.button.id == "toolbar_toggle" }?.button ?: toolbarToggleConfig
        hideKeyboardConfig = systemItems.find { it.button.id == "hide_keyboard" }?.button ?: hideKeyboardConfig

        // Extract buttons for each section
        val kawaiiBarButtons = items.filterIsInstance<ListItem.ButtonItem>()
            .filter { it.section == Section.KawaiiBar }
            .map { it.button }

        val statusAreaButtons = items.filterIsInstance<ListItem.ButtonItem>()
            .filter { it.section == Section.StatusArea }
            .map { it.button }

        // Save unified config
        val buttonsLayoutFile = provider.buttonsLayoutConfigFile()
        if (buttonsLayoutFile == null || !saveUnifiedConfigToFile(
                buttonsLayoutFile, kawaiiBarButtons, statusAreaButtons, toolbarToggleConfig, hideKeyboardConfig
            )) return
        cleanupOrphanedIconFiles(kawaiiBarButtons, statusAreaButtons, toolbarToggleConfig, hideKeyboardConfig)

        originalItems = items.toList()
        originalPosition = buttonPosition
        updateSaveButtonState()
    }

    private fun saveUnifiedConfigToFile(file: File, kawaiiBarButtons: List<ConfigurableButton>, statusAreaButtons: List<ConfigurableButton>, toolbarToggleButton: ConfigurableButton, hideKeyboardButton: ConfigurableButton): Boolean {
        return try {
            // Ensure config directory exists
            file.parentFile?.mkdirs()

            // Create unified config, normalizing custom icon paths to the portable
            // relative form so exports remain valid across build variants.
            val config = ButtonsLayoutConfig(
                kawaiiBarButtons = kawaiiBarButtons.map { it.normalizedIcon() },
                statusAreaButtons = statusAreaButtons
                    .distinctBy { it.id }
                    .map { it.normalizedIcon() },
                toolbarToggleButton = toolbarToggleButton.normalizedIcon(),
                hideKeyboardButton = hideKeyboardButton.normalizedIcon(),
                kawaiiBarPosition = buttonPosition
            )

            val jsonContent = prettyJson.encodeToString(config) + "\n"
            // AtomicFile.finishWrite() can log a failed rename and return normally.
            // This writer reports replacement failures, so only a published config
            // may advance the draft baseline and collect old icon files.
            org.fcitx.fcitx5.android.utils.FileUtil.writeAtomically(file, jsonContent)
            true
        } catch (e: Exception) {
            Toast.makeText(this, "${getString(R.string.save_failed)}: ${e.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun cleanupOrphanedIconFiles(
        kawaiiBarButtons: List<ConfigurableButton>,
        statusAreaButtons: List<ConfigurableButton>,
        toolbarToggle: ConfigurableButton,
        hideKeyboard: ConfigurableButton
    ) {
        val extDir = getExternalFilesDir(null) ?: return
        val iconDir = File(extDir, ButtonIconFile.DIR)
        if (!iconDir.exists() || !iconDir.isDirectory) return

        val allButtons = kawaiiBarButtons + statusAreaButtons + listOf(toolbarToggle, hideKeyboard)
        val referencedNames = allButtons.includingMembers()
            .flatMap { listOfNotNull(it.icon, it.iconAscii) }
            .filter { it.startsWith(ButtonIconFile.PREFIX) }
            .map { it.removePrefix(ButtonIconFile.PREFIX).substringAfterLast('/') }
            .toSet()

        iconDir.listFiles()?.filter { it.isFile }?.forEach { file ->
            if (file.name !in referencedNames) {
                try { file.delete() } catch (_: Exception) { }
            }
        }
    }

    private fun updateSaveButtonState() {
        val dirty = items != originalItems || originalPosition != buttonPosition
        saveMenuItem?.isEnabled = dirty
        exitCallback.isEnabled = dirty
        positionEditor?.preview(buildDraftConfig())
    }

    private val VIEW_TYPE_BUTTON_ITEM = 1
    private val VIEW_TYPE_ADD_BUTTON_ITEM = 2
    private val VIEW_TYPE_ADD_PLACEHOLDER = 3
    private val VIEW_TYPE_SECTION_HEADER = 4

    private inner class CombinedAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        override fun getItemViewType(position: Int): Int {
            return when (items[position]) {
                is ListItem.SectionHeader -> VIEW_TYPE_SECTION_HEADER
                is ListItem.ButtonItem -> VIEW_TYPE_BUTTON_ITEM
                is ListItem.AddButtonItem -> VIEW_TYPE_ADD_BUTTON_ITEM
                is ListItem.AddButtonPlaceholder, is ListItem.StatusAreaAddButtonPlaceholder -> VIEW_TYPE_ADD_PLACEHOLDER
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                VIEW_TYPE_SECTION_HEADER -> SectionHeaderViewHolder(TextView(parent.context).apply {
                    textSize = 16f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(settingsColor(android.R.attr.textColorPrimary))
                    setPadding(dp(4), dp(8), dp(4), dp(4))
                    androidx.core.view.ViewCompat.setAccessibilityHeading(this, true)
                })
                VIEW_TYPE_BUTTON_ITEM -> createButtonViewHolder(parent)
                VIEW_TYPE_ADD_BUTTON_ITEM -> createAddButtonViewHolder(parent)
                VIEW_TYPE_ADD_PLACEHOLDER -> createAddPlaceholderViewHolder(parent)
                else -> throw IllegalArgumentException("Unknown view type: $viewType")
            }
        }

        private fun createAddPlaceholderViewHolder(parent: ViewGroup): AddPlaceholderViewHolder {
            val buttonEntryUi = ButtonEntryUi(this@ButtonsCustomizerActivity, theme, "", 0)
            return AddPlaceholderViewHolder(buttonEntryUi)
        }

        private fun createButtonViewHolder(parent: ViewGroup): ButtonViewHolder {
            val buttonEntryUi = ButtonEntryUi(this@ButtonsCustomizerActivity, theme, "", 0)
            buttonEntryUi.root.tag = buttonEntryUi
            return ButtonViewHolder(buttonEntryUi)
        }

        private fun createAddButtonViewHolder(parent: ViewGroup): AddButtonViewHolder {
            val buttonEntryUi = ButtonEntryUi(this@ButtonsCustomizerActivity, theme, "", 0)
            return AddButtonViewHolder(buttonEntryUi)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            // Reset any drag visual feedback that may have been applied
            holder.itemView.alpha = 1.0f
            holder.itemView.translationZ = 0f
            holder.itemView.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            
            val item = items[position]
            when (holder) {
                is SectionHeaderViewHolder -> holder.title.setText(when ((item as ListItem.SectionHeader).section) {
                    Section.SystemBar -> R.string.system_bar_section
                    Section.KawaiiBar -> R.string.kawaii_bar_section
                    Section.StatusArea -> R.string.status_area_section
                    Section.AddButtons -> R.string.available_buttons_section
                })
                is AddPlaceholderViewHolder -> {
                    val isKawaiiBar = item is ListItem.AddButtonPlaceholder
                    // Use empty label, "+" as circle text
                    holder.ui.setButton("", 0, "+")
                    holder.ui.root.contentDescription = getString(R.string.toolbar_add_to,
                        getString(if (isKawaiiBar) R.string.kawaii_bar_section else R.string.status_area_section))
                    holder.ui.root.setOnClickListener {
                        // Same reasoning as the ButtonViewHolder click handler: resolve the
                        // insertion index now, because a drag may have moved this row since
                        // it was bound.
                        val insertAt = holder.bindingAdapterPosition
                            .takeIf { it != RecyclerView.NO_POSITION }
                            ?: return@setOnClickListener
                        // Show add button dialog
                        val currentIds = configuredIds()
                        val availableDefs = availableButtons.filter { button ->
                            button.id == TextProcessingAction.id || button.id !in currentIds
                        }
                        
                        // Show a popup menu with available buttons
                        val popup = android.widget.PopupMenu(this@ButtonsCustomizerActivity, holder.ui.root)
                        availableDefs.forEachIndexed { index, buttonDef ->
                            popup.menu.add(Menu.NONE, index, index, getString(buttonDef.labelRes))
                        }
                        val customLabel = getString(R.string.edit_button_new_custom)
                        val customItemId = availableDefs.size
                        popup.menu.add(Menu.NONE, customItemId, customItemId, customLabel)
                        popup.setOnMenuItemClickListener { menuItem ->
                            val targetSection = if (isKawaiiBar) Section.KawaiiBar else Section.StatusArea
                            if (menuItem.itemId == customItemId) {
                                val customId = nextId("custom")
                                val newButton = ConfigurableButton(
                                    id = customId,
                                    text = null,
                                    macroSteps = listOf(MacroStep.Text(""))
                                )
                                insertButton(insertAt, targetSection, newButton)
                                // Open editor immediately so user can configure
                                recyclerView.post {
                                    val editAt = items.indexOfFirst {
                                        it is ListItem.ButtonItem && it.button.id == customId
                                    }
                                    if (editAt >= 0) openButtonEditor(newButton, editAt, targetSection)
                                }
                            } else {
                                val buttonDef = availableDefs.getOrNull(menuItem.itemId)
                                if (buttonDef != null) {
                                    if (buttonDef.id == "js_tools") {
                                        selectJsApp { selected ->
                                            insertButton(insertAt, targetSection, selected)
                                        }
                                    } else if (buttonDef.id == TextProcessingAction.id) {
                                        selectTextProcessing { selected ->
                                            insertButton(insertAt, targetSection, selected)
                                        }
                                    } else {
                                        insertButton(insertAt, targetSection, ConfigurableButton(buttonDef.id))
                                    }
                                }
                            }
                            true
                        }
                        popup.show()
                    }
                }
                is ButtonViewHolder -> {
                    val buttonItem = item as ListItem.ButtonItem
                    val b = buttonItem.button.cover
                    val buttonDef = availableButtons.find { it.id == b.id }
                    val label = when {
                        buttonItem.button.isFolder -> getString(R.string.toolbar_folder_count,
                            displayName(buttonItem.button), buttonItem.button.members.size)
                        buttonItem.section == Section.SystemBar -> displayName(b)
                        else -> b.label ?: buttonDef?.let { getString(it.labelRes) } ?: b.id
                    }
                    val displayIconRes = when {
                        !b.text.isNullOrEmpty() -> 0
                        b.icon != null && b.icon.startsWith("file:") -> 0
                        b.icon != null -> {
                            val resId = resources.getIdentifier(b.icon, "drawable", packageName)
                            if (resId != 0) resId else (buttonDef?.iconRes ?: ButtonAction.fromId(b.id)?.defaultIcon ?: when (b.id) {
                                "toolbar_toggle" -> R.drawable.ic_baseline_more_horiz_24
                                "hide_keyboard" -> R.drawable.ic_baseline_arrow_drop_down_24
                                else -> 0
                            })
                        }
                        else -> (buttonDef?.iconRes ?: ButtonAction.fromId(b.id)?.defaultIcon ?: when (b.id) {
                            "toolbar_toggle" -> R.drawable.ic_baseline_more_horiz_24
                            "hide_keyboard" -> R.drawable.ic_baseline_arrow_drop_down_24
                            else -> 0
                        })
                    }
                    val drawable = if (b.icon != null && b.icon.startsWith("file:")) {
                        ButtonIconFile.loadDrawable(b.icon)
                    } else null
                    val tintCustomDrawable = ButtonIconFile.shouldTintIcon(b.icon)
                    val previewText = when {
                        !b.text.isNullOrEmpty() -> b.text
                        b.icon != null && b.icon.startsWith("file:") && drawable == null ->
                            b.icon.removePrefix("file:").substringAfterLast('/').substringBeforeLast('.').take(6)
                        else -> null
                    }

                    holder.ui.setButton(label, displayIconRes, previewText, drawable, tintCustomDrawable)
                    holder.ui.root.setOnClickListener {
                        // A drop can change the adapter position between binding and clicking.
                        val livePosition = holder.bindingAdapterPosition
                        if (livePosition == RecyclerView.NO_POSITION) return@setOnClickListener
                        val liveItem = items.getOrNull(livePosition) as? ListItem.ButtonItem
                            ?: return@setOnClickListener
                        openActions(liveItem, livePosition)
                    }
                    holder.ui.root.setOnLongClickListener { view ->
                        val current = items.getOrNull(holder.bindingAdapterPosition) as? ListItem.ButtonItem
                        current != null && drag.start(view, current)
                    }
                }
                is AddButtonViewHolder -> {
                    val addItem = item as ListItem.AddButtonItem
                    holder.ui.setButton(getString(addItem.buttonDef.labelRes), addItem.buttonDef.iconRes)
                    holder.ui.root.setOnClickListener {
                        openAddButtonDialog(addItem.buttonDef)
                    }
                }
            }
        }

        override fun getItemCount(): Int = items.size
    }

    private class SectionHeaderViewHolder(val title: TextView) : RecyclerView.ViewHolder(title)
    private class AddPlaceholderViewHolder(val ui: ButtonEntryUi) : RecyclerView.ViewHolder(ui.root)
    private class ButtonViewHolder(val ui: ButtonEntryUi) : RecyclerView.ViewHolder(ui.root)
    private class AddButtonViewHolder(val ui: ButtonEntryUi) : RecyclerView.ViewHolder(ui.root)
}

/**
 * UI for a button entry in the buttons customizer, similar to StatusAreaEntryUi.
 */
class ButtonEntryUi(
    override val ctx: android.content.Context,
    private val theme: Theme,
    private var label: String,
    private var iconRes: Int,
    private var circleText: String? = null,
    private var customDrawable: android.graphics.drawable.Drawable? = null,
    private var tintCustomDrawable: Boolean = true
) : Ui {

    private val bkgDrawable = ShapeDrawable(OvalShape())

    val bkg = frameLayout {
        background = bkgDrawable
        layoutParams = android.view.ViewGroup.LayoutParams(ctx.dp(48), ctx.dp(48))
    }

    val icon = imageView {
        scaleType = ImageView.ScaleType.CENTER_INSIDE
    }

    val textIcon = view(::AutoScaleTextView) {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 20f)
        gravity = android.view.Gravity.CENTER
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            typeface = Typeface.create(typeface, 600, false)
        } else {
            setTypeface(typeface, Typeface.BOLD)
        }
    }

    val labelView = textView {
        textSize = 12f
        gravity = gravityCenter
        setTextColor(ctx.settingsColor(android.R.attr.textColorPrimary))
        text = label
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
        visibility = if (label.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
    }

    override val root: android.view.View = run {
        val content = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            layoutParams = android.view.ViewGroup.LayoutParams(matchParent, matchParent)

            addView(bkg)
            addView(labelView, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = ctx.dp(6)
            })
        }

        android.widget.FrameLayout(ctx).apply {
            addView(content, android.view.ViewGroup.LayoutParams(matchParent, matchParent))
            layoutParams = android.view.ViewGroup.LayoutParams(ctx.dp(80), ctx.dp(96))
        }
    }

    init {
        updateColors()
        updateIcon()
    }

    fun setButton(
        newLabel: String,
        newIconRes: Int,
        newCircleText: String? = null,
        newDrawable: android.graphics.drawable.Drawable? = null,
        shouldTintCustomDrawable: Boolean = true
    ) {
        label = newLabel
        iconRes = newIconRes
        circleText = newCircleText
        customDrawable = newDrawable
        tintCustomDrawable = shouldTintCustomDrawable
        labelView.text = label
        labelView.visibility = if (label.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
        updateColors()
        updateIcon()
    }

    private fun updateColors() {
        // Use system theme colors for better visibility in light/dark mode
        val contentColor = ctx.settingsColor(com.google.android.material.R.attr.colorOnPrimaryContainer)
        val bgColor = ctx.settingsColor(com.google.android.material.R.attr.colorPrimaryContainer)

        bkgDrawable.paint.color = bgColor
        labelView.setTextColor(contentColor)
        textIcon.setTextColor(contentColor)
    }

    private fun updateIcon() {
        bkg.removeAllViews()
        val contentColor = ctx.settingsColor(com.google.android.material.R.attr.colorOnPrimaryContainer)

        if (customDrawable != null) {
            icon.visibility = android.view.View.VISIBLE
            textIcon.visibility = android.view.View.GONE
            icon.setImageDrawable(customDrawable?.mutate())
            if (tintCustomDrawable) {
                icon.imageDrawable?.setTint(contentColor)
            } else {
                icon.imageDrawable?.setTintList(null)
            }
            bkg.addView(icon, android.widget.FrameLayout.LayoutParams(ctx.dp(32), ctx.dp(32)).apply {
                gravity = android.view.Gravity.CENTER
            })
        } else if (iconRes != 0) {
            icon.visibility = android.view.View.VISIBLE
            textIcon.visibility = android.view.View.GONE
            icon.setImageDrawable(ctx.getDrawable(iconRes))
            // Apply tint to icon (similar to StatusAreaEntryUi)
            icon.imageDrawable?.setTint(contentColor)
            bkg.addView(icon, android.widget.FrameLayout.LayoutParams(ctx.dp(32), ctx.dp(32)).apply {
                gravity = android.view.Gravity.CENTER
            })
        } else {
            icon.visibility = android.view.View.GONE
            textIcon.visibility = android.view.View.VISIBLE
            // Use circleText if provided, otherwise use first character of label
            textIcon.text = circleText ?: label.firstOrNull()?.toString() ?: ""
            textIcon.setTextColor(contentColor)
            bkg.addView(textIcon, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT).apply {
                gravity = android.view.Gravity.CENTER
            })
        }
    }
}

private const val MENU_SAVE_ID = 3001

private const val TAG = "ButtonsCustomizer"

/** Bundle key for the unsaved draft config (see onSaveInstanceState). */
private const val STATE_DRAFT_CONFIG = "draft_buttons_config"
private const val STATE_PENDING_MACRO_BUTTON_ID = "pending_macro_button_id"
private const val STATE_PENDING_ICON_BUTTON_ID = "pending_icon_button_id"
private const val STATE_PENDING_ICON_ASCII_BUTTON_ID = "pending_icon_ascii_button_id"

/** 语言切换按钮的 id：只有它的第二个状态（ASCII mode）有独立图标。 */
private const val LANGUAGE_SWITCH_ID = "language_switch"
