package org.fcitx.fcitx5.android.clipboardsync.ui

import org.fcitx.fcitx5.android.ui.common.MaterialSpinner
import com.google.android.material.textfield.TextInputEditText
import android.Manifest
import android.content.pm.PackageManager
import android.content.SharedPreferences
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.fcitx.fcitx5.android.clipboardsync.MainService
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.clipboardsync.SyncServerPreferences
import org.fcitx.fcitx5.android.clipboardsync.SyncFilterPrefs
import org.fcitx.fcitx5.android.clipboardsync.network.SyncClient
import org.fcitx.fcitx5.android.clipboardsync.service.QuickSyncTileService
import java.util.Locale

/** Namespace kept for the persisted SettingsFragment class name; the host is ClipboardSyncSettingsActivity. */
object SettingsActivity {
    class SettingsFragment : PaddingPreferenceFragment() {

        companion object {
            private const val DOWNLOAD_PATH_KEY = "download_path"
            private const val DOWNLOAD_PATH_URI_KEY = "download_path_uri"
            private const val QUICK_SYNC_KEY = "quick_sync"
            private const val QUICK_SYNC_UNREACHABLE_KEY = "quick_sync_unreachable"
            private const val SCREENSHOT_SYNC_KEY = "screenshot_sync"
            private const val SYNC_ACCOUNT_KEY = "sync_account"
        }

        private val openDocumentTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            uri?.let {
                val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                requireContext().contentResolver.takePersistableUriPermission(it, flags)

                val visiblePath = StoragePathUtils.visiblePathFromUriString(it.toString()) ?: it.toString()
                preferenceManager.sharedPreferences?.edit()
                    ?.putString(DOWNLOAD_PATH_KEY, visiblePath)
                    ?.putString(DOWNLOAD_PATH_URI_KEY, it.toString())
                    ?.apply()
                updateDownloadPathSummary()
            }
        }

        private var testPushDialog: AlertDialog? = null

