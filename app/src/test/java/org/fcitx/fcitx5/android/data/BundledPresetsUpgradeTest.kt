/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.data

import java.io.File
import kotlinx.coroutines.runBlocking
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.theme.ThemeFilesManager
import org.fcitx.fcitx5.android.data.theme.ThemeManager
import org.fcitx.fcitx5.android.data.theme.ThemePreset
import org.fcitx.fcitx5.android.input.config.ConfigProviders
import org.fcitx.fcitx5.android.input.config.UserConfigFiles
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.fcitx.fcitx5.android.utils.appContext
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [23, 35], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class]
)
class BundledPresetsUpgradeTest {
    @get:Rule val temp = TemporaryFolder()
    private val handled get() = ReflectionHelpers.callInstanceMethod<MutableSet<String>>(BundledPresets, "getHandled")
    private fun install(assetPath: String, file: File, bytes: ByteArray) = ReflectionHelpers.callInstanceMethod<Int>(
        BundledPresets, "installAsset", ClassParameter.from(String::class.java, assetPath),
        ClassParameter.from(File::class.java, file), ClassParameter.from(ByteArray::class.java, bytes)
    )

    @Before fun clearHandledVersions() { handled.clear() }

    private fun oldSkin(fixture: String): String = requireNotNull(
        javaClass.getResourceAsStream("/bundled/themes-before-skin-bundles/$fixture.json")
    ).bufferedReader().use { it.readText().replace("\r\n", "\n") }

    @Test fun caramelUpgradeKeepsOriginalsEditsAndSelections() {
        val themes = File(appContext.getExternalFilesDir(null), "theme").apply { mkdirs() }
        val dawn = File(themes, "Caramel Dawn.json").apply { writeText(oldSkin("dawn")) }
        val ember = File(themes, "Caramel Ember.json")
        val edited = oldSkin("ember").replaceFirst("-14213860", "-14213861")
        ember.writeText(edited)
        val prefs = ThemeManager.prefs
        fun rescan() = ThemeManager.refreshThemes(ThemeFilesManager.listThemes())
        rescan()
        prefs.normalModeTheme.setValue(ThemeFilesManager.decodeDefinition(dawn.readText()).first)
        prefs.lightModeTheme.setValue(prefs.normalModeTheme.getValue())
        prefs.darkModeTheme.setValue(ThemeFilesManager.decodeDefinition(edited).first)
        ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install")
        rescan()
        assertEquals(oldSkin("dawn"), dawn.readText())
        assertEquals(edited, ember.readText().replace("\r\n", "\n"))
        assertEquals("Caramel Dawn", prefs.normalModeTheme.storedName())
        assertEquals("Caramel Dawn", prefs.lightModeTheme.storedName())
        assertEquals("Caramel Ember", prefs.darkModeTheme.storedName())
        assertTrue(ThemeManager.getAllThemeFamilies().any { it.containsName("Caramel Dawn") })
        assertTrue(ThemeManager.getAllThemeFamilies().any { it.containsName("Caramel Ember") })

        ember.writeText(oldSkin("ember").replace("\n", "\r\n"))
        val preservedBytes = ember.readBytes()
        ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install")
        rescan()
        assertArrayEquals(preservedBytes, ember.readBytes())
        assertEquals("Caramel Ember", prefs.darkModeTheme.storedName())
    }

    @Test fun caramelUpgradePreservesOriginalFilesWhenReplacementDefinitionsAreInvalid() {
        val themes = File(appContext.getExternalFilesDir(null), "theme").apply { mkdirs() }
        val dawn = File(themes, "Caramel Dawn.json").apply { writeText(oldSkin("dawn")) }
        val ember = File(themes, "Caramel Ember.json").apply { writeText(oldSkin("ember")) }
        val dark = File(themes, "焦糖·深色.json").apply { writeText("{broken") }
        ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install")
        assertEquals(oldSkin("dawn"), dawn.readText())
        assertEquals(oldSkin("ember"), ember.readText())
        assertEquals("{broken", dark.readText())

        ThemeFilesManager.saveThemeFiles(ThemePreset.PixelDark.deriveCustomNoBackground("焦糖·深色"))
        ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install")
        assertEquals(oldSkin("dawn"), dawn.readText())
        assertEquals(oldSkin("ember"), ember.readText())
        ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install")
        assertEquals(oldSkin("dawn"), dawn.readText())
        assertEquals(oldSkin("ember"), ember.readText())
    }

