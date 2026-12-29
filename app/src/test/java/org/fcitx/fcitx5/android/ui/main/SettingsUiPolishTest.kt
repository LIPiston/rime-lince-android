/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.preference.PreferenceViewHolder
import com.google.android.material.button.MaterialButton
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.SettingsUiPreferences
import org.fcitx.fcitx5.android.data.theme.Theme
import org.fcitx.fcitx5.android.data.theme.ThemeMonet
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.clipboard.ClipboardEntryUi
import org.fcitx.fcitx5.android.ui.common.OperationStatusView
import org.fcitx.fcitx5.android.ui.main.settings.behavior.BackupActionsPreference
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.fcitx.fcitx5.android.ui.main.settings.theme.ResponsiveThemeListView
import org.fcitx.fcitx5.android.ui.main.settings.theme.SimpleThemeListAdapter
import org.fcitx.fcitx5.android.ui.main.settings.theme.ThemeThumbnailUi
import org.fcitx.fcitx5.android.ui.main.update.AppUpdateCardPreference
import org.fcitx.fcitx5.android.ui.main.update.InAppUpdateState
import org.fcitx.fcitx5.android.ui.main.update.InstalledApkAbiResolver
import org.fcitx.fcitx5.android.ui.main.update.ReleaseAsset
import org.fcitx.fcitx5.android.ui.main.update.ReleaseInfo
import org.fcitx.fcitx5.android.utils.settingsColor
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "zh-rCN-w360dp-h800dp-mdpi", application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class])
class SettingsUiPolishTest {
    private val activities = mutableListOf<ActivityController<Activity>>()
    private fun host(dark: Boolean = false): Pair<Activity, Context> {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().also(activities::add).get()
        val selection = SettingsUiPreferences.read(activity).copy(
            mode = if (dark) SettingsUiPreferences.MODE_DARK else SettingsUiPreferences.MODE_LIGHT,
            palette = SettingsUiPreferences.PALETTE_COMPAT, followKeyboardTheme = false)
        return activity to SettingsUiPreferences.themedContext(activity, selection)
    }
    @After fun cleanUp() {
        activities.forEach { it.pause().stop().destroy() }
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun capture(activity: Activity, root: View, name: String, width: Int = 360, height: Int? = null) {
        activity.setContentView(root)
        val direction = root.layoutDirection
        root.layoutDirection = direction
        shadowOf(Looper.getMainLooper()).idle()
        repeat(3) {
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height ?: 1100, if (height == null) View.MeasureSpec.AT_MOST else View.MeasureSpec.EXACTLY))
            root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        }
        System.getenv("UI_POLISH_PREVIEW_DIR")?.let { directory ->
            val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.drawColor(root.context.settingsColor(com.google.android.material.R.attr.colorSurfaceContainer))
            root.draw(canvas)
            File(directory, "$name.png").apply { parentFile?.mkdirs() }.outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
    }

    @Test fun themeSelectionDialogsHideActionsWhileKeepingThemeSelection() {
        val (activity, context) = host()
        val themes = listOf(ThemeMonet.getLight(), ThemeMonet.getDark(),
            ThemePreset.MaterialDark.deriveCustomNoBackground("custom-palette"),
            ThemePreset.PixelLight.deriveCustomNoBackground("静态主题"), ThemePreset.MaterialDark)
        val selected = mutableListOf<Theme>()
        val adapter = object : SimpleThemeListAdapter<Theme>(themes) {
            override fun onClick(theme: Theme) { selected += theme }
        }
        val grid = ResponsiveThemeListView(context).apply { this.adapter = adapter }
        try {
            capture(activity, grid, "theme-selection-dialog", height = 560)
            for ((position, theme) in themes.withIndex()) {
                val holder = checkNotNull(grid.findViewHolderForAdapterPosition(position)) as SimpleThemeListAdapter.ViewHolder
                val ui = holder.ui as ThemeThumbnailUi
                for (action in listOf(ui.editButton, ui.exportButton)) {
                    assertEquals("Selection dialogs must not expose theme-management actions", View.GONE, action.visibility)
                }
                ui.root.performClick()
                assertEquals(theme, adapter.selectedTheme)
                assertEquals(theme, selected.last())
            }
            assertEquals(themes, selected)
        } finally {
            for (index in 0 until grid.childCount) {
                val holder = grid.getChildViewHolder(grid.getChildAt(index)) as SimpleThemeListAdapter.ViewHolder
                (holder.ui as ThemeThumbnailUi).cleanup()
            }
        }
    }

