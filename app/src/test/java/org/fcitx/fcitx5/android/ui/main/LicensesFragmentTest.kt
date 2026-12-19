/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main

import android.os.Looper
import android.content.Intent
import android.text.Spanned
import android.text.style.URLSpan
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
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog

    private fun clickLink(target: AlertDialog, label: String) {
        val view = target.findViewById<TextView>(android.R.id.message)!!
        val text = view.text as Spanned
        val span = text.getSpans(0, text.length, URLSpan::class.java).single {
            text.subSequence(text.getSpanStart(it), text.getSpanEnd(it)).toString() == label
        }
        span.onClick(view)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun clickLink(label: String) = clickLink(dialog(), label)

    @Test fun creditsNavigateToLocalLicenseAndFontOriginWithoutNetwork() = page { activity, fragment ->
        val preference = (0 until fragment.preferenceScreen.preferenceCount)
            .map(fragment.preferenceScreen::getPreference)
            .single { it.title.toString() == activity.getString(org.fcitx.fcitx5.android.R.string.project_resource_licenses) }
        preference.performClick()
        val choices = dialog()
        val index = (0 until choices.listView.adapter.count).single {
            choices.listView.adapter.getItem(it).toString() == "project-licenses/CREDITS.zh-CN.md"
        }
        choices.listView.performItemClick(null, index, index.toLong())
        shadowOf(Looper.getMainLooper()).idle()
        val credits = dialog()
        clickLink(credits, "根 LICENSE")
        assertTrue(dialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
            .contains("GNU LESSER GENERAL PUBLIC LICENSE"))
        dialog().dismiss()
        clickLink(credits, "继承及适配来源")
        assertTrue(dialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
            .contains("88a664d46ba82712d5457d86c037629c478b042c"))
        assertNull(shadowOf(activity).nextStartedActivity)
        dialog().dismiss()
        dialog().dismiss()
        choices.dismiss()
    }

    @Test fun clearUrlsLicenseAndSourceOnlyLinksHaveUsableDestinations() = page { activity, _ ->
        val viewer = LicenseNoticeViewer(activity)
        viewer.showAsset("clearurls/NOTICE.md")
        clickLink("LICENSE.LGPL-3.0.txt")
        assertTrue(dialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
            .contains("Version 3, 29 June 2007"))
        dialog().dismiss()
        dialog().dismiss()
        viewer.showAsset("bundled/project-licenses/branding-NOTICE.md")
        clickLink("lince-gemini-original.png")
        assertTrue(dialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
            .contains("branding/lince-gemini-original.png"))
        dialog().getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(dialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
            .contains("LIPiston/rime-lince-android"))
        assertNull(shadowOf(activity).nextStartedActivity)
        dialog().dismiss()
    }

    @Test fun authorAndSourceMetadataAreVisibleAndExternalLinksOpenOnlyOnClick() = page { activity, fragment ->
        val preference = (0 until fragment.preferenceScreen.preferenceCount)
            .map(fragment.preferenceScreen::getPreference)
            .single { it.title.toString().startsWith("com.squareup.okhttp3:okhttp:") }
        assertTrue(preference.summary.toString().contains("Square, Inc."))
        fragment.open("com.squareup.okhttp3:okhttp")
        dialog().getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val text = dialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
        assertTrue(text.contains("Square, Inc."))
        assertNull(shadowOf(activity).nextStartedActivity)
        clickLink("https://github.com/square/okhttp")
        val intent = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://github.com/square/okhttp", intent.dataString)
        dialog().dismiss()
    }

    @Test fun aboutPageExplainsActualAndroidSourceDelivery() = page { activity, _ ->
        val about = AboutFragment()
        activity.supportFragmentManager.beginTransaction()
            .replace(android.R.id.content, about).commitNow()
        val category = (0 until about.preferenceScreen.preferenceCount)
            .map(about.preferenceScreen::getPreference)
            .filterIsInstance<androidx.preference.PreferenceGroup>()
            .single { group -> (0 until group.preferenceCount).any {
                group.getPreference(it).title.toString() == "Android 修改源码"
            } }
        (0 until category.preferenceCount).map(category::getPreference)
            .single { it.title.toString() == "Android 修改源码" }.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(dialog().findViewById<TextView>(android.R.id.message)!!.text.toString()
            .contains("LIPiston/rime-lince-android"))
        assertNull(shadowOf(activity).nextStartedActivity)
        dialog().dismiss()
    }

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
