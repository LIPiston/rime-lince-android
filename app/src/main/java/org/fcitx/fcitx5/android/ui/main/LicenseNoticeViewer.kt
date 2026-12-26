/* SPDX-License-Identifier: LGPL-2.1-or-later */
package org.fcitx.fcitx5.android.ui.main

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.URLSpan
import android.text.util.Linkify
import android.view.View
import android.widget.TextView
import androidx.core.text.HtmlCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.fcitx.fcitx5.android.R

/** Offline notices with local asset navigation; third-party text files stay untouched. */
internal class LicenseNoticeViewer(private val context: Context) {
    fun showAsset(path: String) {
        val children = context.assets.list(path).orEmpty()
        if (children.isNotEmpty()) {
            MaterialAlertDialogBuilder(context)
                .setTitle(path.substringAfterLast('/'))
                .setItems(children) { _, index -> showAsset("$path/${children[index]}") }
                .setPositiveButton(android.R.string.cancel, null).show()
            return
        }
        val text = context.assets.open(path).bufferedReader().use { reader ->
            if (path.endsWith("/stroke-order.tsv")) {
                reader.lineSequence().takeWhile { it.startsWith("#") }.joinToString("\n")
            } else reader.readText()
        }
        showText(path.substringAfterLast('/'), text, path,
            markdown = path.endsWith(".md"), html = path.endsWith(".html"))
    }

    fun showText(
        title: String,
        text: String,
        assetPath: String? = null,
        markdown: Boolean = false,
        html: Boolean = false,
        onSources: (() -> Unit)? = null
    ) {
        val content = SpannableStringBuilder(
            if (html) HtmlCompat.fromHtml(text, HtmlCompat.FROM_HTML_MODE_LEGACY) else text
        )
        if (!html) Linkify.addLinks(content, Linkify.WEB_URLS)
        if (markdown) {
            // Render only inline links, preserving all other notice/license text.
            MARKDOWN_LINK.findAll(text).toList().asReversed().forEach { match ->
                val start = match.range.first
                val end = match.range.last + 1
                content.getSpans(start, end, URLSpan::class.java).forEach(content::removeSpan)
                val label = match.groupValues[1]
                content.replace(start, end, label)
                content.setSpan(URLSpan(match.groupValues[2]), start, start + label.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        content.getSpans(0, content.length, URLSpan::class.java).forEach { span ->
            val start = content.getSpanStart(span)
            val end = content.getSpanEnd(span)
            content.removeSpan(span)
            content.setSpan(object : URLSpan(span.url) {
                override fun onClick(widget: View) = openLink(assetPath, url)
            }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(title).setMessage(content)
            .setPositiveButton(android.R.string.ok, null)
        if (onSources != null) builder.setNeutralButton(R.string.license_authors_sources) { _, _ -> onSources() }
        builder.show().findViewById<TextView>(android.R.id.message)?.apply {
            setTextIsSelectable(true)
            movementMethod = LinkMovementMethod.getInstance()
            linksClickable = true
        }
    }

    fun openLink(base: String?, target: String) {
        val uri = Uri.parse(target)
        when (uri.scheme?.lowercase()) {
            "https", "http", "mailto" -> {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (_: ActivityNotFoundException) {
                    MaterialAlertDialogBuilder(context)
                        .setMessage(context.getString(R.string.license_no_link_handler, target))
                        .setPositiveButton(android.R.string.ok, null).show()
                }
            }
            "lince-source" -> {
                MaterialAlertDialogBuilder(context)
                    .setTitle(R.string.license_source_file)
                    .setMessage(context.getString(R.string.license_source_file_summary, uri.path.orEmpty().removePrefix("/")))
                    .setNeutralButton(R.string.license_source_delivery) { _, _ -> showAsset(SOURCE_DELIVERY) }
                    .setPositiveButton(android.R.string.ok, null).show()
            }
            null -> {
                val path = if (uri.path.isNullOrEmpty()) base else resolveAsset(base, uri.path.orEmpty())
                if (path != null) showAsset(path)
            }
        }
    }

    private fun resolveAsset(base: String?, target: String): String? {
        if (base == null || target.startsWith('/') || '\\' in target || ':' in target) return null
        val parts = mutableListOf<String>()
        for (part in (base.substringBeforeLast('/') + "/" + target).split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
                else -> parts.add(part)
            }
        }
        return parts.joinToString("/").takeIf {
            it.startsWith("bundled/") || it.startsWith("clearurls/") || it.startsWith("candidate-rerank/")
        }
    }

    companion object {
        const val PRIVACY_POLICY = "bundled/project-licenses/PRIVACY.zh-CN.md"
        const val SOURCE_DELIVERY = "bundled/project-licenses/SOURCE_DELIVERY.md"
        private val MARKDOWN_LINK = Regex("""(?<!!)\[([^\]\n]+)]\(([^)\s]+)\)""")
    }
}
