/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior.editor

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.view.descendants
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.json.Json
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.input.FcitxInputMethodService
import org.fcitx.fcitx5.android.input.action.ButtonAction
import org.fcitx.fcitx5.android.input.keyboard.MacroStep
import org.fcitx.fcitx5.android.input.wm.InputWindowManager
import org.fcitx.fcitx5.android.ui.main.MainActivity
import org.fcitx.fcitx5.android.ui.main.rimeupdate.RimeSchemeUpdateActivity
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.fcitx.fcitx5.android.ui.main.settings.behavior.FlowLayout
import org.fcitx.fcitx5.android.ui.main.settings.behavior.TextKeyboardLayoutProfileManagerActivity
import org.fcitx.fcitx5.android.ui.main.settings.behavior.dialog.MacroEditorDialogFragment
import org.fcitx.fcitx5.android.utils.parcelable
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 35], qualifiers = "w360dp-h640dp-mdpi", application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class])
class MacroAppActionTest {
    @Test fun missingAppTargetDoesNotLeaveADetachedSelectionInTheEditor() {
        val selection = mapOf("type" to "edit", "action" to "selectAll")
        for (id in listOf(null, " ", 42)) {
            val steps = arrayListOf<Map<*, *>>(selection, mapOf("type" to "app", "id" to id))
            assertTrue(MacroEditorDialogFragment.fromStepsExtra(steps).isEmpty())
        }
    }

    @Test fun newlyOfferedActionsResolveThroughTheKeyboardExecutor() {
        val pickerIds = MacroEditorDialogFragment.APP_ACTION_IDS.toSet()
        val addedIds = listOf("voice_input", "split_keyboard",
            "theme_toggle", "random_theme", "text_keyboard_layout_profiles",
            "settings_scheme_updates", "settings_data_backup")
        addedIds.forEach { id ->
            assertTrue("The app action picker must offer $id", id in pickerIds)
            assertNotNull("The keyboard executor must recognize $id", ButtonAction.fromId(id))
        }
    }


}
