/*
 * SPDX-License-Identifier: LGPL-2.1-or-later
 * SPDX-FileCopyrightText: Copyright 2026 Fcitx5 for Android Contributors
 */
package org.fcitx.fcitx5.android.ui.main.update

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Dns
import okhttp3.Callback
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.fcitx.fcitx5.android.utils.Const
import java.io.IOException
import java.net.InetAddress
import java.net.URL
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import timber.log.Timber

object UpdateRepository {
    internal const val USER_AGENT = "rime-lince-android-update"
    const val VERSION_MANIFEST_FILENAME = "version.json"
    private const val RELEASE_CACHE_TTL_MS = 2 * 60 * 1000L
    const val WEEKLY_CHECK_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000L

    fun versionManifestUrl(repoUrl: String = Const.githubRepo): String =
        "${repoUrl.trimEnd('/')}/releases/latest/download/$VERSION_MANIFEST_FILENAME"

    fun shouldRunWeeklyCheck(lastCheckAtMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (lastCheckAtMs <= 0L) return true
        val elapsed = nowMs - lastCheckAtMs
        return elapsed < 0L || elapsed >= WEEKLY_CHECK_INTERVAL_MS
    }

    class NoStableReleaseException : IOException("No stable release published yet")

    private data class ManifestResult(
        val release: ReleaseInfo,
        val etag: String?,
        val fromNotModified: Boolean,
        val routeUrl: String
    )
    private sealed interface RouteResult<out T> {
        data class Success<T>(val value: T) : RouteResult<T>
        data class Failure(val error: Throwable) : RouteResult<Nothing>
    }

    private val json = Json {
        ignoreUnknownKeys = true
    }
    @Volatile
    private var cachedReleaseInfo: ReleaseInfo? = null
    @Volatile
    private var cachedReleaseAt: Long = 0L

    private fun invalidateReleaseCache() {
        cachedReleaseInfo = null
        cachedReleaseAt = 0L
    }

