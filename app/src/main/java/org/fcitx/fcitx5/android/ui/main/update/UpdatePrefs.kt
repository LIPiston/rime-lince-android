/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.update

import android.content.Context
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import java.security.MessageDigest
import timber.log.Timber

object UpdatePrefs {
    private const val KEY_MIRROR_RULES = "update_mirror_rules_v1"
    private const val KEY_SELECTED_MIRROR = "update_selected_mirror_v1"
    private const val KEY_HOSTS_CONFIG = "update_hosts_config_v1"
    private const val KEY_RELEASE_CACHE = "update_release_cache_v1"
    private const val KEY_LAST_AUTO_CHECK_AT = "update_last_auto_check_at_v1"
    private const val KEY_LAST_AUTO_CHECK_ATTEMPT_AT = "update_last_auto_check_attempt_at_v1"
    private const val KEY_IGNORED_RELEASE = "update_ignored_release_v1"

    val DEFAULT_GH_PROXY_MIRROR = MirrorRule(
        id = "builtin_gh_proxy_com",
        name = "gh-proxy.com",
        pattern = """^https://github\.com/""",
        replacement = "https://gh-proxy.com/https://github.com/"
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Serializable
    data class ReleaseRouteCache(val release: ReleaseInfo, val etag: String?)

    fun loadMirrorRules(context: Context): MutableList<MirrorRule> {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        if (!sp.contains(KEY_MIRROR_RULES)) {
            return mutableListOf(DEFAULT_GH_PROXY_MIRROR)
        }
        val raw = sp.getString(KEY_MIRROR_RULES, null).orEmpty()
        if (raw.isBlank()) return mutableListOf()
        return try {
            json.decodeFromString<List<MirrorRule>>(raw).toMutableList()
        } catch (t: Throwable) {
            Timber.w(t, "Failed to parse mirror rules preference")
            mutableListOf()
        }
    }

    fun saveMirrorRules(context: Context, rules: List<MirrorRule>) {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        sp.edit {
            putString(KEY_MIRROR_RULES, json.encodeToString(rules))
        }
    }

    fun newMirrorRule(name: String, pattern: String, replacement: String): MirrorRule {
        return MirrorRule(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            pattern = pattern.trim(),
            replacement = replacement.trim()
        )
    }

    fun loadSelectedMirrorId(context: Context): String? {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        if (sp.contains(KEY_SELECTED_MIRROR)) {
            return sp.getString(KEY_SELECTED_MIRROR, null)?.takeIf { it.isNotBlank() }
        }
        // Old versions represented an explicit direct choice by removing this key. A saved
        // update cache or rule list is evidence of an existing update setup: preserve
        // its old direct behavior rather than silently enabling a proxy. Resolve before the
        // first manifest fetch writes its cache, and persist the result for later offers.
        // An automatic attempt is recorded before the first request, so it cannot tell a
        // legacy choice apart from a fresh install's first automatic check.
        val existingSetup = listOf(KEY_MIRROR_RULES, KEY_RELEASE_CACHE).any(sp::contains)
        val selected = if (existingSetup) null else DEFAULT_GH_PROXY_MIRROR.id
        sp.edit { putString(KEY_SELECTED_MIRROR, selected.orEmpty()) }
        return selected
    }

    fun saveSelectedMirrorId(context: Context, id: String?) {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        sp.edit {
            // SharedPreferences removes null strings. Persist direct explicitly so a later
            // launch can distinguish a deliberate choice from the absence of a preference.
            putString(KEY_SELECTED_MIRROR, id.orEmpty())
        }
    }

    private val hostsLock = Any()

    fun loadHostsConfig(context: Context): HostsConfig = synchronized(hostsLock) {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        val raw = sp.getString(KEY_HOSTS_CONFIG, null).orEmpty()
        if (raw.isBlank()) return@synchronized HostsConfig()
        try {
            json.decodeFromString<HostsConfig>(raw)
        } catch (t: Throwable) {
            Timber.w(t, "Failed to parse hosts config preference")
            HostsConfig()
        }
    }

    fun saveHostsConfig(context: Context, config: HostsConfig) = synchronized(hostsLock) {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        sp.edit {
            putString(KEY_HOSTS_CONFIG, json.encodeToString(config))
        }
    }

    /** All hosts read/modify/write operations share one lock, including network completion. */
    fun updateHostsConfig(context: Context, transform: (HostsConfig) -> HostsConfig): HostsConfig =
        synchronized(hostsLock) {
            val current = loadHostsConfig(context)
            val next = transform(current)
            if (next != current) saveHostsConfig(context, next)
            next
        }

    internal fun beginHostsMappingUpdate(context: Context): HostsConfig =
        updateHostsConfig(context) { it.copy(mappingRequestId = UUID.randomUUID().toString()) }

    internal fun completeHostsMappingUpdate(
        context: Context, request: HostsConfig, mapping: Map<String, List<String>>, updatedAt: Long
    ): Boolean {
        var accepted = false
        updateHostsConfig(context) { current ->
            if (current.sourceUrl != request.sourceUrl || current.mappingRequestId != request.mappingRequestId) current
            else current.copy(mapping = mapping, updatedAt = updatedAt).also { accepted = true }
        }
        return accepted
    }

    fun loadReleaseCache(context: Context): ReleaseInfo? {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        val raw = sp.getString(KEY_RELEASE_CACHE, null).orEmpty()
        if (raw.isBlank()) return null
        return try {
            json.decodeFromString<ReleaseInfo>(raw)
        } catch (t: Throwable) {
            Timber.w(t, "Failed to parse release cache preference")
            null
        }
    }

    fun saveReleaseCache(context: Context, release: ReleaseInfo) {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        sp.edit {
            putString(KEY_RELEASE_CACHE, json.encodeToString(release))
        }
    }

    fun loadReleaseRouteCache(context: Context, routeUrl: String): ReleaseRouteCache? {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        val raw = sp.getString(releaseRouteCacheKey(routeUrl), null)?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { json.decodeFromString<ReleaseRouteCache>(raw) }.getOrNull()
    }

    fun saveReleaseRouteCache(context: Context, routeUrl: String, release: ReleaseInfo, etag: String?) {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        sp.edit {
            putString(releaseRouteCacheKey(routeUrl), json.encodeToString(ReleaseRouteCache(release, etag)))
        }
    }

    private fun releaseRouteCacheKey(routeUrl: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(routeUrl.toByteArray())
            .take(12).joinToString("") { "%02x".format(it) }
        return "update_release_route_cache_$digest"
    }

    fun loadLastAutoCheckAt(context: Context): Long {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        return sp.getLong(KEY_LAST_AUTO_CHECK_AT, 0L)
    }

    fun saveLastAutoCheckAt(context: Context, timestampMs: Long) {
        val sp = PreferenceManager.getDefaultSharedPreferences(context)
        sp.edit {
            putLong(KEY_LAST_AUTO_CHECK_AT, timestampMs)
        }
    }

    fun loadLastAutoCheckAttemptAt(context: Context): Long {
        return PreferenceManager.getDefaultSharedPreferences(context)
            .getLong(KEY_LAST_AUTO_CHECK_ATTEMPT_AT, 0L)
    }

    fun saveLastAutoCheckAttemptAt(context: Context, timestampMs: Long) {
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            putLong(KEY_LAST_AUTO_CHECK_ATTEMPT_AT, timestampMs)
        }
    }

    fun clearLastAutoCheckAttemptAt(context: Context, expectedTimestampMs: Long) {
        val preferences = PreferenceManager.getDefaultSharedPreferences(context)
        if (preferences.getLong(KEY_LAST_AUTO_CHECK_ATTEMPT_AT, 0L) != expectedTimestampMs) return
        preferences.edit { remove(KEY_LAST_AUTO_CHECK_ATTEMPT_AT) }
    }

    fun loadIgnoredRelease(context: Context): String? =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getString(KEY_IGNORED_RELEASE, null)?.takeIf { it.isNotBlank() }

    fun saveIgnoredRelease(context: Context, tagName: String?) {
        PreferenceManager.getDefaultSharedPreferences(context).edit {
            if (tagName.isNullOrBlank()) remove(KEY_IGNORED_RELEASE)
            else putString(KEY_IGNORED_RELEASE, tagName)
        }
    }
}