    @Test
    @Config(sdk = [28])
    fun staticMonetFallbackDoesNotAdvertiseDynamicColorMapping() {
        val (_, context) = host()
        val ui = ThemeThumbnailUi(context)
        try {
            for (theme in listOf(ThemeMonet.getLight(), ThemeMonet.getDark())) {
                ui.setTheme(theme)
                assertEquals(View.GONE, ui.dynamicIcon.visibility)
                assertEquals(View.GONE, ui.editButton.visibility)
                assertEquals(View.VISIBLE, ui.exportButton.visibility)
            }
        } finally { ui.cleanup() }
    }

    @Test fun clipboardFormWrapsWholeActionsWithLargeTextAndRtl() {
        RuntimeEnvironment.setFontScale(1.5f)
        for (rtl in listOf(false, true)) {
            val (activity, context) = host()
            val root = LayoutInflater.from(context).inflate(R.layout.activity_clipboard_edit, null) as ViewGroup
            root.findViewById<EditText>(R.id.clipboard_edit_text).setText("把常用的文字保存到剪贴板，编辑后可以复制，也可以确认保存。")
            root.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            activity.setContentView(root)
            capture(activity, root, if (rtl) "clipboard-editor-rtl" else "clipboard-editor-large", width = 300)
            for (id in listOf(R.id.clipboard_edit_copy, R.id.clipboard_edit_cancel, R.id.clipboard_edit_ok)) {
                val button = root.findViewById<MaterialButton>(id)
                val bounds = Rect(0, 0, button.width, button.height)
                root.offsetDescendantRectToMyCoords(button, bounds)
                assertTrue(bounds.left >= 0 && bounds.right <= root.width && bounds.bottom <= root.height)
                assertTrue(button.height >= 48)
            }
        }
    }

