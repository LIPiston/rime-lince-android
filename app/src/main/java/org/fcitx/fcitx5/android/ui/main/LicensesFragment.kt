/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2021-2023 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main

import com.google.android.material.dialog.MaterialAlertDialogBuilder

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import com.mikepenz.aboutlibraries.Libs
import com.mikepenz.aboutlibraries.entity.License
import com.mikepenz.aboutlibraries.entity.Library
import kotlinx.coroutines.launch
import org.fcitx.fcitx5.android.R
import org.fcitx.fcitx5.android.ui.common.PaddingPreferenceFragment
import org.fcitx.fcitx5.android.utils.addPreference

class LicensesFragment : PaddingPreferenceFragment() {
    private val viewer get() = LicenseNoticeViewer(requireContext())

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
                            viewer.showAsset("bundled/stroke-licenses/${names[index]}")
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
                            summary = listOf(it.licenses.joinToString { l -> l.spdxId ?: l.name },
                                it.developers.mapNotNull { developer -> developer.name }.joinToString())
                                .filter { value -> value.isNotBlank() }.joinToString("\n")
                        ) {
                            showLicenseDialog(it)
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
                viewer.showAsset(paths[index])
            }
            .setPositiveButton(android.R.string.cancel, null).show()
    }

    private fun showLicenseDialog(library: Library): Boolean {
        val licenseList = library.licenses.sortedBy { it.spdxId ?: it.name }
        val noticePaths = dependencyNoticePaths(library.uniqueId, library.artifactVersion)
        val choices = licenseList.map { it.spdxId ?: it.name } + noticePaths.map { it.substringAfterLast('/') }
        if (licenseList.size == 1 && noticePaths.isEmpty()) {
            showLicenseContent(licenseList.single(), library)
        } else if (choices.isNotEmpty()) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(library.uniqueId)
                .setItems(choices.toTypedArray()) { _, index ->
                    if (index < licenseList.size) showLicenseContent(licenseList[index], library)
                    else viewer.showAsset(noticePaths[index - licenseList.size])
                }
                .setNeutralButton(R.string.license_authors_sources) { _, _ -> showSources(library) }
                .setPositiveButton(android.R.string.cancel, null)
                .show()
        }
        return true
    }

    private fun showSources(library: Library) {
        val text = buildList {
            add("${library.uniqueId}:${library.artifactVersion.orEmpty()}")
            addAll(library.developers.mapNotNull { it.name })
            library.website?.takeIf { it.isNotBlank() }?.let(::add)
            library.scm?.url?.takeIf { it.isNotBlank() }?.let(::add)
        }.distinct().joinToString("\n\n")
        viewer.showText(getString(R.string.license_authors_sources), text)
    }

    private fun showLicenseContent(license: License, library: Library) {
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
            viewer.showText(license.spdxId ?: license.name, content,
                html = bundledContent == null, onSources = { showSources(library) })
        } else if (license.url?.isNotBlank() == true) {
            viewer.openLink(null, license.url!!)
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

}
