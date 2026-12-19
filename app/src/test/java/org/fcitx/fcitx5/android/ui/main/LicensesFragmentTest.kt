/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main

import android.os.Looper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.fcitx.fcitx5.android.FcitxApplication
import org.fcitx.fcitx5.android.ui.common.SettingsUiActivity
import org.fcitx.fcitx5.android.ui.main.settings.behavior.editor.EditorApplicationShadow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = FcitxApplication::class, shadows = [EditorApplicationShadow::class])
class LicensesFragmentTest {
    class HostActivity : SettingsUiActivity()

    private fun page(block: (HostActivity, LicensesFragment) -> Unit) {
        Robolectric.buildActivity(HostActivity::class.java).setup().use { controller ->
            val activity = controller.get()
            val fragment = LicensesFragment()
            activity.supportFragmentManager.beginTransaction()
                .replace(android.R.id.content, fragment).commitNow()
            shadowOf(Looper.getMainLooper()).idle()
            block(activity, fragment)
        }
    }

    private fun LicensesFragment.open(coordinate: String) {
        val screen = preferenceScreen
        val preference = (0 until screen.preferenceCount).map(screen::getPreference)
            .single { it.title.toString().startsWith("$coordinate:") }
        preference.performClick()
    }

    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog

    @Test fun desugaringShowsFullClasspathExceptionWithoutOpeningBrowser() = page { activity, fragment ->
        fragment.open("com.android.tools:desugar_jdk_libs")
        val text = dialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
        assertTrue(text.contains("Version 2, June 1991"))
        assertTrue(text.contains("\"CLASSPATH\" EXCEPTION TO THE GPL"))
        assertTrue(text.contains("permission to link this library with independent modules"))
        assertNull(shadowOf(activity).nextStartedActivity)
        dialog().dismiss()
    }

    @Test fun okhttpRetainsOriginalPublicSuffixNoticeAndSeparateMplText() = page { activity, fragment ->
        fragment.open("com.squareup.okhttp3:okhttp")
        val choices = dialog()
        val index = (0 until choices.listView.adapter.count).single {
            choices.listView.adapter.getItem(it).toString().endsWith("NOTICE")
        }
        choices.listView.performItemClick(null, index, index.toLong())
        val text = dialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
        assertTrue(text.contains("publicsuffixes.gz"))
        assertTrue(text.contains("Mozilla Public License, v. 2.0"))
        dialog().dismiss()
        choices.dismiss()
        fragment.open("okhttp/public-suffix-list")
        assertTrue(dialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
            .contains("Mozilla Public License Version 2.0"))
        assertNull(shadowOf(activity).nextStartedActivity)
        dialog().dismiss()
    }
}