    @Test fun pinnedClipboardEntriesReserveSpaceAndRemainEasyToTap() {
        val (activity, context) = host()
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(16, 16, 16, 16) }
        val ui = ClipboardEntryUi(context, ThemePreset.PixelLight, 12f)
        ui.setEntry("常用地址与短语", true)
        column.addView(ui.root, LinearLayout.LayoutParams(-1, -2))
        capture(activity, column, "clipboard-pinned")
        assertTrue(ui.root.height >= 48)
        assertTrue(ui.textView.paddingEnd >= 34)
        ui.setEntry("普通条目", false)
        assertEquals(View.GONE, ui.pin.visibility)
        assertEquals(12, ui.textView.paddingEnd)
    }

    @Test fun updateCardActionsDispatchAccordingToCurrentState() {
        val (activity, context) = host()
        val clicks = mutableListOf<String>()
        val asset = ReleaseAsset("中州鹅 ARM64.apk", "https://example.invalid/app.apk", 24_000_000, null)
        val release = ReleaseInfo("v2.0.0", "", "", listOf(asset))
        val selection = InstalledApkAbiResolver.Selection(asset, true, false, "arm64-v8a")
        val readyFile = File(context.cacheDir, "ready-card-test.apk").apply { writeText("verified package") }
        val states = listOf(
            InAppUpdateState.Available(release, selection, null) to ("download" to "ignore"),
            InAppUpdateState.Downloading(release, asset, 10_000, asset.sizeBytes, 2_000) to ("cancel" to null),
            InAppUpdateState.ReadyToInstall(release, asset, readyFile) to ("install" to "delete"),
            InAppUpdateState.Error(release, asset, "network failed") to ("retry" to "close")
        )
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 8, 0, 8) }
        val preference = AppUpdateCardPreference(context)
        var primaryAction = ""
        var secondaryAction: String? = null
        preference.onPrimary = { clicks += primaryAction }
        preference.onSecondary = { secondaryAction?.let(clicks::add) }
        try {
            for ((state, actions) in states) {
                primaryAction = actions.first
                secondaryAction = actions.second
                preference.showState(state)
                val item = LayoutInflater.from(context).inflate(preference.layoutResource, column, false)
                val holder = PreferenceViewHolder.createInstanceForTests(item)
                preference.onBindViewHolder(holder)
                val primary = item.findViewById<MaterialButton>(R.id.app_update_primary)
                assertEquals(View.VISIBLE, primary.visibility)
                primary.performClick()
                val secondary = item.findViewById<MaterialButton>(R.id.app_update_secondary)
                if (actions.second == null) assertEquals(View.GONE, secondary.visibility)
                else {
                    assertEquals(View.VISIBLE, secondary.visibility)
                    secondary.performClick()
                }
                column.addView(item)
            }
            capture(activity, column, "updates")
            assertEquals(listOf("download", "ignore", "cancel", "install", "delete", "retry", "close"), clicks)
        } finally {
            readyFile.delete()
        }
    }

    @Test fun operationDetailsExpandWithoutCarryingErrorsIntoTheNextOperation() {
        val (activity, context) = host()
        val status = OperationStatusView(context)
        status.show("方案导入失败", "方案文件不完整，请检查 default.yaml 与依赖文件。", OperationStatusView.State.ERROR)
        assertEquals(View.GONE, status.detail.visibility)
        fun views(view: View): List<View> = listOf(view) + if (view is ViewGroup)
            (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
        views(status).filterIsInstance<MaterialButton>().single().performClick()
        assertEquals(View.VISIBLE, status.detail.visibility)
        capture(activity, status, "import-error")
        status.show("正在导入方案", "目标目录：/Rime/雾凇拼音", OperationStatusView.State.WORKING)
        assertFalse(status.detail.text.contains("不完整"))
        capture(activity, status, "import-progress")
        status.show("导入完成", "可以在下方输入框试用。", OperationStatusView.State.SUCCESS)
        capture(activity, status, "import-success")
    }

    @Test fun backupActionsWrapAndRebindWithoutKeepingOldBusyStateOrDetails() {
        RuntimeEnvironment.setFontScale(1.5f)
        for (dark in listOf(false, true)) {
            for (rtl in listOf(false, true)) {
                val (activity, context) = host(dark)
                var exported = 0
                var imported = 0
                val preference = BackupActionsPreference(context, { exported++ }, { imported++ })
                val root = LayoutInflater.from(context).inflate(preference.layoutResource, null)
                root.layoutDirection = if (rtl) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
                val holder = PreferenceViewHolder.createInstanceForTests(root)
                preference.render("正在准备备份", "当前备份任务", busy = true, actionsEnabled = false)
                preference.onBindViewHolder(holder)
                assertFalse(root.findViewById<MaterialButton>(R.id.backup_export).isEnabled)
                assertFalse(root.findViewById<MaterialButton>(R.id.backup_import).isEnabled)
                assertEquals(View.VISIBLE, root.findViewById<View>(R.id.backup_operation_progress).visibility)

                preference.render("备份就绪", null, busy = false, actionsEnabled = true)
                preference.onBindViewHolder(holder)
                assertEquals(View.GONE, root.findViewById<View>(R.id.backup_operation_progress).visibility)
                assertEquals(View.GONE, root.findViewById<View>(R.id.backup_operation_details).visibility)
                assertTrue(root.findViewById<TextView>(R.id.backup_operation_details).text.isEmpty())
                capture(activity, root, "backup-${if (dark) "dark" else "light"}-${if (rtl) "rtl" else "ltr"}", width = 280)
                for (id in listOf(R.id.backup_export, R.id.backup_import)) {
                    val button = root.findViewById<MaterialButton>(id)
                    val bounds = Rect(0, 0, button.width, button.height)
                    (root as ViewGroup).offsetDescendantRectToMyCoords(button, bounds)
                    assertTrue(bounds.left >= 0 && bounds.right <= root.width && bounds.bottom <= root.height)
                    assertTrue(button.height >= 48)
                    button.performClick()
                }
                assertEquals(1, exported)
                assertEquals(1, imported)
            }
        }
    }

    @Test fun aboutHeaderUsesSoftBurstAndWrapsTheVariantName() {
        RuntimeEnvironment.setFontScale(1.5f)
        for (dark in listOf(false, true)) {
            val (activity, context) = host(dark)
            val root = LayoutInflater.from(context).inflate(R.layout.preference_about_header, null)
            root.findViewById<TextView>(android.R.id.title).setText(R.string.app_name)
            root.findViewById<TextView>(android.R.id.summary).apply {
                setText(R.string.direct_rime_about_description)
                visibility = View.VISIBLE
            }
            capture(activity, root, "about-${if (dark) "dark" else "light"}", width = 280)
            assertTrue(root.findViewById<TextView>(android.R.id.title).height > 0)
            assertTrue(root.height > 88)
        }
    }
}
