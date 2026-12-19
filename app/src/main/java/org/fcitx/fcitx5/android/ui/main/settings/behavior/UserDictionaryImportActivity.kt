/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior

import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.OperationStatusView
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import org.fcitx.fcitx5.android.ui.common.WrappingActionRow
import org.fcitx.fcitx5.android.ui.main.settings.behavior.UserDictionaryImportViewModel.Phase
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorUi
import org.fcitx.fcitx5.android.utils.settingsColor

class UserDictionaryImportActivity : SettingsUiActivity() {
    private val model by viewModels<UserDictionaryImportViewModel>()
    private lateinit var choose: MaterialButton
    private lateinit var importButton: MaterialButton
    private lateinit var status: OperationStatusView
    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::select)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val toolbar = MaterialToolbar(this).apply {
            id = R.id.toolbar
            setTitle(R.string.userdb_import_title)
            setNavigationIcon(R.drawable.ic_baseline_arrow_back_24)
            setNavigationContentDescription(androidx.appcompat.R.string.abc_action_bar_up_description)
        }
        root.addView(toolbar)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        content.addView(TextView(this).apply {
            setText(R.string.userdb_import_description)
            textSize = 16f
            setTextColor(settingsColor(com.google.android.material.R.attr.colorOnSurface))
        })
        val actions = WrappingActionRow(this)
        choose = EditorUi.button(this, R.string.userdb_import_choose, tonal = true) {
            picker.launch(arrayOf("text/*", "application/octet-stream"))
        }
        importButton = EditorUi.button(this, R.string.userdb_import_start) { model.importSnapshot() }
        actions.addView(choose)
        actions.addView(importButton)
        content.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        page.addView(EditorUi.card(this, content), LinearLayout.LayoutParams(-1, -2))
        status = OperationStatusView(this)
        page.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        root.addView(ScrollView(this).apply { addView(page) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        setSupportActionBar(toolbar)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { model.state.collect(::render) }
        }
    }

    private fun render(value: UserDictionaryImportViewModel.State) {
        choose.isEnabled = !value.busy
        importButton.isEnabled = value.phase == Phase.READY
        val title = when (value.phase) {
            Phase.IDLE -> R.string.userdb_import_choose
            Phase.READING -> R.string.userdb_import_reading
            Phase.READY -> R.string.userdb_import_ready
            Phase.IMPORTING -> R.string.userdb_import_working
            Phase.SUCCESS -> R.string.userdb_import_success
            Phase.ERROR -> R.string.ui_operation_failed
        }
        val details = if (value.phase == Phase.ERROR) value.error else value.info?.let {
            getString(R.string.userdb_import_details, it.dictionary, it.entries, value.profile)
        }.orEmpty()
        val state = when {
            value.busy -> OperationStatusView.State.WORKING
            value.phase == Phase.SUCCESS -> OperationStatusView.State.SUCCESS
            value.phase == Phase.ERROR -> OperationStatusView.State.ERROR
            else -> OperationStatusView.State.IDLE
        }
        status.show(getString(title), details, state)
    }

    override fun onSupportNavigateUp(): Boolean {
        onBackPressedDispatcher.onBackPressed()
        return true
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
