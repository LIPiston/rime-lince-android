/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import com.google.android.material.appbar.MaterialToolbar as Toolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.input.bar.ui.idle.bindFolderMemberIcon
import org.fcitx.fcitx5.android.input.popup.PopupProfiles
import org.fcitx.fcitx5.android.input.popup.PopupButtonCatalog
import org.fcitx.fcitx5.android.input.popup.PopupComponent
import org.fcitx.fcitx5.android.input.popup.candidate
import org.fcitx.fcitx5.android.utils.FileUtil
import org.fcitx.fcitx5.android.input.config.ConfigProviders
import org.fcitx.fcitx5.android.input.config.ConfigProvider
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorUi
import org.fcitx.fcitx5.android.ui.main.settings.behavior.share.JsonFileQrShareManager
import org.fcitx.fcitx5.android.ui.main.settings.behavior.share.LayoutQrTransferCodec
import org.fcitx.fcitx5.android.ui.main.settings.behavior.share.QrChunkCollector
import org.fcitx.fcitx5.android.ui.main.settings.behavior.share.QrScanOptions
import org.fcitx.fcitx5.android.ui.main.settings.behavior.utils.LayoutJsonUtils
import splitties.dimensions.dp
import org.fcitx.fcitx5.android.utils.settingsColor
import splitties.views.backgroundColor
import splitties.views.dsl.core.matchParent
import splitties.views.dsl.core.wrapContent
import kotlinx.serialization.json.*
import java.io.File

class PopupEditorActivity : SettingsUiActivity() {

    private val toolbar by lazy {
        Toolbar(this).apply {
            backgroundColor = settingsColor(com.google.android.material.R.attr.colorSurfaceContainer)
            elevation = 0f
        }
    }

