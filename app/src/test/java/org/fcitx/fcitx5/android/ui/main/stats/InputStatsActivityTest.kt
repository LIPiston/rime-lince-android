/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main.stats

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.core.FcitxAPI
import org.fcitx.fcitx5.android.core.FcitxImmediateState
import org.fcitx.fcitx5.android.core.RawConfig
import org.fcitx.fcitx5.android.daemon.FcitxConnection
import org.fcitx.fcitx5.android.testing.FcitxDaemonTestDelegate
import org.fcitx.fcitx5.android.testing.FcitxDaemonTestShadow
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.lang.reflect.Proxy
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [23, 35], application = FcitxApplication::class,
    shadows = [EditorApplicationShadow::class, FcitxDaemonTestShadow::class])
class InputStatsActivityTest {
    private fun texts(view: View): List<String> = buildList {
        if (view is TextView) add(view.text.toString())
        if (view is ViewGroup) repeat(view.childCount) { addAll(texts(view.getChildAt(it))) }
    }

    @Test fun dashboardReadsOnlyUvvAndUnavailableRefreshDropsOldValues() {
        val day = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE)
        var value = "lince-uvv-v1\nlince\t$day\t987\t3\t10\t20000\t80\t22000"
        val calls = mutableListOf<String>()
        val api = Proxy.newProxyInstance(FcitxAPI::class.java.classLoader, arrayOf(FcitxAPI::class.java)) { _, method, args ->
            check(method.name == "getAddonSubConfig") { method.name }
            assertEquals("rime", args!![0]); assertEquals("lince-statistics", args[1])
            calls += method.name
            RawConfig(arrayOf(RawConfig("Snapshot", value), RawConfig("Profile", "test-profile")))
        } as FcitxAPI
        var disconnects = 0
        FcitxDaemonTestShadow.install(object : FcitxDaemonTestDelegate {
            override fun connect(name: String) = object : FcitxConnection {
                override fun <T> runImmediately(block: FcitxImmediateState.() -> T): T = error("No unowned reads")
                override suspend fun <T> runOnReady(block: suspend FcitxAPI.() -> T): T = block(api)
                override fun runIfReady(block: suspend FcitxAPI.() -> Unit) = error("No background writes")
                override val lifecycleScope = CoroutineScope(Dispatchers.Unconfined)
            }
            override fun disconnect(name: String) { disconnects++ }
        })
        val controller = Robolectric.buildActivity(InputStatsActivity::class.java).create().start().visible()
        val activity = controller.get()
        fun waitFor(title: String) {
            val end = System.nanoTime() + 5_000_000_000L
            while (title !in texts(activity.findViewById(android.R.id.content)) && System.nanoTime() < end) {
                shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(5)
            }
            assertTrue(title, title in texts(activity.findViewById(android.R.id.content)))
        }
        try {
            waitFor(activity.getString(R.string.stats_overview))
            assertTrue("987" in texts(activity.findViewById(android.R.id.content)))
            value = ""
            ReflectionHelpers.callInstanceMethod<Unit>(activity, "refresh")
            waitFor(activity.getString(R.string.stats_unavailable))
            assertFalse("987" in texts(activity.findViewById(android.R.id.content)))
            assertEquals(2, calls.size)
        } finally {
            controller.stop().destroy()
            assertEquals(1, disconnects)
            FcitxDaemonTestShadow.reset()
        }
    }
}