    @Test fun approvedLIPistonThemeInstallsAndPreservesSameNameEdits() {
        val ext = requireNotNull(appContext.getExternalFilesDir(null))
        val file = File(ext, "theme/LIPiston.json")
        file.delete()
        ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install")
        val original = appContext.assets.open("bundled/themes/LIPiston.json").use { it.readBytes() }
        assertArrayEquals(original, file.readBytes())
        ThemeManager.refreshThemes(ThemeFilesManager.listThemes())
        assertNotNull(ThemeManager.getTheme("LIPiston"))
        val edited = file.readText().replace("-16777216", "-16777215")
        file.writeText(edited)
        repeat(2) { ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install") }
        assertEquals(edited, file.readText())
        assertFalse(File(ext, "theme/森林集·write.json").exists())
    }

    private fun legacyMonetDefinition(): String = appContext.assets.open("bundled/themes/LIPiston.json")
        .bufferedReader().use { it.readText() }
        .replaceFirst("\"name\":\"LIPiston\"", "\"name\":\"MonetDark#ffccbdff\"")

    @Test fun paletteRenameMigratesOriginalFileAndAllSelections() {
        val themes = File(appContext.getExternalFilesDir(null), "theme").apply { mkdirs() }
        File(themes, "LIPiston.json").delete()
        val old = File(themes, "MonetDark#ffccbdff.json").apply { writeText(legacyMonetDefinition()) }
        ThemeManager.refreshThemes(ThemeFilesManager.listThemes())
        val prefs = ThemeManager.prefs
        val selections = listOf(prefs.normalModeTheme, prefs.lightModeTheme, prefs.darkModeTheme)
        selections.forEach { it.setValue(requireNotNull(ThemeManager.getTheme("MonetDark#ffccbdff"))) }

        repeat(2) {
            ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install")
            ThemeManager.refreshThemes(ThemeFilesManager.listThemes())
            assertFalse(old.exists())
            assertNotNull(ThemeManager.getTheme("LIPiston"))
            selections.forEach { assertEquals("LIPiston", it.storedName()) }
        }
    }

    @Test fun paletteRenamePreservesSameLengthLegacyEditsAndSelection() {
        val themes = File(appContext.getExternalFilesDir(null), "theme").apply { mkdirs() }
        File(themes, "LIPiston.json").delete()
        val edited = legacyMonetDefinition().replace("-16777216", "-16777215")
        val old = File(themes, "MonetDark#ffccbdff.json").apply { writeText(edited) }
        ThemeManager.refreshThemes(ThemeFilesManager.listThemes())
        ThemeManager.prefs.normalModeTheme.setValue(requireNotNull(ThemeManager.getTheme("MonetDark#ffccbdff")))

        repeat(2) {
            ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install")
            ThemeManager.refreshThemes(ThemeFilesManager.listThemes())
            assertEquals(edited, old.readText())
            assertEquals("MonetDark#ffccbdff", ThemeManager.prefs.normalModeTheme.storedName())
            assertNotNull(ThemeManager.getTheme("LIPiston"))
        }
    }

    @Test fun paletteRenameKeepsOriginalWhenReplacementNameIsOccupied() {
        val themes = File(appContext.getExternalFilesDir(null), "theme").apply { mkdirs() }
        val old = File(themes, "MonetDark#ffccbdff.json").apply { writeText(legacyMonetDefinition()) }
        val replacement = File(themes, "LIPiston.json").apply { writeText("{broken") }

        repeat(2) { ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install") }

        assertEquals(legacyMonetDefinition(), old.readText())
        assertEquals("{broken", replacement.readText())
    }

    @Test fun firstInstallUsesDefaultLayoutWithoutUnreviewedOptionalAssets() {
        val ext = requireNotNull(appContext.getExternalFilesDir(null))
        val profile = AppPrefs.getInstance().keyboard.textKeyboardLayoutProfile
        profile.setValue(UserConfigFiles.DEFAULT_TEXT_KEYBOARD_LAYOUT_PROFILE)
        ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install")
        assertEquals(UserConfigFiles.DEFAULT_TEXT_KEYBOARD_LAYOUT_PROFILE, profile.getValue())
        assertFalse(File(ext, "config/TextKeyboardLayout.Z-新万象9键+26键.json").exists())
        assertFalse(File(ext, "icon_themes/水彩.json").exists())
        assertFalse(File(ext, "theme/水彩.json").exists())
    }

    @Test fun discontinuedLayoutOriginalsAndUserEditsSurviveTwoInstalls() {
        val configDir = requireNotNull(UserConfigFiles.configDir())
        val profile = AppPrefs.getInstance().keyboard.textKeyboardLayoutProfile
        val previousProfile = profile.getValue()
        try {
            for (name in listOf("九键布局", "行之-26键", "行之-万象九键v2")) {
                val original = retiredLayoutFixture(name)
                for (bytes in listOf(original, original + byteArrayOf(' '.code.toByte()))) {
                    configDir.listFiles()?.filter { it.name.startsWith("TextKeyboardLayout.") }
                        ?.forEach { it.delete() }
                    val destination = UserConfigFiles.textKeyboardLayoutJson(name)!!
                    destination.parentFile!!.mkdirs()
                    destination.writeBytes(bytes)
                    profile.setValue(name)

                    repeat(2) { ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install") }

                    assertArrayEquals("$name", bytes, destination.readBytes())
                    assertEquals(name, profile.getValue())
                }
            }

            val iconFile = File(
                requireNotNull(appContext.getExternalFilesDir(null)),
                "icon_themes/无题.json"
            ).apply { parentFile!!.mkdirs() }
            val originalIcon = retiredUntitledIconFixture()
            val currentLayout = UserConfigFiles.textKeyboardLayoutJson("水彩")!!
            currentLayout.parentFile!!.mkdirs()
            currentLayout.writeText("{\"userLayout\":true}")
            profile.setValue("水彩")
            for (bytes in listOf(originalIcon, originalIcon + byteArrayOf(' '.code.toByte()))) {
                iconFile.writeBytes(bytes)
                repeat(2) { ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install") }
                assertArrayEquals("无题 icon theme", bytes, iconFile.readBytes())
                assertEquals("水彩", profile.getValue())
            }
        } finally {
            profile.setValue(previousProfile)
        }
    }

    @Test fun explicitDefaultSurvivesWhenOnlyADiscontinuedLayoutExists() {
        val configDir = requireNotNull(UserConfigFiles.configDir())
        configDir.listFiles()?.filter { it.name.startsWith("TextKeyboardLayout.") }?.forEach { it.delete() }
        val oldLayout = UserConfigFiles.textKeyboardLayoutJson("九键布局")!!
        val original = retiredLayoutFixture("九键布局")
        oldLayout.parentFile!!.mkdirs()
        oldLayout.writeBytes(original)
        val profile = AppPrefs.getInstance().keyboard.textKeyboardLayoutProfile
        val previousProfile = profile.getValue()
        profile.setValue(UserConfigFiles.DEFAULT_TEXT_KEYBOARD_LAYOUT_PROFILE)
        try {
            repeat(2) { ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install") }
            assertArrayEquals(original, oldLayout.readBytes())
            assertEquals(UserConfigFiles.DEFAULT_TEXT_KEYBOARD_LAYOUT_PROFILE, profile.getValue())
        } finally {
            profile.setValue(previousProfile)
        }
    }

    private fun retiredLayoutFixture(name: String): ByteArray = requireNotNull(
        javaClass.getResourceAsStream("/bundled/retired-layouts/${retiredLayoutResource(name)}")
    ).use { java.util.zip.GZIPInputStream(it).readBytes() }

    private fun retiredLayoutResource(name: String): String = when (name) {
        "九键布局" -> "retired-nine-key-layout.json.gz"
        "行之-26键" -> "retired-zhixing-26-key-layout.json.gz"
        "行之-万象九键v2" -> "retired-zhixing-wanxiang-nine-key-v2.json.gz"
        else -> error("Unknown retired layout $name")
    }

    private fun retiredUntitledIconFixture(): ByteArray = requireNotNull(
        javaClass.getResourceAsStream("/bundled/retired-layouts/retired-untitled-icon-theme.json.gz")
    ).use { java.util.zip.GZIPInputStream(it).readBytes() }



















    @Test fun lengthAloneNeverAuthorizesReplacingReleasedAssets() {
        val released = mapOf(
            "bundled/icon_themes/水彩.json" to listOf(183743, 188289, 262232, 264678, 269247, 266801, 272667, 272801, 273016, 272705, 272839, 289976, 290112),
            "bundled/icon_themes/普蓝.json" to listOf(62181, 83553, 105328),
            "bundled/keyboard_layouts/TextKeyboardLayout.水彩.json" to listOf(30782, 29432, 34547, 35444),
            "bundled/keyboard_layouts/TextKeyboardLayout.普蓝.json" to listOf(9436, 9902, 13424),
            "bundled/fonts/字体图标.otf" to listOf(9020)
        )
        val updated = byteArrayOf(1, 2, 3, 4)
        for ((path, sizes) in released) {
            for (size in sizes) {
                val destination = temp.newFile().apply { writeBytes(ByteArray(size) { 0x5a.toByte() }) }
                assertEquals(0, install(path, destination, updated))
                assertArrayEquals(ByteArray(size) { 0x5a.toByte() }, destination.readBytes())
            }
        }
    }

    @Test fun unknownReleasedAssetSizePreservesUserEdits() {
        for ((path, size) in listOf(
            "bundled/icon_themes/水彩.json" to 264679,
            "bundled/icon_themes/水彩.json" to 188389,
            "bundled/keyboard_layouts/TextKeyboardLayout.水彩.json" to 30784
        )) {
            val edited = ByteArray(size) { 0x5a.toByte() }
            val destination = temp.newFile().apply { writeBytes(edited) }
            install(path, destination, byteArrayOf(1, 2, 3, 4))
            assertArrayEquals(edited, destination.readBytes())
        }
    }

    @Test fun explicitDefaultLayoutProfileSurvivesWhenFirstInstallSelectionIsDisabled() {
        val profile = AppPrefs.getInstance().keyboard.textKeyboardLayoutProfile
        profile.setValue(UserConfigFiles.DEFAULT_TEXT_KEYBOARD_LAYOUT_PROFILE)
        ReflectionHelpers.callInstanceMethod<Unit>(
            BundledPresets, "ensureLayoutProfile",
            ClassParameter.from(Boolean::class.java, false)
        )
        assertEquals(
            UserConfigFiles.DEFAULT_TEXT_KEYBOARD_LAYOUT_PROFILE,
            profile.getValue()
        )
    }

    /**
     * 蓝狐狸改名为普蓝时，只有原版旧布局被退役（删除）才迁移选择。
     * 用户改过的旧布局会被安装器保留，此时必须继续用用户那一份，不能悄悄换成普蓝。
     */
    @Test fun userEditedLegacyLayoutProfileSurvivesTheRename() {
        val profile = AppPrefs.getInstance().keyboard.textKeyboardLayoutProfile
        profile.setValue("蓝狐狸")
        UserConfigFiles.textKeyboardLayoutJson("蓝狐狸")!!.apply {
            parentFile?.mkdirs()
            writeText("{\"user\":true}")
        }
        UserConfigFiles.textKeyboardLayoutJson("普蓝")!!.apply {
            parentFile?.mkdirs()
            writeText("{\"bundled\":true}")
        }
        ReflectionHelpers.callInstanceMethod<Unit>(
            BundledPresets, "ensureLayoutProfile",
            ClassParameter.from(Boolean::class.java, false)
        )
        assertEquals("蓝狐狸", profile.getValue())
    }

    /** 同长度占位内容不是已证原版，完整安装也必须保留文件及当前选择。 */
    @Test fun fullInstallPreservesUnprovenSameLengthLegacyFilesAndProfile() {
        val ext = requireNotNull(appContext.getExternalFilesDir(null))
        fun seed(relative: String, size: Int): File =
            File(ext, relative).apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(size) { 'x'.code.toByte() })
            }
        val legacyLayout = seed("config/TextKeyboardLayout.蓝狐狸.json", 19729)
        val legacyIcons = seed("icon_themes/蓝狐狸.json", 56240)
        val legacyTheme = seed("theme/蓝狐狸.json", 709)
        // Windows Robolectric 打不开非 ASCII 的 APK asset 名，先放一份目标布局，
        // 让「旧文件不在 + 新文件在」这一迁移条件成立。
        val renamedLayout = seed("config/TextKeyboardLayout.普蓝.json", 0)
        val profile = AppPrefs.getInstance().keyboard.textKeyboardLayoutProfile
        val previousProfile = profile.getValue()
        profile.setValue("蓝狐狸")
        try {
            ReflectionHelpers.callInstanceMethod<Unit>(BundledPresets, "install")

            assertArrayEquals(ByteArray(19729) { 'x'.code.toByte() }, legacyLayout.readBytes())
            assertArrayEquals(ByteArray(56240) { 'x'.code.toByte() }, legacyIcons.readBytes())
            assertArrayEquals(ByteArray(709) { 'x'.code.toByte() }, legacyTheme.readBytes())
            assertTrue(renamedLayout.exists())
            assertEquals("蓝狐狸", profile.getValue())
        } finally {
            profile.setValue(previousProfile)
            listOf(legacyLayout, legacyIcons, legacyTheme, renamedLayout).forEach { it.delete() }
        }
    }

    @Test fun retiredLegacyLayoutProfileMigratesToTheRenamedKit() {
        val profile = AppPrefs.getInstance().keyboard.textKeyboardLayoutProfile
        profile.setValue("蓝狐狸")
        UserConfigFiles.textKeyboardLayoutJson("蓝狐狸")?.delete()
        UserConfigFiles.textKeyboardLayoutJson("普蓝")!!.apply {
            parentFile?.mkdirs()
            writeText("{\"bundled\":true}")
        }
        ReflectionHelpers.callInstanceMethod<Unit>(
            BundledPresets, "ensureLayoutProfile",
            ClassParameter.from(Boolean::class.java, false)
        )
        assertEquals("普蓝", profile.getValue())
    }
}
