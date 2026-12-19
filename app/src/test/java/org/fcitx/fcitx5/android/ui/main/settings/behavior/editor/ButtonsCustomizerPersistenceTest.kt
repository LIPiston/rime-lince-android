/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.settings.behavior.editor

import android.os.Looper
import android.view.ViewGroup
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.menu.MenuBuilder
import androidx.core.view.descendants
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.input.config.ButtonsLayoutConfig
import org.fcitx.fcitx5.android.input.config.ConfigProvider
import org.fcitx.fcitx5.android.input.config.ConfigProviders
import org.fcitx.fcitx5.android.input.config.ConfigurableButton
import org.fcitx.fcitx5.android.input.config.displayedKawaiiBarButtons
import org.fcitx.fcitx5.android.ui.main.settings.behavior.ButtonsCustomizerActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 35], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class ButtonsCustomizerPersistenceTest {
    @Test fun failedSaveKeepsDirtyBaselineAndDoesNotCollectExistingIcons() {
        val context = RuntimeEnvironment.getApplication()
        val directory = File(context.filesDir, "toolbar-failed-save/config.json").apply {
            check(isDirectory || mkdirs())
        }
        // An empty directory can be deleted by AtomicFile before its rename. A nonempty
        // destination reliably rejects replacement without a fake throwing writer.
        val sentinel = File(directory, "keep.txt").apply { writeText("existing-directory-content") }
        val icon = File(context.getExternalFilesDir(null), "button_icons/keep-after-failed-save.svg").apply {
            parentFile!!.mkdirs(); writeText("existing-icon")
        }
        val original = ConfigProviders.provider
        ConfigProviders.provider = object : ConfigProvider {
            override fun textKeyboardLayoutFile(): File? = null
            override fun textKeyboardLayoutJson() = JsonObject(emptyMap())
            override fun popupPresetFile(): File? = null
            override fun fontsetFile(): File? = null
            override fun buttonsLayoutConfigFile() = directory
            override fun writeFontsetPathMap(pathMap: Map<String, List<String>>): Result<File> =
                Result.failure(UnsupportedOperationException())
        }
        try {
            val controller = Robolectric.buildActivity(ButtonsCustomizerActivity::class.java).setup()
            try {
                val activity = controller.get()
                val before = ReflectionHelpers.getField<List<ButtonsCustomizerActivity.ListItem>>(activity, "originalItems").toList()
                val items = ReflectionHelpers.getField<MutableList<ButtonsCustomizerActivity.ListItem>>(activity, "items")
                val index = items.indexOfFirst { it is ButtonsCustomizerActivity.ListItem.ButtonItem }
                val button = items[index] as ButtonsCustomizerActivity.ListItem.ButtonItem
                items[index] = button.copy(section = ButtonsCustomizerActivity.Section.AddButtons)
                val menu = MenuBuilder(activity)
                activity.onCreateOptionsMenu(menu)
                ReflectionHelpers.callInstanceMethod<Void>(activity, "saveConfig")
                assertEquals(before, ReflectionHelpers.getField<List<ButtonsCustomizerActivity.ListItem>>(activity, "originalItems"))
                assertNotEquals(before, items)
                assertTrue(menu.getItem(0).isEnabled)
                assertTrue("failed persistence must not garbage collect the old configuration's icon", icon.isFile)
                assertTrue(directory.isDirectory)
                assertEquals("existing-directory-content", sentinel.readText())
            } finally { controller.pause().stop().destroy() }
        } finally { ConfigProviders.provider = original; icon.delete(); sentinel.delete(); directory.delete() }
    }

    @Test fun savingThenReopeningDoesNotRestoreTheRemovedDayNightControl() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "toolbar-test/config/ButtonsLayout.json")
        file.parentFile!!.mkdirs()
        val defaults = ButtonsLayoutConfig.default()
        file.writeText(Json.encodeToString(defaults.copy(
            kawaiiBarButtons = defaults.kawaiiBarButtons + ConfigurableButton("theme_toggle")
        )))
        val original = ConfigProviders.provider
        ConfigProviders.provider = object : ConfigProvider {
            override fun textKeyboardLayoutFile(): File? = null
            override fun textKeyboardLayoutJson() = JsonObject(emptyMap())
            override fun popupPresetFile(): File? = null
            override fun fontsetFile(): File? = null
            override fun buttonsLayoutConfigFile() = file
            override fun writeFontsetPathMap(pathMap: Map<String, List<String>>): Result<File> =
                Result.failure(UnsupportedOperationException())
        }
        try {
            val first = Robolectric.buildActivity(ButtonsCustomizerActivity::class.java).setup()
            try {
                val items = ReflectionHelpers.getField<MutableList<ButtonsCustomizerActivity.ListItem>>(first.get(), "items")
                val index = items.indexOfFirst { it is ButtonsCustomizerActivity.ListItem.ButtonItem && it.button.id == "theme_toggle" }
                val button = items[index] as ButtonsCustomizerActivity.ListItem.ButtonItem
                items[index] = button.copy(section = ButtonsCustomizerActivity.Section.AddButtons)
                val menu = MenuBuilder(first.get())
                first.get().onCreateOptionsMenu(menu)
                first.get().onOptionsItemSelected(menu.getItem(0))
            } finally { first.pause().stop().destroy() }
            val saved = Json.decodeFromString<ButtonsLayoutConfig>(file.readText())
            assertFalse(saved.displayedKawaiiBarButtons().any { it.id == "theme_toggle" })
            val reopened = Robolectric.buildActivity(ButtonsCustomizerActivity::class.java).setup()
            try {
                val items = ReflectionHelpers.getField<List<ButtonsCustomizerActivity.ListItem>>(reopened.get(), "items")
                assertFalse(items.filterIsInstance<ButtonsCustomizerActivity.ListItem.ButtonItem>().any { it.button.id == "theme_toggle" })
                assertEquals(1, items.filterIsInstance<ButtonsCustomizerActivity.ListItem.AddButtonItem>().count { it.buttonDef.id == "theme_toggle" })
            } finally { reopened.pause().stop().destroy() }
        } finally { ConfigProviders.provider = original }
    }

    @Test fun inputMethodOptionsCanBeAddedEditedMovedAndRemovedAcrossReopens() {
        val context = RuntimeEnvironment.getApplication()
        val file = File(context.filesDir, "toolbar-options-test/ButtonsLayout.json")
        val original = ConfigProviders.provider
        ConfigProviders.provider = object : ConfigProvider {
            override fun textKeyboardLayoutFile(): File? = null
            override fun textKeyboardLayoutJson() = JsonObject(emptyMap())
            override fun popupPresetFile(): File? = null
            override fun fontsetFile(): File? = null
            override fun buttonsLayoutConfigFile() = file
            override fun writeFontsetPathMap(pathMap: Map<String, List<String>>): Result<File> =
                Result.failure(UnsupportedOperationException())
        }
        fun items(activity: ButtonsCustomizerActivity) =
            ReflectionHelpers.getField<List<ButtonsCustomizerActivity.ListItem>>(activity, "items")
        fun option(activity: ButtonsCustomizerActivity) = items(activity)
            .filterIsInstance<ButtonsCustomizerActivity.ListItem.ButtonItem>().single { it.button.id == "input_method_options" }
        fun save(activity: ButtonsCustomizerActivity) = ReflectionHelpers.callInstanceMethod<Void>(activity, "saveConfig")
        fun reopen(block: (ButtonsCustomizerActivity) -> Unit) {
            val controller = Robolectric.buildActivity(ButtonsCustomizerActivity::class.java).setup()
            try { block(controller.get()) } finally { controller.pause().stop().destroy() }
        }
        fun move(activity: ButtonsCustomizerActivity, target: ButtonsCustomizerActivity.ListItem) {
            ReflectionHelpers.callInstanceMethod<Void>(activity, "dropButton",
                from(ButtonsCustomizerActivity.ListItem.ButtonItem::class.java, option(activity)),
                from(ButtonsCustomizerActivity.ListItem::class.java, target),
                from(Boolean::class.javaPrimitiveType!!, false), from(Boolean::class.javaPrimitiveType!!, true))
        }
        try {
            file.delete()
            reopen { activity ->
                assertFalse(items(activity).filterIsInstance<ButtonsCustomizerActivity.ListItem.ButtonItem>()
                    .any { it.button.id == "input_method_options" })
                val available = items(activity).filterIsInstance<ButtonsCustomizerActivity.ListItem.AddButtonItem>()
                    .single { it.buttonDef.id == "input_method_options" }
                ReflectionHelpers.callInstanceMethod<Void>(activity, "openAddButtonDialog",
                    from(ButtonsCustomizerActivity.ButtonDefinition::class.java, available.buttonDef))
                val add = ShadowDialog.getLatestDialog() as AlertDialog
                add.listView.performItemClick(add.listView.getChildAt(0), 0, 0L)
                shadowOf(Looper.getMainLooper()).idle()
                val item = option(activity)
                assertEquals(ButtonsCustomizerActivity.Section.KawaiiBar, item.section)
                ReflectionHelpers.callInstanceMethod<Void>(activity, "openButtonEditor",
                    from(ConfigurableButton::class.java, item.button),
                    from(Int::class.javaPrimitiveType!!, items(activity).indexOf(item)),
                    from(ButtonsCustomizerActivity.Section::class.java, item.section))
                val edit = ShadowDialog.getLatestDialog() as AlertDialog
                (edit.window!!.decorView as ViewGroup).descendants.filterIsInstance<EditText>().single().setText("设")
                edit.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("设", option(activity).button.text)
                val first = items(activity).filterIsInstance<ButtonsCustomizerActivity.ListItem.ButtonItem>()
                    .first { it.section == ButtonsCustomizerActivity.Section.KawaiiBar }
                move(activity, first)
                save(activity)
            }
            val top = Json.decodeFromString<ButtonsLayoutConfig>(file.readText())
            assertEquals(ConfigurableButton("input_method_options", text = "设"), top.displayedKawaiiBarButtons().first())
            assertEquals(ButtonsLayoutConfig.default().kawaiiBarButtons, top.kawaiiBarButtons.drop(1))
            reopen { activity ->
                move(activity, ButtonsCustomizerActivity.ListItem.StatusAreaAddButtonPlaceholder)
                save(activity)
            }
            val moved = Json.decodeFromString<ButtonsLayoutConfig>(file.readText())
            assertEquals(ButtonsLayoutConfig.default().kawaiiBarButtons, moved.displayedKawaiiBarButtons())
            assertEquals(top.kawaiiBarButtons.first(), moved.statusAreaButtons.last())
            reopen { activity ->
                val item = option(activity)
                assertEquals(ButtonsCustomizerActivity.Section.StatusArea, item.section)
                ReflectionHelpers.callInstanceMethod<Void>(activity, "removeButton",
                    from(ButtonsCustomizerActivity.ListItem.ButtonItem::class.java, item))
                (ShadowDialog.getLatestDialog() as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                shadowOf(Looper.getMainLooper()).idle()
                save(activity)
            }
            assertEquals(ButtonsLayoutConfig.default(), Json.decodeFromString<ButtonsLayoutConfig>(file.readText()))
            reopen { activity ->
                assertFalse(items(activity).filterIsInstance<ButtonsCustomizerActivity.ListItem.ButtonItem>()
                    .any { it.button.id == "input_method_options" })
                assertEquals(1, items(activity).filterIsInstance<ButtonsCustomizerActivity.ListItem.AddButtonItem>()
                    .count { it.buttonDef.id == "input_method_options" })
            }
        } finally {
            ConfigProviders.provider = original
            file.delete()
        }
    }
}