    private val recyclerView by lazy {
        RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@PopupEditorActivity)
            clipToPadding = false
            setPadding(0, 0, 0, dp(12))
        }
    }

    private val addRowButton by lazy {
        EditorUi.button(this, R.string.add, tonal = true) { openEditor(null) }.apply {
            contentDescription = getString(R.string.popup_editor_add_mapping)
            setIconResource(R.drawable.ic_baseline_plus_24)
        }
    }

    private val emptyState by lazy {
        TextView(this).apply {
            textSize = 14f
            setTextColor(settingsColor(android.R.attr.textColorSecondary))
            setPadding(dp(12), dp(20), dp(12), dp(12))
            gravity = Gravity.CENTER
        }
    }

    private val profileButton by lazy { scopeButton(profile = true) }
    private val schemaButton by lazy { scopeButton(profile = false) }
    private val normalId = View.generateViewId()
    private val shiftedId = View.generateViewId()
    private val stateButtons by lazy {
        MaterialButtonToggleGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            for ((buttonId, label) in listOf(normalId to R.string.popup_normal, shiftedId to R.string.popup_shifted)) {
                addView(outlinedButton().apply {
                    id = buttonId
                    setText(label)
                }, LinearLayout.LayoutParams(0, wrapContent, 1f))
            }
            addOnButtonCheckedListener { _, id, checked ->
                val next = id == shiftedId
                if (checked && next != shifted) {
                    profiles = PopupProfiles(document())
                    shifted = next
                    loadState()
                }
            }
        }
    }

    private val searchInput by lazy {
        TextInputEditText(this).apply {
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            doAfterTextChanged { updateEntries() }
            setOnEditorActionListener { _, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
                getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
                clearFocus()
                true
            }
        }
    }

    private val mainContainer by lazy {
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(dp(16), dp(4), dp(16), 0)
            addView(LinearLayout(context).apply {
                addView(profileButton, LinearLayout.LayoutParams(0, wrapContent, 1f).apply { marginEnd = dp(8) })
                addView(schemaButton, LinearLayout.LayoutParams(0, wrapContent, 1f))
            })
            addView(stateButtons)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(8))
                addView(textInput(searchInput, R.string.popup_editor_search).apply {
                    endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
                }, LinearLayout.LayoutParams(0, wrapContent, 1f).apply { marginEnd = dp(8) })
                addView(addRowButton)
            })
            addView(emptyState)
            addView(recyclerView, LinearLayout.LayoutParams(matchParent, 0, 1f))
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
                mainContainer,
                LinearLayout.LayoutParams(matchParent, 0).apply { weight = 1f }
            )
        }
    }

    private val provider: ConfigProvider = ConfigProviders.provider

    private val popupFile: File? by lazy { provider.popupPresetFile() }

    private val entries = linkedMapOf<String, MutableList<JsonElement>>()
    private lateinit var original: JsonObject
    private lateinit var profiles: PopupProfiles
    private val catalog = PopupButtonCatalog()
    private var schema = "default"
    private var shifted = false
    private val picker by lazy { PopupCandidatePicker(this) }

    @kotlinx.serialization.Serializable
    private data class Draft(val file: String?, val baseline: JsonObject, val entries: JsonObject,
                             val schema: String = "default", val shifted: Boolean = false)
    private val draftState by lazy { org.fcitx.fcitx5.android.ui.main.settings.behavior.data.EditorDraftState(this, "popup") }
    private var saveMenuItem: MenuItem? = null
    private var exportMenuItem: MenuItem? = null
    private var savingEntries: JsonObject? = null
    private var adapter: PopupAdapter? = null
    private val qrChunkCollector = QrChunkCollector()

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        importFromQrLongImage(uri)
    }

    private val cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            cameraScanLauncher.launch(QrScanOptions.forPrompt(getString(R.string.text_keyboard_layout_qr_scan_prompt)))
        } else {
            showToast(getString(R.string.text_keyboard_layout_qr_camera_permission_denied))
        }
    }

    private val cameraScanLauncher = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { result ->
        val content = result?.contents ?: return@registerForActivityResult
        addImportedChunkFromText(content)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(ui)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.setTitle(R.string.edit_popup_preset)

        // Keep drafts when the user closes the editor with the system back gesture.
        onBackPressedDispatcher.addCallback(this) { attemptExit() }

        picker.register()
        profiles = PopupProfiles.load()
        original = profiles.document
        draftState.read(savedInstanceState)?.let { payload ->
            runCatching { kotlinx.serialization.json.Json.decodeFromString<Draft>(payload) }.onSuccess { draft ->
                if (draft.file == popupFile?.canonicalPath) {
                    profiles = PopupProfiles.validate(draft.entries)
                    original = draft.baseline
                    schema = draft.schema
                    shifted = draft.shifted
                }
            }.onFailure { android.util.Log.w("PopupEditor", "Unable to restore editor draft") }
        }
        loadState()
        setupRecyclerView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        runCatching {
            draftState.save(outState, kotlinx.serialization.json.Json.encodeToString(
                Draft(popupFile?.canonicalPath, original, document(), schema, shifted)))
        }.onFailure { draftState.retain(outState) }
    }

    override fun onDestroy() {
        if (isFinishing) draftState.delete()
        super.onDestroy()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        saveMenuItem = menu.add(Menu.NONE, MENU_SAVE_ID, Menu.NONE, "${getString(R.string.save)}")
        saveMenuItem?.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_WITH_TEXT)
        exportMenuItem = menu.add(Menu.NONE, MENU_QR_EXPORT_ID, Menu.NONE, getString(R.string.text_keyboard_layout_qr_export))
        exportMenuItem?.setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(Menu.NONE, MENU_QR_IMPORT_SCAN_ID, Menu.NONE, getString(R.string.text_keyboard_layout_qr_import_scan))
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(Menu.NONE, MENU_QR_IMPORT_IMAGE_ID, Menu.NONE, getString(R.string.text_keyboard_layout_qr_import_image))
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        updateSaveButtonState()
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        android.R.id.home -> {
            attemptExit()
            true
        }
        MENU_SAVE_ID, MENU_QR_EXPORT_ID -> {
            savePopupPreset(export = item.itemId == MENU_QR_EXPORT_ID)
            true
        }
        MENU_QR_IMPORT_SCAN_ID -> {
            startCameraScanImport()
            true
        }
        MENU_QR_IMPORT_IMAGE_ID -> {
            pickImageLauncher.launch("image/*")
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun loadState() {
        entries.clear()
        profiles.entries(schema, shifted).toSortedMap().forEach { (key, values) -> entries[key] = values.toMutableList() }
        profileButton.text = getString(R.string.popup_editor_profile_value, scopeName(profiles.selected))
        schemaButton.text = getString(R.string.popup_editor_schema_value, scopeName(schema))
        stateButtons.check(if (shifted) shiftedId else normalId)
        searchInput.setText("")
        updateEntries()
        recyclerView.scrollToPosition(0)
        updateSaveButtonState()
    }

    private fun outlinedButton() = MaterialButton(this, null,
        com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        minWidth = 0
        minHeight = dp(48)
        isAllCaps = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun scopeButton(profile: Boolean) = outlinedButton().apply {
        setIconResource(R.drawable.ic_baseline_expand_more_24)
        iconGravity = MaterialButton.ICON_GRAVITY_END
        iconSize = dp(18)
        setPadding(dp(10), 0, dp(8), 0)
        setOnClickListener {
            profiles = PopupProfiles(document())
            chooseName(profile)
        }
    }

    private fun scopeName(name: String) = if (name == "default") getString(R.string.popup_editor_scope_default) else name

    private fun textInput(input: TextInputEditText, label: Int) = TextInputLayout(this).apply {
        boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
        hint = getString(label)
        addView(input, LinearLayout.LayoutParams(matchParent, wrapContent))
    }

    private fun chooseName(profile: Boolean) {
        val title = if (profile) R.string.popup_profile else R.string.popup_schema
        val names = if (profile) profiles.profiles.keys.toList() else (listOf("default") + profiles.schemas.keys).distinct()
        val current = if (profile) profiles.selected else schema
        fun select(name: String) {
            if (profile) {
                val selected = profiles.profiles[name]?.jsonObject ?: profiles.active
                profiles = PopupProfiles(profiles.select(name, selected))
                schema = "default"
                shifted = false
            } else schema = name
            loadState()
        }
        val chooser = MaterialAlertDialogBuilder(this).setTitle(title)
            .setSingleChoiceItems(names.map(::scopeName).toTypedArray(), names.indexOf(current)) { dialog, index ->
                dialog.dismiss()
                select(names[index])
            }.setPositiveButton(if (profile) R.string.popup_duplicate else R.string.add) { _, _ ->
                val edit = TextInputEditText(this).apply { setSingleLine() }
                MaterialAlertDialogBuilder(this).setTitle(title).setView(edit)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val name = edit.text.toString().trim()
                        if (name in names) showToast(getString(R.string.popup_editor_key_exists, name))
                        else if (name.isNotEmpty()) select(name)
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
        if (profile && names.size > 1) {
            chooser.setNeutralButton(R.string.popup_delete_profile) { _, _ ->
                MaterialAlertDialogBuilder(this).setMessage(getString(R.string.popup_confirm_delete_profile, current))
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        profiles = PopupProfiles(profiles.removeSelected())
                        select(profiles.selected)
                    }.setNegativeButton(android.R.string.cancel, null).show()
            }
        }
        chooser.show()
    }

    private fun setupRecyclerView() {
        adapter = PopupAdapter()
        recyclerView.adapter = adapter
        updateEntries()
    }

    private fun updateEntries(revealKey: String? = null) {
        val list = adapter ?: return
        val query = searchInput.text.toString().trim()
        list.keys = entries.keys.filter { key ->
            query.isEmpty() || key.contains(query, ignoreCase = true) || entries.getValue(key).any { item ->
                caption(item).contains(query, ignoreCase = true)
            }
        }.sorted()
        if (revealKey != null && revealKey !in list.keys) {
            searchInput.setText("")
            recyclerView.scrollToPosition(list.keys.indexOf(revealKey))
            return
        }
        list.notifyDataSetChanged()
        revealKey?.let { recyclerView.scrollToPosition(list.keys.indexOf(it)) }
        emptyState.visibility = if (list.keys.isEmpty()) View.VISIBLE else View.GONE
        emptyState.setText(when {
            query.isNotEmpty() -> R.string.popup_editor_no_results
            shifted || schema != "default" -> R.string.popup_editor_empty_override
            else -> R.string.popup_editor_empty
        })
    }

    private fun caption(item: JsonElement) = profiles.candidate(item).caption(this, catalog)

    private fun openEditor(originalKey: String?) {
        getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(searchInput.windowToken, 0)
        searchInput.clearFocus()
        val values = entries[originalKey].orEmpty().toMutableList()
        val keyInput = TextInputEditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_DONE
            setText(originalKey.orEmpty())
            setSelection(length())
        }
        val keyField = textInput(keyInput, R.string.popup_editor_mapping_name).apply {
            if (originalKey == null) helperText = getString(R.string.popup_editor_key_input_hint)
        }
        keyInput.doAfterTextChanged { keyField.error = null }
        val hint = TextView(this).apply {
            textSize = 13f
            setTextColor(settingsColor(android.R.attr.textColorSecondary))
            setPadding(0, 0, 0, dp(4))
        }
        fun updateHint() {
            hint.setText(if (values.isEmpty()) R.string.popup_editor_no_candidates else R.string.popup_editor_candidate_instructions)
        }
        updateHint()
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@PopupEditorActivity)
            isNestedScrollingEnabled = false
        }
        val candidates = CandidateAdapter(values, ::updateHint)
        list.adapter = candidates
        candidates.attachDrag(list)
        val add = EditorUi.button(this, R.string.popup_editor_add_candidate_button, tonal = true) {
            picker.choose { item ->
                if (acceptCandidate(item)) {
                    values.add(item)
                    candidates.notifyItemInserted(values.lastIndex)
                    candidates.updateMoveButtons(list)
                    updateHint()
                    list.scrollToPosition(values.lastIndex)
                }
            }
        }.apply { setIconResource(R.drawable.ic_baseline_plus_24) }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(dp(16), dp(4), dp(16), dp(4))
            addView(keyField)
            addView(add)
            addView(hint)
            // Bound the scrolling list by the dialog after the input, add button and actions are measured.
            addView(list, LinearLayout.LayoutParams(matchParent, wrapContent))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (originalKey == null) R.string.popup_editor_add_mapping else R.string.popup_editor_edit_mapping)
            .setView(content)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val key = keyInput.text.toString().trim()
                if (key.isBlank()) {
                    keyField.error = getString(R.string.popup_editor_key_empty)
                    return@setOnClickListener
                }
                if (key != originalKey && key in entries) {
                    keyField.error = getString(R.string.popup_editor_key_exists, key)
                    return@setOnClickListener
                }
                if (originalKey != null && originalKey != key) entries.remove(originalKey)
                entries[key] = values.toMutableList()
                updateEntries(revealKey = key)
                updateSaveButtonState()
                dialog.dismiss()
            }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dialog.show()
    }

    private fun acceptCandidate(candidate: JsonElement): Boolean {
        if (runCatching { profiles.candidate(candidate) }.isSuccess) return true
        showToast(getString(R.string.popup_invalid_action))
        return false
    }

    private fun confirmDelete(key: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.delete)
            .setMessage(getString(R.string.popup_editor_delete_confirm, key))
            .setPositiveButton(R.string.delete) { _, _ ->
                entries.remove(key)
                updateEntries()
                updateSaveButtonState()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun savePopupPreset(export: Boolean) {
        if (savingEntries != null) return
        val file = popupFile ?: run {
            showToast(getString(R.string.cannot_resolve_popup_preset))
            return
        }
        // Editing can continue during IO. Only the snapshot that reaches disk becomes the baseline.
        val snapshot = document()
        val changed = snapshot != original
        savingEntries = snapshot
        updateSaveButtonState()
        lifecycleScope.launch {
            try {
                val written = withContext(Dispatchers.IO) {
                    if (!changed && file.isFile && file.length() > 0) return@withContext false
                    PopupProfiles.validate(snapshot)
                    FileUtil.writeAtomically(file, LayoutJsonUtils.formatJsonCompact(snapshot) + "\n")
                    true
                }
                if (written) {
                    original = snapshot
                    PopupComponent.invalidatePopupPresetCache()
                    ConfigProviders.ensureWatching()
                    showToast(getString(R.string.popup_preset_saved_at))
                }
                if (export) exportPopupAsQrLongImage(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast(getString(R.string.save_failed))
            } finally {
                savingEntries = null
                updateSaveButtonState()
            }
        }
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private suspend fun exportPopupAsQrLongImage(file: File) {
        try {
            val (longImage, _) = withContext(Dispatchers.Default) {
                JsonFileQrShareManager.encodeSavedJsonFileToLongImage(
                    file = file,
                    transferType = LayoutQrTransferCodec.TRANSFER_TYPE_POPUP,
                    typeLabel = getString(R.string.qr_payload_type_popup),
                    nameLabel = file.name
                )
            }
            val uri = JsonFileQrShareManager.saveLongImageToShareCache(this, longImage, "popup-preset-qr")
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(sendIntent, getString(R.string.text_keyboard_layout_qr_share_title)))
            showToast(getString(R.string.text_keyboard_layout_qr_exported))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            showToast(getString(R.string.text_keyboard_layout_qr_export_failed, e.localizedMessage.orEmpty()))
        }
    }

    private fun startCameraScanImport() {
        val granted = androidx.core.content.ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            cameraScanLauncher.launch(QrScanOptions.forPrompt(getString(R.string.text_keyboard_layout_qr_scan_prompt)))
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun importFromQrLongImage(uri: Uri) {
        lifecycleScope.launch {
            try {
                val chunks = withContext(Dispatchers.Default) {
                    JsonFileQrShareManager.decodeQrChunksFromImage(this@PopupEditorActivity, uri)
                }
                if (chunks.isEmpty()) {
                    showToast(getString(R.string.text_keyboard_layout_qr_import_no_chunk))
                    return@launch
                }
                val firstChunk = runCatching { LayoutQrTransferCodec.parseChunk(chunks.first()) }.getOrNull()
                val detectedType = firstChunk?.let { LayoutQrTransferCodec.detectTransferType(it.transferId) }
                if (detectedType != null && detectedType != LayoutQrTransferCodec.TRANSFER_TYPE_POPUP) {
                    showToast(
                        getString(
                            R.string.text_keyboard_layout_qr_type_mismatch,
                            getString(R.string.qr_payload_type_popup),
                            when (detectedType) {
                                LayoutQrTransferCodec.TRANSFER_TYPE_THEME -> getString(R.string.qr_payload_type_theme)
                                LayoutQrTransferCodec.TRANSFER_TYPE_LAYOUT -> getString(R.string.qr_payload_type_layout)
                                LayoutQrTransferCodec.TRANSFER_TYPE_POPUP -> getString(R.string.qr_payload_type_popup)
                                else -> getString(R.string.qr_payload_type_unknown)
                            }
                        )
                    )
                    return@launch
                }
                val json = JsonFileQrShareManager.decodeChunksToJson(chunks)
                applyImportedPopupJson(json)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showToast(getString(R.string.text_keyboard_layout_qr_import_failed, error.localizedMessage ?: ""))
            }
        }
    }

    private fun addImportedChunkFromText(raw: String) {
        val headerChunk = JsonFileQrShareManager.parseQrPayload(raw)
        val headerType = headerChunk?.let { LayoutQrTransferCodec.detectTransferType(it.transferId) }
        if (headerType != null && headerType != LayoutQrTransferCodec.TRANSFER_TYPE_POPUP) {
            showToast(
                getString(
                    R.string.text_keyboard_layout_qr_type_mismatch,
                    getString(R.string.qr_payload_type_popup),
                    when (headerType) {
                        LayoutQrTransferCodec.TRANSFER_TYPE_THEME -> getString(R.string.qr_payload_type_theme)
                        LayoutQrTransferCodec.TRANSFER_TYPE_LAYOUT -> getString(R.string.qr_payload_type_layout)
                        LayoutQrTransferCodec.TRANSFER_TYPE_POPUP -> getString(R.string.qr_payload_type_popup)
                        else -> getString(R.string.qr_payload_type_unknown)
                    }
                )
            )
            return
        }
        val progress = runCatching { qrChunkCollector.addAndMaybeAssemble(raw) }.getOrNull()
        if (progress == null) {
            showToast(getString(R.string.text_keyboard_layout_qr_invalid_payload))
            return
        }
        if (progress.duplicate) {
            showToast(getString(R.string.text_keyboard_layout_qr_duplicate_chunk))
        }
        showToast(getString(R.string.text_keyboard_layout_qr_scan_progress, progress.current, progress.total))
        progress.completedJson?.let {
            applyImportedPopupJson(it)
            return
        }
        cameraScanLauncher.launch(QrScanOptions.forPrompt(getString(R.string.text_keyboard_layout_qr_scan_prompt)))
    }

    private fun applyImportedPopupJson(json: String) {
        runCatching {
            PopupProfiles.validate(Json.parseToJsonElement(json).jsonObject).also { require(it.names.isNotEmpty()) }
        }.onSuccess { parsed ->
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.text_keyboard_layout_qr_import_confirm_title)
                .setMessage(getString(R.string.text_keyboard_layout_qr_import_confirm_message, parsed.names.size))
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    profiles = parsed
                    schema = "default"
                    shifted = false
                    loadState()
                    showToast(getString(R.string.text_keyboard_layout_qr_import_success))
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }.onFailure {
            val message = it.message.orEmpty()
            if (message.startsWith("type_mismatch:")) {
                val type = message.removePrefix("type_mismatch:").firstOrNull()
                showToast(
                    getString(
                        R.string.text_keyboard_layout_qr_type_mismatch,
                        getString(R.string.qr_payload_type_popup),
                        when (type) {
                            LayoutQrTransferCodec.TRANSFER_TYPE_THEME -> getString(R.string.qr_payload_type_theme)
                            LayoutQrTransferCodec.TRANSFER_TYPE_LAYOUT -> getString(R.string.qr_payload_type_layout)
                            LayoutQrTransferCodec.TRANSFER_TYPE_POPUP -> getString(R.string.qr_payload_type_popup)
                            else -> getString(R.string.qr_payload_type_unknown)
                        }
                    )
                )
            } else {
                showToast(getString(R.string.text_keyboard_layout_qr_import_failed, it.localizedMessage ?: ""))
            }
        }
    }

    private fun document() = profiles.replace(schema, shifted, entries)

    private fun hasChanges(): Boolean {
        val pending = savingEntries
        return (pending != null && pending != original) || document() != original
    }

    private fun updateSaveButtonState() {
        saveMenuItem?.isEnabled = savingEntries == null && hasChanges()
        exportMenuItem?.isEnabled = savingEntries == null
    }

    private fun attemptExit() {
        if (!hasChanges()) {
            finish()
        } else {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.popup_editor_unsaved)
                .setPositiveButton(R.string.text_keyboard_layout_discard_changes_positive) { _, _ -> finish() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private inner class PopupAdapter : RecyclerView.Adapter<PopupAdapter.ViewHolder>() {
        var keys: List<String> = emptyList()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val labels = LinearLayout(this@PopupEditorActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            val heading = TextView(this@PopupEditorActivity).apply {
                textSize = 16f
                setTypeface(null, android.graphics.Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val preview = TextView(this@PopupEditorActivity).apply {
                textSize = 14f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(settingsColor(android.R.attr.textColorSecondary))
            }
            labels.addView(heading)
            labels.addView(preview)
            val delete = EditorUi.icon(this@PopupEditorActivity, R.drawable.ic_baseline_delete_24, R.string.delete) {}
            val row = LinearLayout(this@PopupEditorActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), 0, dp(4), 0)
                addView(labels, LinearLayout.LayoutParams(0, wrapContent, 1f))
                addView(delete)
            }
            val card = EditorUi.card(this@PopupEditorActivity, row).apply {
                layoutParams = RecyclerView.LayoutParams(matchParent, wrapContent).apply { bottomMargin = dp(8) }
            }
            return ViewHolder(card, heading, preview, delete)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val key = keys[position]
            val values = entries.getValue(key)
            holder.heading.text = key
            holder.preview.text = if (values.isEmpty()) getString(R.string.popup_editor_disabled) else {
                val captions = values.take(MAX_PREVIEW_CANDIDATES).joinToString(" · ") { caption(it) }
                val remaining = values.size - MAX_PREVIEW_CANDIDATES
                if (remaining > 0) getString(R.string.popup_editor_more_candidates, captions, remaining) else captions
            }
            holder.delete.contentDescription = getString(R.string.popup_editor_remove_mapping, key)
        }

        override fun getItemCount() = keys.size

        inner class ViewHolder(view: View, val heading: TextView, val preview: TextView, val delete: View) :
            RecyclerView.ViewHolder(view) {
            init {
                view.setOnClickListener { keys.getOrNull(bindingAdapterPosition)?.let(::openEditor) }
                delete.setOnClickListener { keys.getOrNull(bindingAdapterPosition)?.let(::confirmDelete) }
            }
        }
    }

    private inner class CandidateAdapter(
        private val values: MutableList<JsonElement>,
        private val updateHint: () -> Unit
    ) : RecyclerView.Adapter<CandidateAdapter.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder()

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val candidate = profiles.candidate(values[position])
            val label = candidate.caption(this@PopupEditorActivity, catalog)
            val config = candidate.button(catalog)
            holder.icon.visibility = if (config == null) View.GONE else View.VISIBLE
            if (config != null) holder.icon.bindFolderMemberIcon(config)
            holder.label.text = label
            holder.up.contentDescription = getString(R.string.popup_editor_move_up, label)
            holder.down.contentDescription = getString(R.string.popup_editor_move_down, label)
            holder.delete.contentDescription = getString(R.string.popup_editor_remove_candidate, label)
            holder.updateMoveButtons(position)
        }

        override fun getItemCount() = values.size

        fun attachDrag(list: RecyclerView) {
            ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
                ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
            ) {
                override fun chooseDropTarget(
                    selected: RecyclerView.ViewHolder,
                    dropTargets: MutableList<RecyclerView.ViewHolder>,
                    curX: Int,
                    curY: Int
                ): RecyclerView.ViewHolder? {
                    // A centre-to-centre drag should also swap rows of different heights.
                    val center = curY + selected.itemView.height / 2
                    return dropTargets.firstOrNull { center in it.itemView.top until it.itemView.bottom }
                }

                override fun onMove(recyclerView: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean =
                    move(from.bindingAdapterPosition, to.bindingAdapterPosition)

                override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

                override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                    super.clearView(recyclerView, viewHolder)
                    updateMoveButtons(recyclerView)
                }
            }).attachToRecyclerView(list)
        }

        private fun move(from: Int, to: Int): Boolean {
            if (from !in values.indices || to !in values.indices || from == to) return false
            values.add(to, values.removeAt(from))
            notifyItemMoved(from, to)
            return true
        }

        fun updateMoveButtons(list: RecyclerView) {
            list.post {
                for (index in 0 until list.childCount) {
                    val holder = list.getChildViewHolder(list.getChildAt(index)) as ViewHolder
                    holder.updateMoveButtons(holder.bindingAdapterPosition)
                }
            }
        }

        inner class ViewHolder : RecyclerView.ViewHolder(LinearLayout(this@PopupEditorActivity)) {
            private val row = itemView as LinearLayout
            val icon = row.context.toolbarIconPreview(32)
            val label = TextView(row.context).apply {
                textSize = 15f
                minHeight = dp(48)
                setPadding(dp(8), dp(6), dp(6), dp(6))
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                EditorUi.tile(this, emphasized = false)
                setOnClickListener {
                    val index = bindingAdapterPosition
                    val current = values.getOrNull(index) ?: return@setOnClickListener
                    picker.edit(current) { item ->
                        if (acceptCandidate(item)) {
                            values[index] = item
                            notifyItemChanged(index)
                        }
                    }
                }
            }
            val up = EditorUi.icon(row.context, R.drawable.ic_baseline_arrow_upward_24, R.string.toolbar_button_previous) { shift(-1) }
            val down = EditorUi.icon(row.context, R.drawable.ic_baseline_arrow_downward_24, R.string.toolbar_button_next) { shift(1) }
            val delete = EditorUi.icon(row.context, R.drawable.ic_baseline_delete_24, R.string.delete) {
                val index = bindingAdapterPosition
                val value = values.getOrNull(index) ?: return@icon
                MaterialAlertDialogBuilder(row.context)
                    .setMessage(getString(R.string.popup_editor_delete_candidate_confirm, caption(value)))
                    .setPositiveButton(R.string.delete) { _, _ ->
                        values.removeAt(index)
                        notifyItemRemoved(index)
                        updateHint()
                        (row.parent as? RecyclerView)?.let(this@CandidateAdapter::updateMoveButtons)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }

            init {
                row.gravity = Gravity.CENTER_VERTICAL
                row.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { bottomMargin = dp(4) }
                row.addView(icon)
                row.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                row.setOnClickListener { label.performClick() }
                row.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(up)
                row.addView(down)
                row.addView(delete)
            }

            private fun shift(offset: Int) {
                val index = bindingAdapterPosition
                if (move(index, index + offset)) (row.parent as? RecyclerView)?.let(this@CandidateAdapter::updateMoveButtons)
            }

            fun updateMoveButtons(position: Int) {
                up.isEnabled = position > 0
                down.isEnabled = position in 0 until values.lastIndex
            }
        }
    }

    companion object {
        private const val MAX_PREVIEW_CANDIDATES = 4
        private const val MENU_SAVE_ID = 2001
        private const val MENU_QR_EXPORT_ID = 2002
        private const val MENU_QR_IMPORT_SCAN_ID = 2003
        private const val MENU_QR_IMPORT_IMAGE_ID = 2004
    }
}