    internal fun parseLatestReleaseJson(body: String): ReleaseInfo {
        val obj = json.parseToJsonElement(body).jsonObject
        val tagName = obj["tagName"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (obj["draft"]?.jsonPrimitive?.booleanOrNull == true ||
            obj["prerelease"]?.jsonPrimitive?.booleanOrNull == true ||
            !isStableReleaseTag(tagName)
        ) {
            throw NoStableReleaseException()
        }
        val assets = obj["assets"]?.jsonArray.orEmpty().mapNotNull { item ->
            val o = item.jsonObject
            val name = o["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val link = o["browserDownloadUrl"]?.jsonPrimitive?.contentOrNull
                ?: return@mapNotNull null
            val size = o["sizeBytes"]?.jsonPrimitive?.longOrNull ?: 0L
            val sha256 = o["sha256"]?.jsonPrimitive?.contentOrNull
                ?.trim()
                ?.lowercase()
                ?.takeIf { it.isNotEmpty() }
            ReleaseAsset(
                name = name,
                browserDownloadUrl = link,
                sizeBytes = size,
                sha256 = sha256
            )
        }
        val publishedAt = obj["publishedAt"]?.jsonPrimitive?.longOrNull
        return ReleaseInfo(
            tagName = tagName,
            releaseName = obj["releaseName"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            releaseBody = obj["releaseBody"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            assets = assets,
            publishedAt = publishedAt
        )
    }

    suspend fun fetchLatestRelease(
        context: Context,
        forceRefresh: Boolean = false,
        allowStaleCache: Boolean = true
    ): ReleaseInfo {
        check(Const.appUpdatesEnabled) { "此本地版本尚未配置 Android 发行仓库，请通过维护者提供的同签名安装包升级" }
        if (!forceRefresh) {
            val cached = cachedReleaseInfo
            val age = System.currentTimeMillis() - cachedReleaseAt
            if (cached != null && age in 0 until RELEASE_CACHE_TTL_MS) {
                return cached
            }
        }
        return withContext(Dispatchers.IO) {
            val rawUrl = versionManifestUrl(Const.githubRepo)
            val selectedMirrorId = UpdatePrefs.loadSelectedMirrorId(context)
            val mirrors = UpdatePrefs.loadMirrorRules(context)
            val selectedMirror = selectedMirrorId?.let { id -> mirrors.firstOrNull { it.id == id } }
                ?: mirrors.firstOrNull()
                ?: UpdatePrefs.DEFAULT_GH_PROXY_MIRROR
            val mirrorUrl = runCatching { applyMirror(rawUrl, selectedMirror) }.getOrDefault(
                applyMirror(rawUrl, UpdatePrefs.DEFAULT_GH_PROXY_MIRROR)
            )
            val alternateUrl = mirrorUrl.takeIf { it != rawUrl }
                ?: applyMirror(rawUrl, UpdatePrefs.DEFAULT_GH_PROXY_MIRROR)
            val persistedCache = UpdatePrefs.loadReleaseCache(context)
            val routeCaches = if (persistedCache != null) mapOf(
                rawUrl to UpdatePrefs.loadReleaseRouteCache(context, rawUrl),
                alternateUrl to UpdatePrefs.loadReleaseRouteCache(context, alternateUrl)
            ) else emptyMap()
            try {
                val winning = fastestManifest(context, rawUrl, alternateUrl, persistedCache, routeCaches)
                val release = persistedCache?.takeIf { UpdateRepository.isNewerVersion(it.tagName, winning.release.tagName) }
                    ?: winning.release
                cachedReleaseInfo = release
                cachedReleaseAt = System.currentTimeMillis()
                if (!winning.fromNotModified) {
                    UpdatePrefs.saveReleaseCache(context, release)
                    UpdatePrefs.saveReleaseRouteCache(context, winning.routeUrl, winning.release, winning.etag)
                }
                if (winning.fromNotModified && release != persistedCache) UpdatePrefs.saveReleaseCache(context, release)
                return@withContext release
            } catch (e: NoStableReleaseException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val cached = persistedCache ?: UpdatePrefs.loadReleaseCache(context)
                if (allowStaleCache && cached != null) {
                    Timber.w(t, "Failed to fetch version manifest, falling back to cached release info")
                    cachedReleaseInfo = cached
                    cachedReleaseAt = System.currentTimeMillis()
                    return@withContext cached
                }
                throw t
            }
        }
    }

    /** Return the first valid body or cache-backed 304 and cancel the other route immediately. */
    private suspend fun fastestManifest(
        context: Context,
        directUrl: String,
        mirrorUrl: String,
        persistedCache: ReleaseInfo?,
        routeCaches: Map<String, UpdatePrefs.ReleaseRouteCache?>
    ): ManifestResult = coroutineScope {
        val client = httpClientWithConfiguredHosts(context)
        val routes = listOf(directUrl, mirrorUrl).distinct()
        if (routes.size < 2) throw IOException("Direct and mirror update routes are identical")
        raceManifestRoutes(routes.map { url -> suspend {
            fetchManifestRoute(client, url, routeCaches[url], persistedCache)
        } })
    }

    internal suspend fun <T> raceManifestRoutes(routes: List<suspend () -> T>): T = coroutineScope {
        require(routes.size >= 2) { "At least two manifest routes are required" }
        val results = Channel<RouteResult<T>>(capacity = routes.size)
        val jobs = routes.map { fetch ->
            launch {
                try {
                    results.send(RouteResult.Success(fetch()))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Throwable) {
                    results.send(RouteResult.Failure(failure))
                }
            }
        }
        val failures = mutableListOf<Throwable>()
        try {
            repeat(routes.size) {
                when (val result = results.receive()) {
                    is RouteResult.Success -> return@coroutineScope result.value
                    is RouteResult.Failure -> failures += result.error
                }
            }
            val failure = failures.firstOrNull { it !is NoStableReleaseException }
                ?: failures.firstOrNull()
                ?: IOException("Both update manifest routes failed")
            failures.filterNot { it === failure }.forEach(failure::addSuppressed)
            throw failure
        } finally {
            jobs.forEach { it.cancel() }
            results.close()
        }
    }

    private suspend fun fetchManifestRoute(
        client: OkHttpClient,
        url: String,
        routeCache: UpdatePrefs.ReleaseRouteCache?,
        persistedCache: ReleaseInfo?
    ): ManifestResult = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder()
            .url(url)
            .addHeader("Accept", "application/json")
            .addHeader("User-Agent", USER_AGENT)
            .apply { routeCache?.etag?.let { addHeader("If-None-Match", it) } }
            .build()
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val result = response.use { reply ->
                        if (reply.code == 304) {
                            val cached = routeCache?.release ?: throw IOException("Manifest returned 304 without a route cache")
                            val effective = persistedCache?.takeIf { isNewerVersion(it.tagName, cached.tagName) } ?: cached
                            ManifestResult(effective, routeCache.etag, fromNotModified = true, routeUrl = url)
                        } else {
                            if (reply.code == 404) throw NoStableReleaseException()
                            if (!reply.isSuccessful) throw IOException("Version manifest request failed: ${reply.code}")
                            val body = reply.body?.string()
                                ?: throw IOException("Version manifest response body is empty")
                            ManifestResult(parseLatestReleaseJson(body), reply.header("ETag"), fromNotModified = false,
                                routeUrl = url)
                        }
                    }
                    if (continuation.isActive) continuation.resume(result)
                } catch (failure: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(failure)
                }
            }
        })
    }

    suspend fun updateHostsMapping(context: Context): Int = withContext(Dispatchers.IO) {
        val config = UpdatePrefs.beginHostsMappingUpdate(context)
        // Require https and a well-formed URL: OkHttp's url() throws IllegalArgumentException
        // on a scheme-less string, and this response rewrites DNS for update downloads, so it
        // must not travel in the clear.
        if (!config.sourceUrl.trim().startsWith("https://")) {
            throw IOException("Hosts source URL must be an https:// URL")
        }
        val request = Request.Builder()
            .url(config.sourceUrl.trim())
            .addHeader("User-Agent", USER_AGENT)
            .build()
        sharedClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Hosts source request failed: ${response.code}")
            }
            val body = response.body?.string()
                ?: throw IOException("Hosts source response body is empty")
            val mapping = parseHostsMapping(body)
            if (!UpdatePrefs.completeHostsMappingUpdate(context, config, mapping, System.currentTimeMillis())) {
                throw IOException("Hosts source or refresh request changed while downloading")
            }
            invalidateReleaseCache()
            return@withContext mapping.size
        }
    }

    fun saveHostsSource(context: Context, sourceUrl: String) {
        val trimmed = sourceUrl.trim()
        var changed = false
        UpdatePrefs.updateHostsConfig(context) { config ->
            if (trimmed == config.sourceUrl) config else {
                changed = true
                config.copy(sourceUrl = trimmed, mapping = emptyMap(), updatedAt = 0L,
                    mappingRequestId = java.util.UUID.randomUUID().toString())
            }
        }
        if (changed) invalidateReleaseCache()
    }

    fun saveHostsEnabled(context: Context, enabled: Boolean) {
        var changed = false
        UpdatePrefs.updateHostsConfig(context) { config ->
            if (enabled == config.enabled) config else config.copy(enabled = enabled).also { changed = true }
        }
        if (changed) invalidateReleaseCache()
    }

    /**
     * Persist both hosts settings in one write, invalidating the release cache at most once.
     * A no-op when nothing changed, so leaving the settings screen does not force the next
     * update check to re-hit the GitHub API (anonymous rate limit is 60 requests/hour).
     */
    fun saveHostsSettings(context: Context, enabled: Boolean, sourceUrl: String) {
        val trimmed = sourceUrl.trim()
        var changed = false
        UpdatePrefs.updateHostsConfig(context) { config ->
            val newSource = if (trimmed.isEmpty()) config.sourceUrl else trimmed
            if (enabled == config.enabled && newSource == config.sourceUrl) config else {
                changed = true
                if (newSource == config.sourceUrl) config.copy(enabled = enabled)
                else config.copy(enabled = enabled, sourceUrl = newSource, mapping = emptyMap(), updatedAt = 0L,
                    mappingRequestId = java.util.UUID.randomUUID().toString())
            }
        }
        if (changed) invalidateReleaseCache()
    }

    /** True when [url] is a syntactically valid absolute http(s) URL. */
    fun isValidHttpUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false
        return runCatching { URL(trimmed).host.isNotBlank() }.getOrDefault(false)
    }

    fun applyMirror(rawUrl: String, mirror: MirrorRule?): String {
        if (mirror == null) return rawUrl
        return Regex(mirror.pattern).replace(rawUrl, mirror.replacement)
    }

    /** Upper bound for a mirror pattern, to limit catastrophic-backtracking blowups. */
    const val MAX_MIRROR_PATTERN_LENGTH = 256

    /** A representative URL used to smoke-test a mirror rule before it is saved. */
    const val MIRROR_VALIDATION_SAMPLE_URL =
        "https://github.com/owner/repo/releases/download/v1.2.3/app-arm64-v8a-release.apk"

    /**
     * Outcome of validating a user-entered mirror rule. Compiling the pattern is not
     * enough: [Regex.replace] resolves group references in the replacement lazily, so an
     * illegal reference (`$1` with no capturing group) or a trailing backslash only blows
     * up at download time — as IndexOutOfBoundsException / IllegalArgumentException, which
     * a `catch (PatternSyntaxException)` cannot intercept.
     */
    enum class MirrorRuleValidation { VALID, PATTERN_INVALID, REPLACEMENT_INVALID }

    fun validateMirrorRule(
        pattern: String,
        replacement: String,
        sampleUrl: String = MIRROR_VALIDATION_SAMPLE_URL
    ): MirrorRuleValidation {
        if (pattern.length > MAX_MIRROR_PATTERN_LENGTH) return MirrorRuleValidation.PATTERN_INVALID
        val regex = try {
            Regex(pattern)
        } catch (_: Throwable) {
            return MirrorRuleValidation.PATTERN_INVALID
        }
        return try {
            regex.replace(sampleUrl, replacement)
            MirrorRuleValidation.VALID
        } catch (_: Throwable) {
            MirrorRuleValidation.REPLACEMENT_INVALID
        }
    }

    fun isHostsEnabled(context: Context): Boolean {
        return UpdatePrefs.loadHostsConfig(context).enabled
    }

    fun httpClientWithConfiguredHosts(context: Context): OkHttpClient {
        val hosts = UpdatePrefs.loadHostsConfig(context)
        val mapping = if (hosts.enabled) hosts.mapping else emptyMap()
        return clientWithHosts(mapping)
    }

    /** Compare stable semantic versions only; timestamps cannot promote an unknown tag. */
    @Suppress("UNUSED_PARAMETER")
    fun isNewerVersion(
        latestTag: String,
        currentVersion: String,
        publishedAtMs: Long? = null,
        buildTimeMs: Long? = null,
        fallbackVersionSource: String? = null
    ): Boolean {
        val latest = if (latestTag.isBlank()) parseStableVersion(fallbackVersionSource.orEmpty())
        else parseStableTag(latestTag)
        val current = parseCurrentVersion(currentVersion) ?: return false
        latest ?: return false
        val maxSize = maxOf(latest.size, current.numbers.size)
        for (i in 0 until maxSize) {
            val l = latest.getOrElse(i) { 0 }
            val c = current.numbers.getOrElse(i) { 0 }
            if (l > c) return true
            if (l < c) return false
        }
        return current.preRelease
    }

    private data class CurrentVersion(val numbers: List<Int>, val preRelease: Boolean)
    private val stableTagRegex = Regex("""^v?((?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)(?:-hotfix\.[1-9]\d*)?)$""", RegexOption.IGNORE_CASE)
    private val stableVersionInTextRegex = Regex("""(?<![0-9])v?((?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)(?:-hotfix\.[1-9]\d*)?)(?![0-9])""", RegexOption.IGNORE_CASE)
    private val currentVersionRegex = Regex(
        """^v?((?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)(?:-hotfix\.[1-9]\d*)?)(?:-(alpha|beta|rc)\.[1-9]\d*)?(?:[-+].*)?$""",
        RegexOption.IGNORE_CASE
    )

    private fun isStableReleaseTag(tag: String): Boolean = stableTagRegex.matches(tag.trim())

    private fun parseStableVersion(value: String): List<Int>? {
        val version = stableTagRegex.matchEntire(value.trim())?.groupValues?.getOrNull(1)
            ?: stableVersionInTextRegex.find(value)?.groupValues?.getOrNull(1)
            ?: return null
        val numbers = Regex("""\d+""").findAll(version).mapNotNull { it.value.toIntOrNull() }.toList()
        return numbers.takeIf { it.size == 3 || it.size == 4 }
    }

    private fun parseStableTag(value: String): List<Int>? =
        stableTagRegex.matchEntire(value.trim())?.groupValues?.getOrNull(1)?.let(::parseNumbers)

    private fun parseCurrentVersion(value: String): CurrentVersion? {
        val match = currentVersionRegex.matchEntire(value.trim()) ?: return null
        val numbers = parseNumbers(match.groupValues[1]) ?: return null
        return CurrentVersion(numbers, preRelease = match.groupValues[2].isNotEmpty())
    }

    private fun parseNumbers(value: String): List<Int>? {
        val numbers = Regex("""\d+""").findAll(value).mapNotNull { it.value.toIntOrNull() }.toList()
        return numbers.takeIf { it.size == 3 || it.size == 4 }
    }

    private fun parseHostsMapping(content: String): Map<String, List<String>> {
        val map = linkedMapOf<String, MutableList<String>>()
        content.lineSequence().forEach { line ->
            val stripped = line.substringBefore('#').trim()
            if (stripped.isBlank()) return@forEach
            val parts = stripped.split(Regex("\\s+")).filter { it.isNotBlank() }
            if (parts.size < 2) return@forEach
            val ip = parts[0]
            parts.drop(1).forEach { host ->
                val list = map.getOrPut(host) { mutableListOf() }
                if (ip !in list) list += ip
            }
        }
        return map
    }

    /**
     * Base client shared by every request from this object, so the connection pool and
     * dispatcher thread pool are reused instead of rebuilt per call.
     */
    private val sharedClient: OkHttpClient by lazy { OkHttpClient() }

    private fun clientWithHosts(mapping: Map<String, List<String>>): OkHttpClient {
        // No custom mapping: reuse the shared client as-is.
        if (mapping.isEmpty()) return sharedClient
        // newBuilder() keeps the shared connection pool and dispatcher.
        return sharedClient.newBuilder()
            .dns(UpdateHostsDns(mapping))
            .build()
    }

    private class UpdateHostsDns(
        private val mapping: Map<String, List<String>>
    ) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val configured = mapping[hostname].orEmpty()
            if (configured.isEmpty()) {
                return Dns.SYSTEM.lookup(hostname)
            }
            return configured.map { ip -> InetAddress.getByName(ip) }
        }
    }
}
