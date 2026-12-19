/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main

import com.google.android.material.dialog.MaterialAlertDialogBuilder

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.text.HtmlCompat
import androidx.lifecycle.lifecycleScope
import com.mikepenz.aboutlibraries.Libs
import com.mikepenz.aboutlibraries.entity.License
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.utils.addPreference

class LicensesFragment : PaddingPreferenceFragment() {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        lifecycleScope.launch {
            preferenceScreen = preferenceManager.createPreferenceScreen(requireContext()).apply {
                addPreference(R.string.project_resource_licenses, R.string.project_resource_licenses_summary) {
                    showBundledNotices()
                }
                addPreference(R.string.stroke_data_licenses, R.string.stroke_data_licenses_summary) {
                    val names = arrayOf("NOTICE.md", "LICENSE.rime-stroke", "COPYING.GPL-3.0", "stroke-order.tsv", "COPYING.project")
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.stroke_data_licenses)
                        .setItems(names) { _, index ->
                            val text = requireContext().assets.open("bundled/stroke-licenses/${names[index]}")
                                .bufferedReader().use { reader ->
                                    if (names[index] == "stroke-order.tsv") {
                                        reader.lineSequence().takeWhile { it.startsWith("#") }.joinToString("\n")
                                    } else reader.readText()
                                }
                            MaterialAlertDialogBuilder(requireContext())
                                .setTitle(names[index]).setMessage(text)
                                .setPositiveButton(android.R.string.ok, null).show()
                        }
                        .setPositiveButton(android.R.string.cancel, null).show()
                    true
                }
                val jsonString = resources.openRawResource(R.raw.aboutlibraries)
                    .bufferedReader()
                    .use { it.readText() }
                Libs.Builder()
                    .withJson(jsonString)
                    .build()
                    .libraries
                    .sortedBy {
                        if (it.tag == "native") it.uniqueId.uppercase() else it.uniqueId.lowercase()
                    }
                    .forEach {
                        addPreference(
                            title = "${it.uniqueId}:${it.artifactVersion}",
                            summary = it.licenses.joinToString { l -> l.spdxId ?: l.name }
                        ) {
                            showLicenseDialog(it.uniqueId, it.artifactVersion, it.licenses)
                        }
                    }
            }
        }
    }

    private fun showBundledNotices() {
        val assets = requireContext().assets
        fun files(path: String): List<String> {
            val children = assets.list(path).orEmpty()
            return if (children.isEmpty()) listOf(path)
            else children.flatMap { files("$path/$it") }
        }
        val paths = (listOf(
            "bundled/project-licenses", "bundled/rime-lince/licenses",
            "bundled/rime-sdk-licenses", "clearurls"
        ).flatMap { files(it) }.filter { !it.endsWith(".json") } +
            "bundled/symbols/emoji-search-LICENSE.txt").sorted()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.project_resource_licenses)
            .setItems(paths.map { it.removePrefix("bundled/") }.toTypedArray()) { _, index ->
                val text = assets.open(paths[index]).bufferedReader().use { it.readText() }
                val content = if (paths[index].endsWith(".html")) {
                    HtmlCompat.fromHtml(text, HtmlCompat.FROM_HTML_MODE_LEGACY)
                } else text
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(paths[index].substringAfterLast('/'))
                    .setMessage(content)
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            .setPositiveButton(android.R.string.cancel, null).show()
    }

    private fun showLicenseDialog(
        uniqueId: String,
        artifactVersion: String?,
        licenses: Set<License>
    ): Boolean {
        val licenseList = licenses.sortedBy { it.spdxId ?: it.name }
        val noticePaths = dependencyNoticePaths(uniqueId, artifactVersion)
        val choices = licenseList.map { it.spdxId ?: it.name } + noticePaths.map { it.substringAfterLast('/') }
        if (licenseList.size == 1 && noticePaths.isEmpty()) {
            showLicenseContent(licenseList.single())
        } else if (choices.isNotEmpty()) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(uniqueId)
                .setItems(choices.toTypedArray()) { _, index ->
                    if (index < licenseList.size) showLicenseContent(licenseList[index])
                    else showBundledNotice(noticePaths[index - licenseList.size])
                }
                .setPositiveButton(android.R.string.cancel, null)
                .show()
        }
        return true
    }

    private fun showLicenseContent(license: License) {
        val bundledContent = license.spdxId
            ?.takeIf { it.matches(Regex("[A-Za-z0-9.+-]+(?: WITH [A-Za-z0-9.+-]+)?")) }
            ?.let { id ->
                runCatching {
                    requireContext().assets.open("bundled/spdx-licenses/$id.txt")
                        .bufferedReader().use { it.readText() }
                }.getOrNull()
            }
        val content = bundledContent ?: license.licenseContent?.takeIf { it.isNotBlank() }
        if (content != null) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(license.spdxId ?: license.name)
                .setMessage(
                    if (bundledContent != null) content
                    else HtmlCompat.fromHtml(content, HtmlCompat.FROM_HTML_MODE_LEGACY)
                )
                .setPositiveButton(android.R.string.ok, null)
                .show()
        } else if (license.url?.isNotBlank() == true) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(license.url)))
        } else {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(license.spdxId ?: license.name)
                .setMessage(R.string.license_text_unavailable)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private fun dependencyNoticePaths(uniqueId: String, artifactVersion: String?): List<String> {
        val parts = uniqueId.split(':', limit = 2)
        if (parts.size != 2 || artifactVersion == null) return emptyList()
        val safePart = Regex("[^A-Za-z0-9_.+-]")
        val groupPath = parts[0].replace('.', '/')
        val artifactPath = parts[1].replace(safePart, "_")
        val versionPath = artifactVersion.replace(safePart, "_")
        val directory = "bundled/maven-licenses/$groupPath/$artifactPath/$versionPath"
        return requireContext().assets.list(directory).orEmpty()
            .filterNot { it == "manifest.json" }
            .sorted()
            .map { "$directory/$it" }
    }

    private fun showBundledNotice(path: String) {
        val text = requireContext().assets.open(path).bufferedReader().use { it.readText() }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(path.substringAfterLast('/'))
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

}
