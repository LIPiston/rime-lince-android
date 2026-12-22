/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import android.view.View
import android.view.inspector.WindowInspector
import android.widget.TextView
import androidx.navigation.fragment.NavHostFragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.data.prefs.AppPrefs
import org.fcitx.fcitx5.android.data.usage.CorrectionUsageRecorder
import org.fcitx.fcitx5.android.ui.main.settings.SettingsRoute
import org.junit.Assert.*
import org.junit.Test
import java.io.FileInputStream

/** Real Android coverage for consent, document cancellation and the bundled notices. */
@SdkSuppress(minSdkVersion = 29)
class HelpLinceSettingsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            onMain { ready = condition() }
            if (ready) return
            SystemClock.sleep(25)
        }
        fail(message)
    }
    private fun PreferenceGroup.entries() = (0 until preferenceCount).map(::getPreference)
    private fun PreferenceGroup.find(title: String): Preference = entries().firstOrNull { it.title == title }
        ?: entries().filterIsInstance<PreferenceGroup>().firstNotNullOfOrNull {
            runCatching { it.find(title) }.getOrNull()
        } ?: error("Missing preference: $title")
    private fun page(activity: MainActivity) =
        (activity.supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment)
            .childFragmentManager.primaryNavigationFragment as? PreferenceFragmentCompat
    private fun dialogView(id: Int): View = WindowInspector.getGlobalWindowViews().asReversed()
        .firstNotNullOf { it.findViewById<View>(id)?.takeIf(View::isShown) }
    private fun capture(name: String) {
        instrumentation.waitForIdleSync()
        instrumentation.uiAutomation.executeShellCommand("screencap -p /data/local/tmp/$name.png").use {
            FileInputStream(it.fileDescriptor).use { stream -> stream.readBytes() }
        }
    }
    private fun withPage(route: SettingsRoute, expected: Class<*>, block: (MainActivity) -> Unit) {
        val notification = AppPrefs.getInstance().internal.needNotifications
        val previous = notification.getValue()
        notification.setValue(false)
        val activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_RUN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_SETTINGS_ROUTE, route)) as MainActivity
        try {
            await("Page did not open: ${expected.simpleName}") { expected.isInstance(page(activity)) }
            instrumentation.waitForIdleSync()
            block(activity)
        } finally {
            onMain { activity.finish() }
            notification.setValue(previous)
        }
    }

    @Test fun assistanceRequiresConsentAndCancellingExportKeepsItDisabled() = runBlocking {
        val recorder = CorrectionUsageRecorder.get(context)
        await("Consent did not load") { recorder.consent.value.loaded }
        val previous = recorder.consent.value.enabled
        recorder.setEnabled(false)
        try {
            withPage(SettingsRoute.Developer, DeveloperFragment::class.java) { activity ->
                lateinit var enabled: SwitchPreferenceCompat
                onMain {
                    val group = page(activity)!!.preferenceScreen.find("帮帮猞猁") as PreferenceGroup
                    enabled = group.find(context.getString(R.string.correction_usage_enabled)) as SwitchPreferenceCompat
                    assertFalse(enabled.isChecked)
                    assertFalse(enabled.isPersistent)
                    group.find(context.getString(R.string.correction_usage_export))
                    group.find(context.getString(R.string.correction_usage_clear))
                }
                capture("help-lince-developer")
                onMain {
                    assertFalse(enabled.callChangeListener(true))
                    assertTrue((dialogView(android.R.id.message) as TextView).text.contains("私人内容"))
                    dialogView(android.R.id.button2).performClick()
                    assertFalse(enabled.isChecked)
                    assertFalse(recorder.consent.value.enabled)
                    enabled.callChangeListener(true)
                    dialogView(android.R.id.button1).performClick()
                }
                await("Confirmed opt-in must persist and update the switch") {
                    recorder.consent.value.enabled && enabled.isChecked && enabled.isEnabled
                }
                onMain { enabled.callChangeListener(false) }
                await("Disabling must persist") {
                    !recorder.consent.value.enabled && !enabled.isChecked && enabled.isEnabled
                }
                val monitor = instrumentation.addMonitor(IntentFilter(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addDataType("application/json")
                },
                    Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true)
                try {
                    onMain { page(activity)!!.findPreference<Preference>("correction_usage_export")!!.performClick() }
                    await("Export must open a document picker") { monitor.hits == 1 }
                    instrumentation.waitForIdleSync()
                    onMain {
                        assertFalse(enabled.isChecked)
                        assertFalse(recorder.consent.value.enabled)
                    }
                } finally { instrumentation.removeMonitor(monitor) }
            }
        } finally { recorder.setEnabled(previous) }
    }

    @Test fun aboutCreditsAndLicensePageRemainReadableOffline() {
        withPage(SettingsRoute.About, AboutFragment::class.java) { activity ->
            onMain {
                val group = page(activity)!!.preferenceScreen.find(context.getString(R.string.direct_rime_about_credits)) as PreferenceGroup
                for (title in listOf("CJIME", "CyIME", "清简 / qingjian", "CHIME · IJCAI 2011", "KNPTC", "ACL 2014 · 联合图模型"))
                    assertFalse(group.find(title).summary.isNullOrEmpty())
                group.find("完整致谢与参考说明").performClick()
                val text = (dialogView(android.R.id.message) as TextView).text.toString()
                assertTrue(text.contains("CHIME") && text.contains("KNPTC") && text.contains("CJIME"))
            }
            capture("help-lince-credits")
            onMain { dialogView(android.R.id.button1).performClick() }
        }
        withPage(SettingsRoute.License, LicensesFragment::class.java) { activity ->
            onMain {
                val entries = page(activity)!!.preferenceScreen.entries()
                assertTrue(entries.any { it.title.toString().startsWith("com.squareup.okhttp3:okhttp:") })
                entries.single { it.title.toString().startsWith("okhttp/public-suffix-list:") }.performClick()
                assertTrue((dialogView(android.R.id.message) as TextView).text.contains("Mozilla Public License Version 2.0"))
                dialogView(android.R.id.button1).performClick()
            }
        }
    }
}