        /**
         * The "connecting..." dialog of an in-flight test, so [onDestroyView] can dismiss it.
         *
         * It used to be a local that only the coroutine's Main block dismissed, so backing out
         * mid-request left it holding the destroyed Activity (see A4).
         */
        private var pendingProgressDialog: AlertDialog? = null
        private var testPushTextEdit: EditText? = null
        private var testPushSelectedFileView: TextView? = null
        private var testPushSelectedUri: Uri? = null
        private val quickSyncPreferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
            if (key != QUICK_SYNC_KEY && key != QUICK_SYNC_UNREACHABLE_KEY) {
                return@OnSharedPreferenceChangeListener
            }
            syncQuickSyncSwitchState(prefs)
            context?.let { QuickSyncTileService.requestTileRefresh(it) }
        }

        private val openTestPushDocument =
            registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri == null) return@registerForActivityResult
                runCatching {
                    requireContext().contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                testPushSelectedUri = uri
                updateTestPushSelectedFileSummary()
            }

        private val screenshotPermissionLauncher =
            registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                val prefs = preferenceManager.sharedPreferences ?: return@registerForActivityResult
                if (granted) {
                    prefs.edit().putBoolean(SCREENSHOT_SYNC_KEY, true).apply()
                    findPreference<SwitchPreferenceCompat>(SCREENSHOT_SYNC_KEY)?.isChecked = true
                    MainService.startSyncService(requireContext(), "screenshot-sync-enabled")
                } else {
                    prefs.edit().putBoolean(SCREENSHOT_SYNC_KEY, false).apply()
                    findPreference<SwitchPreferenceCompat>(SCREENSHOT_SYNC_KEY)?.isChecked = false
                    Toast.makeText(
                        requireContext(),
                        R.string.screenshot_sync_permission_denied,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

        private val settingActionKeys = listOf(
            SyncServerPreferences.ADDRESS,
            SYNC_ACCOUNT_KEY,
            "sync_interval",
            SyncFilterPrefs.PREF_FILTER_ENTRY,
            DOWNLOAD_PATH_KEY,
            "test_connection",
            "test_push"
        )

        override fun onDestroyView() {
            // A long test can outlive this view; dismiss so the dialog does not keep the
            // destroyed Activity alive (see A4).
            pendingProgressDialog?.dismiss()
            pendingProgressDialog = null
            testPushDialog?.dismiss()
            testPushDialog = null
            super.onDestroyView()
        }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            val prefs = preferenceManager.sharedPreferences ?: return
            org.fcitx.fcitx5.android.clipboardsync.SyncServerPreferences.migrate(prefs)
            migrateSyncIntervalPreferenceType(prefs)
            setPreferencesFromResource(R.xml.preferences_local, rootKey)
            removeIconStartIndent(preferenceScreen)
            SyncFilterPrefs.ensureDefaults(prefs)
            updateCredentialSummary()
            findPreference<Preference>(QUICK_SYNC_KEY)?.setOnPreferenceChangeListener { _, newValue ->
                if (newValue == true) {
                    MainService.startSyncService(
                        requireContext(),
                        "settings-enable",
                        forceEnableSync = true
                    )
                } else if (newValue == false) {
                    preferenceManager.sharedPreferences?.edit()
                        ?.putBoolean(QUICK_SYNC_UNREACHABLE_KEY, false)
                        ?.apply()
                    MainService.stopSyncService(requireContext())
                }
                true
            }

            val serverProfilePref = findPreference<Preference>(SyncServerPreferences.ADDRESS)
            updateServerAddressSummary(serverProfilePref)
            serverProfilePref?.setOnPreferenceClickListener {
                showServerAddressDialog()
                true
            }
            findPreference<Preference>(SYNC_ACCOUNT_KEY)?.setOnPreferenceClickListener {
                showSyncAccountDialog()
                true
            }

            val downloadPref = findPreference<Preference>(DOWNLOAD_PATH_KEY)
            updateDownloadPathSummary()
            downloadPref?.setOnPreferenceClickListener {
                showStorageLocationDialog()
                true
            }

            val syncFilterPref = findPreference<Preference>(SyncFilterPrefs.PREF_FILTER_ENTRY)
            updateSyncFilterSummary(syncFilterPref)
            syncFilterPref?.setOnPreferenceClickListener {
                openPreferenceFragment(SyncFilterSettingsFragment())
                true
            }

            findPreference<SwitchPreferenceCompat>(SCREENSHOT_SYNC_KEY)?.setOnPreferenceChangeListener { _, newValue ->
                if (newValue == true && !hasScreenshotImagePermission()) {
                    screenshotPermissionLauncher.launch(screenshotImagePermission())
                    false
                } else {
                    if (newValue == true) {
                        MainService.startSyncService(requireContext(), "screenshot-sync-enabled")
                    }
                    true
                }
            }

            findPreference<Preference>("test_connection")?.setOnPreferenceClickListener {
                testConnection()
                true
            }
            findPreference<Preference>("test_push")?.setOnPreferenceClickListener {
                showTestPushDialog()
                true
            }
            updateActionPreferencesEnabled(isQuickSyncEnabled(prefs))
        }

        private fun migrateSyncIntervalPreferenceType(prefs: SharedPreferences) {
            val legacyValue = runCatching { prefs.getString("sync_interval", null) }.getOrNull()
                ?.toIntOrNull()
                ?.coerceIn(1, 60)
                ?: return
            prefs.edit().putInt("sync_interval", legacyValue).apply()
        }

        override fun onResume() {
            super.onResume()
            requireActivity().title = getString(R.string.settings_title)
            (activity as? AppCompatActivity)?.supportActionBar?.setTitle(R.string.settings_title)
            updateSyncFilterSummary(findPreference(SyncFilterPrefs.PREF_FILTER_ENTRY))
            val prefs = preferenceManager.sharedPreferences
            syncQuickSyncSwitchState(prefs)
            QuickSyncTileService.requestTileRefresh(requireContext())
        }

        override fun onStart() {
            super.onStart()
            val prefs = preferenceManager.sharedPreferences ?: return
            prefs.registerOnSharedPreferenceChangeListener(quickSyncPreferenceListener)
            syncQuickSyncSwitchState(prefs)
        }

        override fun onStop() {
            preferenceManager.sharedPreferences
                ?.unregisterOnSharedPreferenceChangeListener(quickSyncPreferenceListener)
            super.onStop()
        }

        private fun syncQuickSyncSwitchState(prefs: SharedPreferences?) {
            val sharedPrefs = prefs ?: return
            val enabled = isQuickSyncEnabled(sharedPrefs)
            val unreachable = isQuickSyncUnreachable(sharedPrefs)
            val preference = findPreference<SwitchPreferenceCompat>(QUICK_SYNC_KEY) ?: return
            if (preference.isChecked != enabled) {
                preference.isChecked = enabled
            }
            preference.summary = if (enabled && unreachable) {
                getString(R.string.local_quick_sync_summary_unreachable)
            } else {
                getString(R.string.local_quick_sync_summary)
            }
            updateActionPreferencesEnabled(enabled)
        }

        private fun isQuickSyncEnabled(prefs: SharedPreferences?): Boolean {
            return prefs?.getBoolean(QUICK_SYNC_KEY, false) == true
        }

        private fun isQuickSyncUnreachable(prefs: SharedPreferences?): Boolean {
            return prefs?.getBoolean(QUICK_SYNC_UNREACHABLE_KEY, false) == true
        }

        private fun updateActionPreferencesEnabled(enabled: Boolean) {
            settingActionKeys.forEach { key ->
                findPreference<Preference>(key)?.isEnabled = enabled
            }
            findPreference<Preference>(SCREENSHOT_SYNC_KEY)?.isEnabled = enabled
        }

        private fun screenshotImagePermission(): String {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_IMAGES
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
        }

        private fun hasScreenshotImagePermission(): Boolean {
            return Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                ContextCompat.checkSelfPermission(
                    requireContext(),
                    screenshotImagePermission()
                ) == PackageManager.PERMISSION_GRANTED
        }

        private fun showServerAddressDialog() {
            val prefs = preferenceManager.sharedPreferences ?: return
            val view = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_sync_server, null)
            val addressEdit = view.findViewById<EditText>(R.id.server_address_edit)
            addressEdit.setText(SyncServerPreferences.address(prefs))
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.server_address_field_title)
                .setView(view)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val address = addressEdit.text?.toString()?.trim().orEmpty()
                    prefs.edit().putString(SyncServerPreferences.ADDRESS, address)
                        .putString(SyncServerPreferences.SYNC_ADDRESS, address).apply()
                    updateServerAddressSummary(findPreference(SyncServerPreferences.ADDRESS))
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        private fun updateServerAddressSummary(preference: Preference?) {
            val prefs = preferenceManager.sharedPreferences ?: return
            preference?.summary = SyncServerPreferences.address(prefs).ifBlank {
                getString(R.string.server_address_summary)
            }
        }

        private fun updateDownloadPathSummary() {
            val downloadPref = findPreference<Preference>(DOWNLOAD_PATH_KEY)
            val savedUri = preferenceManager.sharedPreferences?.getString(DOWNLOAD_PATH_KEY, null)
            downloadPref?.summary = savedUri ?: getString(R.string.storage_location_not_set)
        }

        private fun updateSyncFilterSummary(preference: Preference?) {
            val prefs = preferenceManager.sharedPreferences ?: return
            preference?.summary = SyncFilterPrefs.buildSummary(requireContext(), prefs)
        }

        private fun openPreferenceFragment(fragment: PreferenceFragmentCompat) {
            parentFragmentManager.beginTransaction()
                .setReorderingAllowed(true)
                .setCustomAnimations(
                    R.animator.settings_enter,
                    R.animator.settings_exit,
                    R.animator.settings_pop_enter,
                    R.animator.settings_pop_exit
                )
                .replace(R.id.settings_container, fragment)
                .addToBackStack(fragment.javaClass.name)
                .commit()
        }

        private fun showStorageLocationDialog() {
            val context = requireContext()
            val prefs = preferenceManager.sharedPreferences ?: return
            val view = LayoutInflater.from(context).inflate(R.layout.dialog_storage_location, null)
            val storagePathEdit = view.findViewById<EditText>(R.id.storage_path_edit)

            val previousDisplay = prefs.getString(DOWNLOAD_PATH_KEY, "").orEmpty()
            val previousUri = prefs.getString(DOWNLOAD_PATH_URI_KEY, null)
            storagePathEdit.setText(previousDisplay)

            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle(R.string.storage_location_title)
                .setView(view)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val input = storagePathEdit.text?.toString()?.trim().orEmpty()
                    val normalizedDisplay = StoragePathUtils.formatStoragePath(input).orEmpty()
                    val derivedUri = StoragePathUtils.derivePersistableUri(input, previousDisplay, previousUri)
                    prefs.edit()
                        .putString(DOWNLOAD_PATH_KEY, normalizedDisplay.ifBlank { input })
                        .putString(DOWNLOAD_PATH_URI_KEY, derivedUri)
                        .apply()
                    updateDownloadPathSummary()
                }
                .setNeutralButton(R.string.storage_location_pick, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create()

            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                    dialog.dismiss()
                    openDocumentTree.launch(null)
                }
            }
            dialog.show()
        }

        private fun showSyncAccountDialog() {
            val context = requireContext()
            val prefs = preferenceManager.sharedPreferences ?: return
            val view = LayoutInflater.from(context).inflate(R.layout.dialog_sync_account, null)
            val usernameEdit = view.findViewById<EditText>(R.id.username_edit)
            val passwordEdit = view.findViewById<EditText>(R.id.password_edit)
            val toggleButton = view.findViewById<ImageButton>(R.id.password_toggle_button)

            usernameEdit.setText(SyncServerPreferences.username(prefs))
            usernameEdit.setSelection(usernameEdit.text?.length ?: 0)
            passwordEdit.setText(SyncServerPreferences.password(prefs))
            passwordEdit.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            passwordEdit.transformationMethod = PasswordTransformationMethod.getInstance()
            passwordEdit.setSelection(passwordEdit.text?.length ?: 0)

            var passwordVisible = false

            fun updatePasswordVisibility() {
                passwordEdit.transformationMethod = if (passwordVisible) {
                    HideReturnsTransformationMethod.getInstance()
                } else {
                    PasswordTransformationMethod.getInstance()
                }
                toggleButton.setImageResource(
                    if (passwordVisible) R.drawable.ic_visibility_off else R.drawable.ic_visibility
                )
                toggleButton.contentDescription = getString(
                    if (passwordVisible) R.string.password_hide else R.string.password_show
                )
                passwordEdit.setSelection(passwordEdit.text?.length ?: 0)
            }

            toggleButton.setOnClickListener {
                passwordVisible = !passwordVisible
                updatePasswordVisibility()
            }
            updatePasswordVisibility()

            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.sync_account_dialog_title)
                .setView(view)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val newUsername = usernameEdit.text?.toString().orEmpty()
                    val newPassword = passwordEdit.text?.toString().orEmpty()
                    prefs.edit()
                        .apply {
                            putString(SyncServerPreferences.USERNAME, newUsername)
                            putString(SyncServerPreferences.PASSWORD, newPassword)
                            putString("username", newUsername)
                            putString("password", newPassword)
                        }
                        .apply()
                    updateCredentialPreferenceSummary(newUsername, newPassword)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .create()
                .show()
        }

        private fun showTestPushDialog() {
            val context = requireContext()
            val view = LayoutInflater.from(context).inflate(R.layout.dialog_test_push, null)
            val textEdit = view.findViewById<EditText>(R.id.test_push_text_edit)
            val selectedFileView = view.findViewById<TextView>(R.id.test_push_selected_file)
            val pickFileButton = view.findViewById<Button>(R.id.test_push_pick_file_button)
            val clearFileButton = view.findViewById<Button>(R.id.test_push_clear_file_button)

            testPushTextEdit = textEdit
            testPushSelectedFileView = selectedFileView
            updateTestPushSelectedFileSummary()

            pickFileButton.setOnClickListener {
                openTestPushDocument.launch(arrayOf("*/*"))
            }
            clearFileButton.setOnClickListener {
                testPushSelectedUri = null
                updateTestPushSelectedFileSummary()
            }

            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle(R.string.local_test_push)
                .setView(view)
                .setPositiveButton(R.string.local_test_push_send, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create()

            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                    submitTestPush(dialog)
                }
            }
            dialog.setOnDismissListener {
                if (testPushDialog === dialog) {
                    testPushDialog = null
                    testPushTextEdit = null
                    testPushSelectedFileView = null
                    testPushSelectedUri = null
                }
            }

            testPushDialog = dialog
            dialog.show()
        }

        private fun updateTestPushSelectedFileSummary() {
            val targetView = testPushSelectedFileView ?: return
            val uri = testPushSelectedUri
            if (uri == null) {
                targetView.text = getString(R.string.local_test_push_no_file)
                return
            }
            val displayName = resolveDisplayName(uri) ?: uri.toString()
            targetView.text = getString(R.string.local_test_push_file_selected, displayName)
        }

        private fun resolveDisplayName(uri: Uri): String? {
            if (uri.scheme != "content") {
                return uri.lastPathSegment?.substringAfterLast('/')
            }
            requireContext().contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index != -1) {
                        return cursor.getString(index)
                    }
                }
            }
            return null
        }

        private fun submitTestPush(dialog: AlertDialog) {
            val prefs = preferenceManager.sharedPreferences ?: return
            val address = SyncServerPreferences.address(prefs)
            val username = SyncServerPreferences.username(prefs)
            val password = SyncServerPreferences.password(prefs)

            if (address.isBlank()) {
                Toast.makeText(context, R.string.please_set_server_address, Toast.LENGTH_SHORT).show()
                return
            }

            val selectedUri = testPushSelectedUri
            val text = testPushTextEdit?.text?.toString()?.trim().orEmpty()
            val content = selectedUri?.toString() ?: text
            if (content.isBlank()) {
                Toast.makeText(context, R.string.local_test_push_empty, Toast.LENGTH_SHORT).show()
                return
            }

            val dialogContext = context ?: return
            val progressDialog = MaterialAlertDialogBuilder(dialogContext)
                .setTitle(R.string.local_test_push_running)
                .setMessage(getString(R.string.connecting_to, address))
                .setCancelable(false)
                .create()
            progressDialog.show()
            pendingProgressDialog = progressDialog

            // viewLifecycleOwner, not a free CoroutineScope: connect+read timeouts total 40s, and
            // rotating or backing out during that window used to crash — requireContext() throws
            // once detached, Toast.makeText(null, ...) NPEs, and the dialog kept the destroyed
            // Activity alive (see A4). appContext is captured before the IO hop for the same
            // reason.
            val appContext = dialogContext.applicationContext
            viewLifecycleOwner.lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        SyncClient.putClipboard(
                            context = appContext,
                            serverUrl = address,
                            username = username,
                            pass = password,
                            content = content
                        )
                    }
                }

                if (!isAdded) return@launch
                progressDialog.dismiss()
                pendingProgressDialog = null
                val ctx = context ?: return@launch
                if (result.isSuccess) {
                    Toast.makeText(ctx, R.string.local_test_push_success, Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                } else {
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle(R.string.local_test_push_failed)
                        .setMessage(result.exceptionOrNull()?.message ?: getString(R.string.unknown_error))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }

        private fun updateCredentialSummary() {
            val prefs = preferenceManager.sharedPreferences ?: return
            updateCredentialPreferenceSummary(SyncServerPreferences.username(prefs), SyncServerPreferences.password(prefs))
        }

        private fun updateCredentialPreferenceSummary(username: String, password: String) {
            val usernameSummary = username.ifBlank { getString(R.string.credential_not_set) }
            val passwordSummary = if (password.isBlank()) {
                getString(R.string.credential_not_set)
            } else {
                "*".repeat(password.length.coerceAtMost(16))
            }
            findPreference<Preference>(SYNC_ACCOUNT_KEY)?.summary =
                getString(R.string.sync_account_summary, usernameSummary, passwordSummary)
        }

        private fun testConnection() {
            val prefs = preferenceManager.sharedPreferences ?: return
            if (!isQuickSyncEnabled(prefs)) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.quick_sync_required_title)
                    .setMessage(R.string.quick_sync_required_message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return
            }
            val address = SyncServerPreferences.address(prefs)
            val username = SyncServerPreferences.username(prefs)
            val password = SyncServerPreferences.password(prefs)

            if (address.isBlank()) {
                Toast.makeText(context, R.string.please_set_server_address, Toast.LENGTH_SHORT).show()
                return
            }

            val dialogContext = context ?: return
            val progressDialog = MaterialAlertDialogBuilder(dialogContext)
                .setTitle(R.string.testing_connection)
                .setMessage(getString(R.string.connecting_to, address))
                .setCancelable(false)
                .create()
            progressDialog.show()
            pendingProgressDialog = progressDialog

            // Same lifecycle handling as the test-push path above (see A4).
            viewLifecycleOwner.lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    SyncClient.testConnection(address, username, password)
                }

                if (!isAdded) return@launch
                progressDialog.dismiss()
                pendingProgressDialog = null
                val ctx = context ?: return@launch
                if (result.isSuccess) {
                    Toast.makeText(ctx, R.string.connection_success, Toast.LENGTH_SHORT).show()
                } else {
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle(R.string.connection_failed)
                        .setMessage(result.exceptionOrNull()?.message ?: getString(R.string.unknown_error))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }

    }

    class SyncFilterSettingsFragment : PaddingPreferenceFragment() {

        companion object {
            private const val MAX_FILE_SIZE_ENTRY_KEY = "filter_max_file_size_entry"
        }

        private val previewListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in observedKeys) {
                updateFilterPreview()
            }
        }

        private val observedKeys = setOf(
            SyncFilterPrefs.PREF_FILTER_BLOCKED_EXTENSIONS,
            SyncFilterPrefs.PREF_FILTER_MAX_FILE_SIZE,
            SyncFilterPrefs.PREF_FILTER_MAX_FILE_SIZE_UNIT,
            SyncFilterPrefs.PREF_FILTER_MIN_TEXT_CHARS,
            SyncFilterPrefs.PREF_FILTER_MAX_TEXT_CHARS
        )

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.preferences_sync_filter, rootKey)
            removeIconStartIndent(preferenceScreen)
            val prefs = preferenceManager.sharedPreferences ?: return
            SyncFilterPrefs.ensureDefaults(prefs)

            listOf(
                SyncFilterPrefs.PREF_FILTER_MIN_TEXT_CHARS,
                SyncFilterPrefs.PREF_FILTER_MAX_TEXT_CHARS
            ).forEach { key ->
                findPreference<EditTextPreference>(key)?.setOnBindEditTextListener { editText ->
                    editText.inputType = InputType.TYPE_CLASS_NUMBER
                }
            }

            findPreference<EditTextPreference>(SyncFilterPrefs.PREF_FILTER_BLOCKED_EXTENSIONS)
                ?.setOnPreferenceChangeListener { _, newValue ->
                    val normalized = newValue?.toString()
                        .orEmpty()
                        .split(Regex("[,\\s]+"))
                        .map { it.trim().removePrefix(".").lowercase(Locale.ROOT) }
                        .filter { it.isNotEmpty() }
                        .distinct()
                        .joinToString(", ")
                    preferenceManager.sharedPreferences?.edit()
                        ?.putString(SyncFilterPrefs.PREF_FILTER_BLOCKED_EXTENSIONS, normalized)
                        ?.apply()
                    updateFilterPreview()
                    false
                }

            listOf(
                SyncFilterPrefs.PREF_FILTER_MIN_TEXT_CHARS to SyncFilterPrefs.PREF_FILTER_MAX_TEXT_CHARS,
                SyncFilterPrefs.PREF_FILTER_MAX_TEXT_CHARS to SyncFilterPrefs.PREF_FILTER_MIN_TEXT_CHARS
            ).forEach { (key, peerKey) ->
                findPreference<EditTextPreference>(key)?.setOnPreferenceChangeListener { _, newValue ->
                    persistNormalizedNumericValue(changedKey = key, peerKey = peerKey, newValue = newValue?.toString())
                    false
                }
            }

            findPreference<Preference>(MAX_FILE_SIZE_ENTRY_KEY)?.apply {
                setOnPreferenceClickListener {
                    showMaxFileSizeDialog()
                    true
                }
            }
            updateFilterPreview()
        }

        override fun onResume() {
            super.onResume()
            requireActivity().title = getString(R.string.sync_filter_title)
            (activity as? AppCompatActivity)?.supportActionBar?.setTitle(R.string.sync_filter_title)
            preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(previewListener)
            updateFilterPreview()
        }

        override fun onPause() {
            preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(previewListener)
            super.onPause()
        }

        private fun persistNormalizedNumericValue(changedKey: String, peerKey: String, newValue: String?) {
            val prefs = preferenceManager.sharedPreferences ?: return
            val normalizedValue = newValue?.trim().orEmpty()
            val changedNumber = normalizedValue.toLongOrNull()?.takeIf { it > 0 }
            val peerNumber = prefs.getString(peerKey, null)?.trim()?.toLongOrNull()?.takeIf { it > 0 }

            val editor = prefs.edit()
            if (normalizedValue.isBlank() || changedNumber == null) {
                editor.putString(changedKey, "")
            } else if (peerNumber != null && isMinKey(changedKey) && changedNumber > peerNumber) {
                editor.putString(changedKey, peerNumber.toString())
                editor.putString(peerKey, changedNumber.toString())
            } else if (peerNumber != null && !isMinKey(changedKey) && changedNumber < peerNumber) {
                editor.putString(changedKey, peerNumber.toString())
                editor.putString(peerKey, changedNumber.toString())
            } else {
                editor.putString(changedKey, changedNumber.toString())
            }
            editor.apply()
            syncNumericPreferenceText(changedKey)
            syncNumericPreferenceText(peerKey)
            updateFilterPreview()
        }

        private fun persistPositiveNumericValue(key: String, newValue: String?) {
            val prefs = preferenceManager.sharedPreferences ?: return
            val normalizedValue = newValue?.trim().orEmpty()
            val number = normalizedValue.toLongOrNull()?.takeIf { it > 0 }
            prefs.edit()
                .putString(key, number?.toString().orEmpty())
                .apply()
            syncNumericPreferenceText(key)
            updateFilterPreview()
        }

        private fun syncNumericPreferenceText(key: String) {
            val value = preferenceManager.sharedPreferences?.getString(key, "").orEmpty()
            findPreference<EditTextPreference>(key)?.text = value
        }

        private fun isMinKey(key: String): Boolean {
            return key == SyncFilterPrefs.PREF_FILTER_MIN_TEXT_CHARS
        }

        private fun updateFilterPreview() {
            val prefs = preferenceManager.sharedPreferences ?: return
            findPreference<Preference>(SyncFilterPrefs.PREF_FILTER_PREVIEW)?.summary =
                SyncFilterPrefs.buildPreview(requireContext(), prefs)
            findPreference<Preference>(MAX_FILE_SIZE_ENTRY_KEY)?.summary =
                buildMaxFileSizeSummary(prefs)
        }

        private fun showMaxFileSizeDialog() {
            val context = requireContext()
            val prefs = preferenceManager.sharedPreferences ?: return
            val state = SyncFilterPrefs.loadState(prefs)
            val density = context.resources.displayMetrics.density
            val horizontalPadding = (20 * density).toInt()
            val verticalPadding = (12 * density).toInt()
            val spacing = (12 * density).toInt()

            val container = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding)
            }
            val valueInput = TextInputEditText(context).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                hint = getString(R.string.filter_max_file_size_title)
                setText(state.maxFileSizeValue?.toString().orEmpty())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = spacing
                }
            }
            val unitSpinner = MaterialSpinner(context).apply {
                adapter = ArrayAdapter(
                    context,
                    android.R.layout.simple_spinner_dropdown_item,
                    SyncFilterPrefs.FileSizeUnit.entries.map { it.prefValue }
                )
                setSelection(
                    SyncFilterPrefs.FileSizeUnit.entries.indexOf(state.maxFileSizeUnit).coerceAtLeast(0)
                )
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            container.addView(valueInput)
            container.addView(unitSpinner)

            MaterialAlertDialogBuilder(context)
                .setTitle(R.string.filter_max_file_size_title)
                .setView(container)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    persistPositiveNumericValue(
                        key = SyncFilterPrefs.PREF_FILTER_MAX_FILE_SIZE,
                        newValue = valueInput.text?.toString()
                    )
                    prefs.edit()
                        .putString(
                            SyncFilterPrefs.PREF_FILTER_MAX_FILE_SIZE_UNIT,
                            SyncFilterPrefs.FileSizeUnit.entries[unitSpinner.selectedItemPosition].prefValue
                        )
                        .apply()
                    updateFilterPreview()
                }
                .show()
        }

        private fun buildMaxFileSizeSummary(prefs: SharedPreferences): String {
            val state = SyncFilterPrefs.loadState(prefs)
            val sizeValue = state.maxFileSizeValue ?: return getString(R.string.filter_max_file_size_summary)
            return getString(
                R.string.filter_max_file_size_value,
                sizeValue.toString(),
                state.maxFileSizeUnit.prefValue
            )
        }
    }
}

private fun removeIconStartIndent(group: PreferenceGroup?) {
    val preferenceGroup = group ?: return
    preferenceGroup.isIconSpaceReserved = false
    for (index in 0 until preferenceGroup.preferenceCount) {
        val preference = preferenceGroup.getPreference(index)
        preference.isIconSpaceReserved = false
        if (preference is PreferenceGroup) {
            removeIconStartIndent(preference)
        }
    }
}
