/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.core

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.fcitx.fcitx5.android.daemon.FcitxDaemon
import org.fcitx.fcitx5.android.ui.main.settings.behavior.UserDictionaryImportActivity
import org.fcitx.fcitx5.android.ui.main.settings.behavior.UserDictionaryImportViewModel
import org.fcitx.fcitx5.android.ui.main.settings.behavior.UserDictionaryImportViewModel.Phase
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

/** Uses only a newly created profile; restores the previous profile in finally. */
class UserDictionaryImportTest {
    @Test fun importsThroughThePageAndMergesWithExistingLearning(): Unit = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val owner = "UserDictionaryImport-${UUID.randomUUID()}"
        val profile = "userdb-test-${UUID.randomUUID()}"
        val connection = FcitxDaemon.connect(owner)
        var previous: String? = null
        val source = File.createTempFile("import-fixture-", ".userdb.txt", context.cacheDir)
        try {
            previous = connection.runOnReady {
                val current = getAddonSubConfig("rime", "profile-manager")["Current"].value
                setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(
                    RawConfig("Action", "create"), RawConfig("Name", profile))))
                current
            }
            val directory = File(context.getExternalFilesDir(null), "data/$profile")
            for (name in instrumentation.context.assets.list("smoke")!!) {
                instrumentation.context.assets.open("smoke/$name").use { input ->
                    File(directory, name).outputStream().use { output -> input.copyTo(output) }
                }
            }
            File(directory, "direct_smoke.schema.yaml").apply {
                writeText(readText().replace("enable_user_dict: false", "enable_user_dict: true"))
            }
            connection.runOnReady {
                setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(
                    RawConfig("Action", "switch"), RawConfig("Name", profile))))
                setCapFlags(CapabilityFlags.DefaultFlags)
                startInputSession(invalidateInputSession(), "userdb.import.test")
                sendKey('n', KeyState.Virtual.state); sendKey('i', KeyState.Virtual.state)
                val baseline = getCandidates(0, 10).map { it.text }
                assertEquals("你", baseline.first())
                assertTrue(selectGlobal(baseline.indexOf("泥")))
                sendKey('n', KeyState.Virtual.state); sendKey('i', KeyState.Virtual.state)
                assertEquals("泥", getCandidates(0, 10).first().text)
                sendKey("Escape", KeyState.Virtual.state)
            }
            source.writeText("""
                # Rime user dictionary
                #@/db_name	direct_smoke.userdb
                #@/db_type	userdb
                #@/user_id	import-fixture
                #@/tick	20
                ni 	拟	c=100 d=100 t=20
                hao 	导入测试	c=3 d=1 t=20
            """.trimIndent() + "\n")
            val first = instrumentation.startActivitySync(Intent(context, UserDictionaryImportActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as UserDictionaryImportActivity
            var page = first
            try {
                lateinit var model: UserDictionaryImportViewModel
                instrumentation.runOnMainSync {
                    model = ViewModelProvider(page)[UserDictionaryImportViewModel::class.java]
                    model.select(Uri.fromFile(source))
                }
                val ready = withTimeout(30_000) { model.state.first { !it.busy } }
                assertEquals(ready.error, Phase.READY, ready.phase)
                assertEquals("direct_smoke", ready.info?.dictionary)
                assertEquals(2, ready.info?.entries)
                instrumentation.waitForIdleSync()
                val screenshot = instrumentation.uiAutomation.takeScreenshot()
                assertNotNull(screenshot)
                val image = File(context.getExternalFilesDir(null), "userdb-import-ready.png")
                image.outputStream().use { screenshot!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
                screenshot!!.recycle()
                instrumentation.runOnMainSync { page.recreate() }
                withTimeout(10_000) {
                    while (page === first) {
                        instrumentation.runOnMainSync {
                            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                                .filterIsInstance<UserDictionaryImportActivity>().firstOrNull { it !== first }?.let { page = it }
                        }
                        delay(10)
                    }
                }
                instrumentation.runOnMainSync {
                    assertSame(model, ViewModelProvider(page)[UserDictionaryImportViewModel::class.java])
                    val buttons = arrayListOf<View>()
                    page.window.decorView.findViewsWithText(buttons, "导入词库", View.FIND_VIEWS_WITH_TEXT)
                    assertTrue(buttons.single { it is com.google.android.material.button.MaterialButton }.performClick())
                }
                val result = withTimeout(30_000) { model.state.first { !it.busy } }
                assertEquals(result.error, Phase.SUCCESS, result.phase)
                // Repeating the same snapshot must not duplicate its commit counts.
                instrumentation.runOnMainSync { model.select(Uri.fromFile(source)) }
                assertEquals(Phase.READY, withTimeout(30_000) { model.state.first { !it.busy } }.phase)
                instrumentation.runOnMainSync { model.importSnapshot() }
                val repeated = withTimeout(30_000) { model.state.first { !it.busy } }
                assertEquals(repeated.error, Phase.SUCCESS, repeated.phase)
            } finally { instrumentation.runOnMainSync { page.finish() } }
            val sync = connection.runOnReady {
                startInputSession(invalidateInputSession(), "userdb.import.verify")
                sendKey('n', KeyState.Virtual.state); sendKey('i', KeyState.Virtual.state)
                assertEquals("Imported learning must affect the active dictionary", "拟", getCandidates(0, 10).first().text)
                sendKey("Escape", KeyState.Virtual.state)
                File(checkNotNull(synchronizeUserDataAndGetDirectory()))
            }
            val snapshots = sync.walkTopDown().filter { it.name == "direct_smoke.userdb.txt" }.toList()
            assertEquals(1, snapshots.size)
            val text = snapshots.single().readText()
            assertTrue("Existing learning must survive import", text.contains("\t泥\t"))
            assertTrue(text.contains("\t拟\tc=100 "))
            assertTrue(text.contains("\t导入测试\tc=3 "))
        } finally {
            source.delete()
            try {
                previous?.let { prior ->
                    connection.runOnReady {
                        setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(
                            RawConfig("Action", "switch"), RawConfig("Name", prior))))
                        setAddonSubConfig("rime", "profile-manager", RawConfig(arrayOf(
                            RawConfig("Action", "delete"), RawConfig("Name", profile))))
                    }
                }
            } finally { FcitxDaemon.disconnect(owner) }
        }
    }
}
