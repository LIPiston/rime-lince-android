package org.fcitx.fcitx5.android.clipboardsync

import android.app.Service
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import org.fcitx.fcitx5.android.data.clipboard.db.ClipboardEntry
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PersistableBundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import org.fcitx.fcitx5.android.BuildConfig
import org.fcitx.fcitx5.android.R
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.preference.PreferenceManager
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.fcitx.fcitx5.android.common.ClipboardMetadata
import org.fcitx.fcitx5.android.common.ipc.FcitxRemoteConnection
import org.fcitx.fcitx5.android.common.ipc.IClipboardEntryTransformer
import org.fcitx.fcitx5.android.common.ipc.bindFcitxRemoteService
import org.fcitx.fcitx5.android.data.clipboard.HostClipboardFilter
import org.fcitx.fcitx5.android.clipboardsync.ui.ClipboardSyncSettingsActivity
import org.fcitx.fcitx5.android.clipboardsync.network.ClipboardData
import org.fcitx.fcitx5.android.clipboardsync.network.HashUtils
import org.fcitx.fcitx5.android.clipboardsync.network.SyncClient
import org.fcitx.fcitx5.android.clipboardsync.service.QuickSyncTileService
import org.fcitx.fcitx5.android.clipboardsync.ui.ClipboardCaptureActivity
import org.fcitx.fcitx5.android.clipboardsync.ui.StoragePathUtils
import org.fcitx.fcitx5.android.utils.userManager
import java.io.IOException
import android.provider.OpenableColumns
import java.util.Locale

class MainService : Service() {

    companion object {
        private const val TAG = "FcitxClipboardSync"
        private const val PREF_QUICK_SYNC = "quick_sync"
        private const val DEFAULT_QUICK_SYNC_ENABLED = false
        private const val PREF_SCREENSHOT_SYNC = "screenshot_sync"
        private const val PREF_QUICK_SYNC_UNREACHABLE = "quick_sync_unreachable"
        private const val PREF_IME_SYNC_ACTIVE = "ime_sync_active"
        private const val PREF_SYNC_INTERVAL = "sync_interval"
        private const val PREF_USERNAME = "username"
        private const val PREF_PASSWORD = "password"
        private val CONNECTIVITY_RETRY_DELAYS_MS = longArrayOf(3_000L, 10_000L, 30_000L)
        private const val HEALTH_CHECK_MS = 30_000L
        /**
         * Poll interval while the screen is on but no text field is focused (see C17).
         *
         * Between the normal interval and the screen-off one: sync keeps working after the
         * keyboard closes, without polling at typing frequency all day. 10s was still ~360
         * requests an hour with nobody typing, so this sits closer to the screen-off cadence;
         * a real keystroke drops back to the user's own interval via RuntimeMode.NORMAL.
         */
        private const val IME_IDLE_POLL_INTERVAL_SECONDS = 30L

        /**
         * Hard cap on an incoming binary clipboard payload (see A9).
         *
         * Applies regardless of the user's receive filter: the whole payload passes through
         * memory, so an unbounded one is an OOM in the IME process.
         */
        private const val MAX_INCOMING_BINARY_BYTES = 32L * 1024 * 1024
        private const val SCREEN_OFF_POLL_INTERVAL_SECONDS = 15L
        private const val POWER_SAVE_POLL_INTERVAL_SECONDS = 30L
        private const val AGGRESSIVE_POLL_INTERVAL_SECONDS = 60L
        private const val SCREEN_OFF_HEALTH_CHECK_MS = 60_000L
        private const val POWER_SAVE_HEALTH_CHECK_MS = 120_000L
        private const val AGGRESSIVE_HEALTH_CHECK_MS = 180_000L
        private const val NETWORK_RECONNECT_DEBOUNCE_MS = 2_000L
        private const val NOTIFICATION_CHANNEL_ID = "clipboard-sync-keepalive"
        private const val NOTIFICATION_ID = 1302
        private const val ACTION_START_SYNC = "org.fcitx.fcitx5.android.clipboardsync.action.START"
        private const val ACTION_RECONNECT_SYNC = "org.fcitx.fcitx5.android.clipboardsync.action.RECONNECT"
        private const val ACTION_PAUSE_SYNC = "org.fcitx.fcitx5.android.clipboardsync.action.PAUSE"
        private const val ACTION_INGEST_CAPTURED_CLIPBOARD = "org.fcitx.fcitx5.android.clipboardsync.action.INGEST_CAPTURED_CLIPBOARD"
        private const val ACTION_SUPPRESS_REMOTE_CLIPBOARD =
            "org.fcitx.fcitx5.android.clipboardsync.action.SUPPRESS_REMOTE_CLIPBOARD"
        private const val EXTRA_START_REASON = "start_reason"
        private const val EXTRA_FORCE_ENABLE_SYNC = "force_enable_sync"
        private const val EXTRA_CAPTURED_CLIPBOARD_CONTENT = "captured_clipboard_content"
        private const val EXTRA_SUPPRESSED_REMOTE_ITEMS = "suppressed_remote_items"
        private const val PREF_PENDING_UPLOADS = "pending_uploads"
        private const val PREF_REMOTE_REVISIONS = "remote_revisions"
        private const val PREF_LAST_SYNCED_CONTENT = "last_synced_content"
        private const val PREF_SUPPRESSED_REMOTE_ITEMS = "suppressed_remote_items"
        private const val PREF_RECENT_UPLOADED_FILES = "recent_uploaded_files"
        private const val MAX_PENDING_UPLOADS = 50
        private const val MAX_SUPPRESSED_REMOTE_ITEMS = 256
        private const val MAX_RECENT_UPLOADED_FILES = 64
        private const val RECENT_UPLOADED_FILE_TTL_MS = 10 * 60 * 1000L

        /** Keys moved from the default SharedPreferences into [SyncStateStore]. */
        private val MIGRATED_STATE_KEYS = listOf(
            PREF_PENDING_UPLOADS,
            PREF_REMOTE_REVISIONS,
            PREF_LAST_SYNCED_CONTENT,
            PREF_SUPPRESSED_REMOTE_ITEMS,
            PREF_RECENT_UPLOADED_FILES
        )

        private fun isCredentialStorageUnlocked(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return true
            return context.userManager.isUserUnlocked
        }

        private fun defaultSharedPreferencesOrNull(context: Context): SharedPreferences? {
            return try {
                PreferenceManager.getDefaultSharedPreferences(context).also(SyncServerPreferences::migrate)
            } catch (e: IllegalStateException) {
                Log.i(TAG, "Skip accessing shared preferences: ${e.message}")
                null
            }
        }

        fun shouldAutoStart(context: Context): Boolean {
            if (!isCredentialStorageUnlocked(context)) return false
            val prefs = defaultSharedPreferencesOrNull(context) ?: return false
            return prefs.getBoolean(PREF_QUICK_SYNC, DEFAULT_QUICK_SYNC_ENABLED) &&
                SyncServerPreferences.hasConfiguredCurrent(prefs)
        }

        fun startSyncService(
            context: Context,
            reason: String,
            forceEnableSync: Boolean = false,
            imeSyncActive: Boolean = false
        ) {
            if (!isCredentialStorageUnlocked(context)) {
                Log.i(TAG, "Skip startSyncService($reason): user storage is still locked")
                return
            }
            val prefs = defaultSharedPreferencesOrNull(context) ?: return
            if (!forceEnableSync && !prefs.getBoolean(PREF_QUICK_SYNC, DEFAULT_QUICK_SYNC_ENABLED)) {
                return
            }
            if (!SyncServerPreferences.hasConfiguredCurrent(prefs)) {
                if (forceEnableSync) {
                    androidx.core.content.ContextCompat.getMainExecutor(context.applicationContext).execute {
                        android.widget.Toast.makeText(context.applicationContext, R.string.please_set_server_address,
                            android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
                return
            }
            if (imeSyncActive) {
                prefs.edit().putBoolean(PREF_IME_SYNC_ACTIVE, true).apply()
            }
            val intent = Intent(context, MainService::class.java).apply {
                action = ACTION_START_SYNC
                putExtra(EXTRA_START_REASON, reason)
                putExtra(EXTRA_FORCE_ENABLE_SYNC, forceEnableSync)
            }
            context.startService(intent)
        }

        /**
         * Called when the IME loses its input connection.
         *
         * Despite the name this no longer stops syncing while quick sync is on: it clears the
         * "IME in front" flag, which now only lowers the polling frequency, and refreshes the
         * service. Sync used to halt completely here and stay halted (see C17).
         */
        fun stopSyncService(context: Context) {
            if (!isCredentialStorageUnlocked(context)) return
            val prefs = defaultSharedPreferencesOrNull(context) ?: return
            prefs
                .edit()
                .putBoolean(PREF_IME_SYNC_ACTIVE, false)
                .apply()
            if (prefs.getBoolean(PREF_QUICK_SYNC, DEFAULT_QUICK_SYNC_ENABLED)) {
                startSyncService(context, "ime-stop-refresh")
                return
            }
            runCatching {
                context.stopService(Intent(context, MainService::class.java))
            }
        }

        fun submitCapturedClipboard(context: Context, content: String, reason: String = "manual-capture") {
            if (content.isBlank()) return
            val intent = Intent(context, MainService::class.java).apply {
                action = ACTION_INGEST_CAPTURED_CLIPBOARD
                putExtra(EXTRA_START_REASON, reason)
                putExtra(EXTRA_CAPTURED_CLIPBOARD_CONTENT, content)
            }
            context.startService(intent)
        }

        fun suppressRemoteClipboardContents(context: Context, contents: Collection<String>, reason: String = "suppress-remote") {
            if (contents.isEmpty()) return
            val intent = Intent(context, MainService::class.java).apply {
                action = ACTION_SUPPRESS_REMOTE_CLIPBOARD
                putExtra(EXTRA_START_REASON, reason)
                putStringArrayListExtra(EXTRA_SUPPRESSED_REMOTE_ITEMS, ArrayList(contents.distinct()))
            }
            context.startService(intent)
        }
    }


    private lateinit var prefs: SharedPreferences
    private var connection: FcitxRemoteConnection? = null
    private var syncJob: Job? = null
    private var healthMonitorJob: Job? = null
    private var networkReconnectJob: Job? = null
    private var scope = createScope()
    private val clipboardTasks = ClipboardTaskQueue()
    private var transformerRegistered = false
    private var serviceRunning = false
    private var selfStarted = false
    private var stopRequested = false
    private var networkCallbackRegistered = false
    private var foregroundActive = false
    private var screenStateReceiverRegistered = false
    private val clipboardManager by lazy {
        getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    }
    private val connectivityManager by lazy {
        getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    }
    private val powerManager by lazy {
        getSystemService(Context.POWER_SERVICE) as PowerManager
    }
    private val screenshotClipboardWatcher by lazy {
        ScreenshotClipboardWatcher(this, clipboardManager, ::handleScreenshotClipboardUri)
    }
    private var clipboardListenerRegistered = false
    private var prefsListenerRegistered = false
    private var lastNetworkAvailableAt = 0L
    private var connectionSessionId = 0
    private var activeEndpointIdentity: String? = null

    /**
     * Identity of the connection configuration the running sync runtime was built for.
     *
     * Keeps an IME focus change from tearing down and rebuilding a healthy polling
     * session (see [start]). Deliberately excludes the polling, health, fallback and stale
     * cadences: every loop re-reads [currentRuntimeMode] on each iteration, so a cadence change
     * must not trigger a rebuild.
     */
    private var activeRuntimeFingerprint: String? = null

    // Cache to avoid circular updates (Pull -> Local -> Push -> Loop)
    private var lastLocalContent: String? = null
    private var lastRemoteContent: String? = null
    private var lastRemoteRevision: String? = null
    private var lastUploadedContent: String? = null
    private var lastClipboardReadFailureLoggedAt = 0L
    private val remoteFetchMutex = Mutex()
    private val pendingUploadMutex = Mutex()
    private val pendingUploadDrainMutex = Mutex()
    private val ignoredRemoteClipboardContents = linkedSetOf<String>()
    /** File-backed replacement for the state that used to live in the default prefs. */
    private lateinit var syncStateStore: SyncStateStore

    private val pendingUploads = mutableListOf<PendingUploadEntry>()
    private val storedRemoteRevisions = mutableMapOf<String, String>()
    private val suppressedRemoteClipboardContents = linkedSetOf<String>()
    private val recentUploadedFiles = mutableListOf<RecentUploadedFile>()
    // Track imported profile IDs to avoid duplicate imports within a sync cycle
    private val importedProfileIdsInCurrentSync = mutableSetOf<String>()
    private val stateJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
        coerceInputValues = true
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val now = SystemClock.elapsedRealtime()
            lastNetworkAvailableAt = now
            scheduleReconnect("network-available")
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastNetworkAvailableAt >= NETWORK_RECONNECT_DEBOUNCE_MS) {
                    lastNetworkAvailableAt = now
                    scheduleReconnect("network-capabilities")
                }
            }
        }
    }

    private val clipboardListener = ClipboardManager.OnPrimaryClipChangedListener {
        handleSystemClipboardChanged()
    }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    Log.d(TAG, "[Power] Screen turned off, stop sync loops to reduce background power")
                    stopPeriodicSync()
                    stopHealthMonitor()
                    // The screenshot watcher has to stop here too: its ContentObserver plus its
                    // fixed 5-second fallback poll were unaffected by screen-off, so a
                    // non-interactive device kept querying MediaStore (720 queries/hour in theory;
                    // Doze defers some, but the path was live). stop() is called directly instead
                    // of going through updateScreenshotWatcher(), whose start branch now depends on
                    // isScreenInteractive() and could still see the screen as interactive depending
                    // on broadcast ordering.
                    screenshotClipboardWatcher.stop()
                    // Release the foreground state with them: holding a dataSync notification
                    // while nothing runs only burns the Android 15 quota (see
                    // shouldRunInForeground). The process itself is the IME process, so it stays
                    // alive regardless; ACTION_SCREEN_ON re-acquires the foreground state.
                    updateForegroundState()
                }
                Intent.ACTION_SCREEN_ON -> {
                    scheduleReconnect("screen-on")
                    // Re-register the watcher that screen-off stopped. updateScreenshotWatcher()
                    // issues one compensating query immediately, so a screenshot taken while the
                    // screen was off is not missed until the next observer callback.
                    updateScreenshotWatcher()
                    // Re-acquire the foreground state dropped at screen-off. Quota expiry
                    // instead unregisters this receiver and waits for an explicit enable.
                    updateForegroundState()
                }
                Intent.ACTION_USER_PRESENT -> {
                    scheduleReconnect("user-present")
                    updateForegroundState()
                }
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                    scheduleReconnect("power-save-mode")
                    // Power save only changes the cadence, not the foreground state, but it does
                    // change active <-> idle in the notification text.
                    refreshForegroundNotification()
                }
            }
        }
    }

    private val transformer = object : IClipboardEntryTransformer.Stub() {
        override fun getPriority(): Int = 100

        override fun transform(clipboardText: String): String {
            // Clipboard filters should run first so sync observes the sanitized text.
            // This is called when user copies text locally
            if (clipboardText == lastRemoteContent) {
                // If this change matches what we just pulled, ignore it (don't push back)
                return clipboardText
            }

            handleLocalClipboardUpdate(clipboardText, "transformer")
            return clipboardText
        }

        override fun getDescription(): String = "SyncClipboard"
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "MainService onCreate")
        prefs = PreferenceManager.getDefaultSharedPreferences(this)
        SyncServerPreferences.migrate(prefs)
        // Service state moved out of the default SharedPreferences (see SyncStateStore):
        // these values embed clipboard payloads, and the default prefs file is loaded whole
        // into every process that touches PreferenceManager, the IME included.
        syncStateStore = SyncStateStore(this)
        syncStateStore.migrateFromPreferences(prefs, MIGRATED_STATE_KEYS)
        loadPersistentSyncState()
        lastUploadedContent = syncStateStore.read(PREF_LAST_SYNCED_CONTENT)
        // The "IME is in front" flag is persistent but describes a live condition. If the IME
        // process died without onFinishInput (crash, low memory, force stop) it stayed true, and
        // currentRuntimeMode() then reported NORMAL forever — polling at the user's base interval
        // (3s by default) with no keyboard on screen. This service starting fresh means no IME
        // session is attached yet; whoever attaches next sets the flag again.
        prefs.edit().putBoolean(PREF_IME_SYNC_ACTIVE, false).apply()
        createNotificationChannelIfNeeded()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureScope()
        selfStarted = true
        if (intent?.action == ACTION_PAUSE_SYNC) {
            pauseSyncAndStop()
            return START_NOT_STICKY
        }
        if (!SyncServerPreferences.hasConfiguredCurrent(prefs)) {
            stopAndRemoveSelf()
            return START_NOT_STICKY
        }
        // A focus/network refresh may already be queued when the user pauses, or when
        // Android expires the dataSync quota. Only an explicit enable may undo the pause.
        if ((intent?.action == null || intent.action == ACTION_START_SYNC ||
                    intent.action == ACTION_RECONNECT_SYNC) &&
            intent?.getBooleanExtra(EXTRA_FORCE_ENABLE_SYNC, false) != true &&
            !prefs.getBoolean(PREF_QUICK_SYNC, DEFAULT_QUICK_SYNC_ENABLED)
        ) {
            stopAndRemoveSelf()
            return START_NOT_STICKY
        }
        stopRequested = false
        handleActionIntent(intent)
        start()
        return START_NOT_STICKY
    }

    fun start() {
        if (stopRequested) return
        ensureScope()
        if (serviceRunning) {
            // This is the path an IME focus change takes (startSyncService / stopSyncService both
            // end up here), and focus is what flips active <-> idle in the notification;
            // updateForegroundState rebuilds it.
            updateForegroundState()
            if (stopRequested) return
            // refreshSyncRuntime() used to run unconditionally here, and its startPeriodicSync()
            // starts by calling stopPeriodicSync(): the polling loop was torn
            // down and rebuilt — followed by an immediate pull — on every focus in and out.
            // Focus only changes the polling cadence (RuntimeMode.IME_IDLE), and each loop
            // re-reads it every iteration, so it no longer needs a rebuild. Rebuild only when the
            // connection identity actually changed, or when the runtime is not running at all
            // (the health monitor self-heals a silently dead loop as well).
            val fingerprint = currentRuntimeFingerprint()
            val runtimeAlive = syncJob?.isActive == true || healthMonitorJob?.isActive == true
            if (fingerprint != activeRuntimeFingerprint || !runtimeAlive) {
                refreshSyncRuntime()
            }
            ensureRemoteBinding()
            return
        }
        Log.d(TAG, "MainService start")
        serviceRunning = true
        ensureSelfStarted()
        updateForegroundState()
        if (stopRequested) return
        registerClipboardListenerIfNeeded()
        registerPrefsListenerIfNeeded()
        registerNetworkCallbackIfNeeded()
        registerScreenStateReceiverIfNeeded()
        updateScreenshotWatcher()
        refreshSyncRuntime()
        ensureRemoteBinding(forceRebind = true)
        handleSystemClipboardChanged()
    }

    fun stop() {
        if (!serviceRunning) return
        Log.d(TAG, "MainService stop")
        serviceRunning = false
        unregisterClipboardListenerIfNeeded()
        unregisterPrefsListenerIfNeeded()
        unregisterNetworkCallbackIfNeeded()
        unregisterScreenStateReceiverIfNeeded()
        screenshotClipboardWatcher.stop()
        stopPeriodicSync()
        stopHealthMonitor()
        activeRuntimeFingerprint = null
        stopForegroundState()
        connectionSessionId += 1
        val activeConnection = connection
        connection = null
        runCatching {
            if (transformerRegistered) {
                activeConnection?.remoteService?.unregisterClipboardEntryTransformer(transformer)
            }
        }
        transformerRegistered = false
        runCatching {
            if (activeConnection != null) {
                unbindService(activeConnection)
            }
        }
        scope.coroutineContext.cancelChildren()
    }

    private fun stopAndRemoveSelf() {
        stopRequested = true
        try {
            stop()
            scope.coroutineContext.cancelChildren()
            stopForegroundState()
        } finally {
            selfStarted = false
            // Dropping the notification alone does not satisfy Android 15's timeout
            // contract: the started service must actually stop within a few seconds.
            stopSelf()
        }
    }

    private fun pauseSyncAndStop() {
        // Unregister the preference listener first; changing quick_sync must not
        // re-enter the runtime while it is being torn down.
        stopAndRemoveSelf()
        prefs.edit()
            .putBoolean(PREF_QUICK_SYNC, false)
            .putBoolean(PREF_QUICK_SYNC_UNREACHABLE, false)
            .apply()
        QuickSyncTileService.requestTileRefresh(this)
    }

    override fun onDestroy() {
        if (serviceRunning) {
            stop()
        } else {
            connectionSessionId += 1
            connection = null
        }
        scope.cancel()
        selfStarted = false
        super.onDestroy()
    }

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in setOf(SyncServerPreferences.ADDRESS, SyncServerPreferences.SYNC_ADDRESS,
                PREF_USERNAME, PREF_PASSWORD, SyncServerPreferences.USERNAME, SyncServerPreferences.PASSWORD)) {
            Log.d(TAG, "Sync credential/config changed: $key, resetting sync cache")
            resetRemoteCache()
            resetFailureState()
            refreshSyncRuntime()
        } else if (
            key == SyncFilterPrefs.PREF_FILTER_BLOCKED_EXTENSIONS ||
            key == SyncFilterPrefs.PREF_FILTER_MAX_FILE_SIZE ||
            key == SyncFilterPrefs.PREF_FILTER_MAX_FILE_SIZE_UNIT ||
            key == SyncFilterPrefs.PREF_FILTER_MIN_TEXT_CHARS ||
            key == SyncFilterPrefs.PREF_FILTER_MAX_TEXT_CHARS
        ) {
            Log.d(TAG, "Receive filter changed: $key")
            invalidateReceiveFilterCache()
        } else if (key == PREF_QUICK_SYNC || key == PREF_SYNC_INTERVAL || key == PREF_SCREENSHOT_SYNC) {
            if (key == PREF_QUICK_SYNC && !prefs.getBoolean(PREF_QUICK_SYNC, DEFAULT_QUICK_SYNC_ENABLED)) {
                stopAndRemoveSelf()
                QuickSyncTileService.requestTileRefresh(this)
                return@OnSharedPreferenceChangeListener
            }
            Log.d(TAG, "Preference changed: $key, restarting sync")
            updateForegroundState()
            if (stopRequested) return@OnSharedPreferenceChangeListener
            updateScreenshotWatcher()
            refreshSyncRuntime()
            if (key == PREF_QUICK_SYNC) {
                QuickSyncTileService.requestTileRefresh(this)
            }
        }
    }

    private fun handleLocalClipboardUpdate(content: String, origin: String) {
        if (content.isBlank()) return
        clipboardTasks.submit(scope, prepare = prepare@{
            val normalizedContent = HostClipboardFilter.transform(content)
            currentCoroutineContext().ensureActive()
            if (consumeIgnoredRemoteClipboardContent(content) ||
                consumeIgnoredRemoteClipboardContent(normalizedContent) ||
                isClipboardEcho(content, normalizedContent, lastRemoteContent, lastUploadedContent, HostClipboardFilter::transform)) {
                return@prepare false
            }
            lastLocalContent = normalizedContent
            enqueuePendingUpload(normalizedContent)
        }, consume = { queued ->
            if (queued) {
                Log.d(TAG, "[Push] Detected local change from $origin, queued for upload")
                flushPendingUploads("local-change:$origin")
            }
        })
    }

    private fun handleScreenshotClipboardUri(uri: String) {
        handleLocalClipboardUpdate(uri, "screenshot-watcher")
        rememberIgnoredRemoteClipboardContent(uri)
    }

    private fun refreshSyncRuntime() {
        if (!shouldRunSyncLoops()) {
            stopPeriodicSync()
            stopHealthMonitor()
            activeRuntimeFingerprint = null
            return
        }
        ensureSelfStarted()
        activeRuntimeFingerprint = currentRuntimeFingerprint()
        startPeriodicSync()
        startHealthMonitor()
    }

    /**
     * Configuration identity the sync runtime is built from.
     *
     * Credentials are intentionally absent: any credential preference change already goes
     * through [prefListener], which resets the remote cache and calls [refreshSyncRuntime]
     * unconditionally, so it never relies on this comparison.
     */
    private fun currentRuntimeFingerprint(): String {
        val endpoint = currentEndpoint()
        return buildString {
            append(endpoint.identity)
            append('|')
            append(prefs.getBoolean(PREF_QUICK_SYNC, DEFAULT_QUICK_SYNC_ENABLED))
            append('|')
            append(isScreenInteractive())
        }
    }

    private fun updateScreenshotWatcher() {
        if (
            serviceRunning &&
            isScreenInteractive() &&
            prefs.getBoolean(PREF_QUICK_SYNC, DEFAULT_QUICK_SYNC_ENABLED) &&
            prefs.getBoolean(PREF_SCREENSHOT_SYNC, false)
        ) {
            screenshotClipboardWatcher.start()
            // Compensating query: the periodic poll only fires after POLL_INTERVAL_MS, and after
            // a screen-on (or a fresh enable) a screenshot from the gap would otherwise wait for
            // the next MediaStore change callback. Safe when already running: scheduleQuery()
            // coalesces into a single pending query.
            screenshotClipboardWatcher.requestImmediateQuery()
        } else {
            screenshotClipboardWatcher.stop()
        }
    }

    private fun startHealthMonitor() {
        if (!shouldRunSyncLoops()) return
        if (healthMonitorJob?.isActive == true) return
        healthMonitorJob = scope.launch {
            while (isActive) {
                if (!shouldRunSyncLoops()) {
                    Log.d(TAG, "[Health] Sync loops are disabled, stop health monitor")
                    break
                }
                delay(currentHealthCheckDelayMs())
                if (!shouldRunSyncLoops()) {
                    Log.d(TAG, "[Health] Sync loops are disabled after delay, stop health monitor")
                    break
                }
                if (syncJob?.isActive != true) {
                    Log.w(TAG, "[Health] Polling loop is inactive, restarting")
                    startPeriodicSync()
                }
            }
        }
    }

    private fun stopHealthMonitor() {
        healthMonitorJob?.cancel()
        healthMonitorJob = null
    }

    private fun startPeriodicSync() {
        stopPeriodicSync()

        if (!shouldRunSyncLoops()) {
            Log.d(TAG, "[Pull] Sync loops paused by runtime state (quick-sync off or screen not interactive)")
            return
        }

        Log.d(TAG, "[Pull] Starting periodic sync")
        syncJob = scope.launch {
            while (isActive) {
                if (!shouldRunSyncLoops()) {
                    Log.d(TAG, "[Pull] Sync loops are disabled, stop polling loop")
                    break
                }
                val endpoint = currentEndpoint()
                try {
                    val safeInterval = runCatching {
                        prefs.getInt(PREF_SYNC_INTERVAL, 3).toLong()
                    }.getOrElse {
                        prefs.getString(PREF_SYNC_INTERVAL, "3")?.toLongOrNull() ?: 3L
                    }.coerceIn(1, 60)

                    checkRemoteClipboard()
                    resetFailureState()
                    flushPendingUploads("poll-loop")

                    delay(currentPollingIntervalSeconds(safeInterval) * 1000L)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (handleConnectivityFailure(endpoint, e)) {
                        continue
                    }
                    Log.e(TAG, "[Pull] Loop error", e)
                    delay(5000)
                }
            }
        }
    }

    private fun stopPeriodicSync() {
        syncJob?.cancel()
        syncJob = null
        networkReconnectJob?.cancel()
        networkReconnectJob = null
    }

    private suspend fun checkRemoteClipboard() {
        remoteFetchMutex.withLock {
            importedProfileIdsInCurrentSync.clear()
            val endpoint = currentEndpoint()
            ensureEndpointState(endpoint)
            val url = endpoint.address
            val user = SyncServerPreferences.username(prefs)
            val pass = SyncServerPreferences.password(prefs)

            if (url.isBlank()) return

            val downloadPath = prefs.getString("download_path", null)
            val downloadUri = StoragePathUtils.resolveDownloadUri(
                displayPath = downloadPath,
                storedUri = prefs.getString("download_path_uri", null)
            )

            val result = SyncClient.fetchClipboard(
                context = this,
                serverUrl = url,
                username = user,
                pass = pass,
                lastRevision = lastRemoteRevision,
                downloadDirUri = downloadUri,
                preDownloadFilter = ::shouldAcceptIncomingMetadata
            )

            val fetchedItems = result.items
            if (fetchedItems.isEmpty()) {
                result.revision?.let {
                    lastRemoteRevision = it
                    persistRemoteRevision(endpoint, it)
                }
                return
            }
            val acceptedItems = buildList {
                for (data in fetchedItems) {
                    if (!shouldAcceptIncomingClipboard(data)) {
                        Log.d(TAG, "[Pull] Incoming clipboard rejected by receive filter: type=${data.type} name=${data.dataName}")
                        continue
                    }
                    if (isSuppressedRemoteClipboard(data)) {
                        Log.d(TAG, "[Pull] Skipping locally suppressed remote clipboard item: type=${data.type} textLength=${data.text.length}")
                        continue
                    }
                    if (data.text.isBlank() && !data.type.equals("Text", ignoreCase = true)) {
                        Log.d(TAG, "[Pull] Skipping remote binary clipboard item without a readable local URI: type=${data.type} name=${data.dataName}")
                        continue
                    }
                    val profileId = data.id
                    if (profileId.isNotBlank() && profileId in importedProfileIdsInCurrentSync) {
                        Log.d(TAG, "[Pull] Skipping duplicate profileId: $profileId")
                        continue
                    }
                    if (profileId.isNotBlank()) {
                        importedProfileIdsInCurrentSync.add(profileId)
                    }
                    add(data)
                }
            }
            if (acceptedItems.isEmpty()) {
                result.revision?.let {
                    lastRemoteRevision = it
                    persistRemoteRevision(endpoint, it)
                }
                return
            }

            // Import every accepted history item before advancing the SyncClipboard cursor.
            // Only the newest item is also written to the system clipboard below.
            val itemsToImport = acceptedItems
            var importedAll = true
            var latestItemAlreadyInHistory = false
            itemsToImport.forEachIndexed { index, data ->
                val remoteText = filteredRemoteText(data)
                Log.d(TAG, "[Pull] Processed data: type=${data.type}, textLength=${remoteText.length}")
                acknowledgePendingUploads(remoteText)
                if (shouldSkipRemoteImportForLocalEcho(data, remoteText)) {
                    Log.d(TAG, "[Pull] Skipping echoed local clipboard item in remote history")
                    if (index == itemsToImport.lastIndex) latestItemAlreadyInHistory = true
                    return@forEachIndexed
                }
                val imported = importRemoteClipboardEntry(data, downloadUri, remoteText)
                if (index == itemsToImport.lastIndex) latestItemAlreadyInHistory = imported
                importedAll = imported && importedAll
            }

            if (!importedAll) {
                Log.d(TAG, "[Pull] Remote history import is not ready yet; keeping SyncClipboard revision unchanged")
                ensureRemoteBinding()
                return
            }

            val latestItem = itemsToImport.last()
            val remoteText = filteredRemoteText(latestItem)
            if (
                remoteText.isNotEmpty() &&
                remoteText != lastLocalContent &&
                remoteText != lastRemoteContent &&
                remoteText != lastUploadedContent
            ) {
                Log.d(TAG, "[Pull] Remote content changed, updating local")
                lastRemoteContent = remoteText
                lastLocalContent = remoteText
                lastUploadedContent = remoteText
                persistLastSyncedContent(remoteText)
                rememberIgnoredRemoteClipboardContent(remoteText)

                withContext(Dispatchers.Main) {
                    if (latestItem.type.equals("Text", ignoreCase = true)) {
                        updateSystemClipboard(remoteText)
                    } else {
                        updateSystemClipboardWithUri(
                            Uri.parse(remoteText),
                            downloadUri,
                            historyEntryAlreadyPresent = latestItemAlreadyInHistory
                        )
                    }
                }
            }

            result.revision?.let {
                lastRemoteRevision = it
                persistRemoteRevision(endpoint, it)
            }
        }
    }

    private fun filteredRemoteText(data: ClipboardData): String =
        if (data.type.equals("Text", ignoreCase = true)) HostClipboardFilter.transform(data.text) else data.text

    private fun importRemoteClipboardEntry(data: ClipboardData, downloadUri: Uri?, filteredText: String): Boolean {
        val remoteService = connection?.remoteService ?: return false
        val remoteText = filteredText.takeIf { it.isNotBlank() } ?: return false
        grantRemoteClipboardPermissions(remoteText, downloadUri)
        return runCatching {
            remoteService.importRemoteClipboardEntry(
                remoteText,
                when {
                    remoteText.startsWith("content://") || remoteText.startsWith("file://") -> remoteText
                    remoteText != data.text -> data.text
                    else -> ""
                },
                downloadUri?.toString().orEmpty(),
                importedClipboardMimeType(data),
                data.remoteTimestamp.takeIf { it > 0L } ?: System.currentTimeMillis(),
                false
            )
        }.onFailure { error ->
            Log.w(TAG, "[Pull] Failed to import remote clipboard entry into Fcitx history", error)
        }.isSuccess
    }

    private fun grantRemoteClipboardPermissions(remoteText: String, rootUri: Uri?) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        remoteText.takeIf { it.startsWith("content://") }
            ?.let(Uri::parse)
            ?.let { uri ->
                runCatching {
                    grantUriPermission(BuildConfig.APPLICATION_ID, uri, flags)
                }.onFailure { error ->
                    Log.w(TAG, "[Pull] Failed to grant remote clipboard URI permission to main app: $uri", error)
                }
            }
        rootUri?.let { uri ->
            runCatching {
                grantUriPermission(BuildConfig.APPLICATION_ID, uri, flags)
            }.onFailure { error ->
                Log.w(TAG, "[Pull] Failed to grant remote clipboard root permission to main app: $uri", error)
            }
        }
    }

    private fun importedClipboardMimeType(data: ClipboardData): String {
        data.mimeType.takeIf { it.isNotBlank() }?.let { return it }
        if (data.type.equals("Text", ignoreCase = true)) {
            return ClipDescription.MIMETYPE_TEXT_PLAIN
        }
        val text = data.text
        if (text.startsWith("content://") || text.startsWith("file://")) {
            return runCatching { contentResolver.getType(Uri.parse(text)) }.getOrNull()
                ?: ClipDescription.MIMETYPE_TEXT_URILIST
        }
        return ClipDescription.MIMETYPE_TEXT_URILIST
    }

    private fun updateSystemClipboard(text: String) {
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("SyncClipboard", text).also { markRemoteClip(it) }
            clipboard.setPrimaryClip(clip)
            Log.d(TAG, "[Pull] System clipboard updated (Text)")
        } catch (e: Exception) {
            Log.e(TAG, "[Pull] Failed to update system clipboard", e)
        }
    }

    private fun updateSystemClipboardWithUri(
        uri: Uri,
        rootUri: Uri? = null,
        historyEntryAlreadyPresent: Boolean = false
    ) {
        try {
            grantRemoteClipboardPermissions(uri.toString(), rootUri)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newUri(contentResolver, "SyncClipboard", uri).also {
                markRemoteClip(it, rootUri, historyEntryAlreadyPresent)
            }
            clipboard.setPrimaryClip(clip)
            Log.d(TAG, "[Pull] System clipboard updated with URI: $uri")
        } catch (e: Exception) {
            Log.e(TAG, "[Pull] Failed to update system clipboard with URI", e)
        }
    }

    private fun markRemoteClip(
        clip: ClipData,
        rootUri: Uri? = null,
        historyEntryAlreadyPresent: Boolean = false
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        clip.description.extras = PersistableBundle().apply {
            putString(ClipboardMetadata.EXTRA_SOURCE, ClipboardMetadata.SOURCE_REMOTE)
            if (historyEntryAlreadyPresent) {
                putBoolean(ClipboardMetadata.EXTRA_ENTRY_ALREADY_IMPORTED, true)
            }
            rootUri?.toString()?.takeIf { it.isNotBlank() }?.let {
                putString(ClipboardMetadata.EXTRA_REMOTE_ROOT_URI, it)
            }
        }
    }

    private fun handleSystemClipboardChanged() {
        val content = readClipboardContent() ?: return
        handleLocalClipboardUpdate(content, "system-clipboard")
    }

    private fun readClipboardContent(): String? {
        val clip = runCatching { clipboardManager.primaryClip }
            .onFailure { error ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastClipboardReadFailureLoggedAt >= 60_000L) {
                    lastClipboardReadFailureLoggedAt = now
                    Log.w(
                        TAG,
                        "[Push] Failed to read system clipboard. On Android 10+, non-default-IME background access can be blocked by platform policy.",
                        error
                    )
                }
            }
            .getOrNull()
            ?: return null
        if (clip.itemCount == 0 || ClipboardEntry.isSensitiveClip(clip)) return null
        val item = clip.getItemAt(0)
        item.uri?.toString()?.let { return it }
        item.text?.toString()?.takeIf { it.isNotEmpty() }?.let { return it }
        return item.coerceToText(this)?.toString()?.takeIf { it.isNotEmpty() }
    }

    private fun registerClipboardListenerIfNeeded() {
        if (clipboardListenerRegistered) return
        clipboardManager.addPrimaryClipChangedListener(clipboardListener)
        clipboardListenerRegistered = true
    }

    private fun unregisterClipboardListenerIfNeeded() {
        if (!clipboardListenerRegistered) return
        runCatching { clipboardManager.removePrimaryClipChangedListener(clipboardListener) }
        clipboardListenerRegistered = false
    }

    private fun registerPrefsListenerIfNeeded() {
        if (prefsListenerRegistered) return
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        prefsListenerRegistered = true
    }

    private fun unregisterPrefsListenerIfNeeded() {
        if (!prefsListenerRegistered) return
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        prefsListenerRegistered = false
    }

    private fun registerScreenStateReceiverIfNeeded() {
        if (screenStateReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(screenStateReceiver, filter)
            }
            screenStateReceiverRegistered = true
        }.onFailure {
            Log.w(TAG, "Failed to register screen-state receiver", it)
        }
    }

    private fun unregisterScreenStateReceiverIfNeeded() {
        if (!screenStateReceiverRegistered) return
        runCatching {
            unregisterReceiver(screenStateReceiver)
        }.onFailure {
            Log.w(TAG, "Failed to unregister screen-state receiver", it)
        }
        screenStateReceiverRegistered = false
    }

    private fun ensureScope() {
        if (!scope.isActive) {
            scope = createScope()
        }
    }

    private fun ensureRemoteBinding(forceRebind: Boolean = false) {
        if (!serviceRunning) return
        if (!forceRebind && transformerRegistered && connection?.remoteService != null) {
            return
        }

        val previousConnection = connection
        connection = null
        if (previousConnection != null) {
            runCatching { unbindService(previousConnection) }
        }

        val sessionId = ++connectionSessionId
        connection = bindFcitxRemoteService(
            BuildConfig.APPLICATION_ID,
            onDisconnect = {
                if (sessionId != connectionSessionId) return@bindFcitxRemoteService
                Log.d(TAG, "Disconnected from Fcitx")
                transformerRegistered = false
                scope.launch {
                    delay(1000)
                    if (serviceRunning) {
                        ensureRemoteBinding(forceRebind = true)
                    }
                }
            },
            onConnected = { service ->
                if (sessionId != connectionSessionId || !serviceRunning) {
                    return@bindFcitxRemoteService
                }
                Log.d(TAG, "Connected to Fcitx")
                runCatching {
                    service.registerClipboardEntryTransformer(transformer)
                }.onSuccess {
                    transformerRegistered = true
                    Log.d(TAG, "Clipboard transformer registered")
                    scope.launch {
                        runCatching { checkRemoteClipboard() }
                            .onFailure { error ->
                                Log.w(TAG, "Failed to refresh SyncClipboard after Fcitx IPC connected", error)
                            }
                    }
                }.onFailure { error ->
                    transformerRegistered = false
                    Log.e(TAG, "Failed to register transformer; pull sync will continue", error)
                }
            }
        )
    }

    private fun registerNetworkCallbackIfNeeded() {
        if (networkCallbackRegistered) return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                connectivityManager.registerDefaultNetworkCallback(networkCallback)
            } else {
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                connectivityManager.registerNetworkCallback(request, networkCallback)
            }
            networkCallbackRegistered = true
        }.onFailure {
            Log.w(TAG, "Failed to register network callback", it)
        }
    }

    private fun unregisterNetworkCallbackIfNeeded() {
        if (!networkCallbackRegistered) return
        runCatching {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        }.onFailure {
            Log.w(TAG, "Failed to unregister network callback", it)
        }
        networkCallbackRegistered = false
    }

    private fun handleActionIntent(intent: Intent?) {
        when (intent?.action) {
            ACTION_RECONNECT_SYNC -> {
                scheduleReconnect("notification-reconnect", immediate = true)
            }

            ACTION_START_SYNC,
            null -> {
                if (intent?.getBooleanExtra(EXTRA_FORCE_ENABLE_SYNC, false) == true) {
                    prefs.edit()
                        .putBoolean(PREF_QUICK_SYNC, true)
                        .putBoolean(PREF_QUICK_SYNC_UNREACHABLE, false)
                        .apply()
                    QuickSyncTileService.requestTileRefresh(this)
                }
            }

            ACTION_INGEST_CAPTURED_CLIPBOARD -> {
                val content = intent.getStringExtra(EXTRA_CAPTURED_CLIPBOARD_CONTENT).orEmpty()
                if (content.isNotBlank()) {
                    forceUploadClipboard(content, "manual-capture")
                }
            }

            ACTION_SUPPRESS_REMOTE_CLIPBOARD -> {
                val contents = intent.getStringArrayListExtra(EXTRA_SUPPRESSED_REMOTE_ITEMS).orEmpty()
                if (contents.isNotEmpty()) {
                    suppressRemoteClipboardContents(contents)
                }
            }
        }
    }

    private fun scheduleReconnect(reason: String, immediate: Boolean = false) {
        if (!shouldRunSyncLoops()) return
        networkReconnectJob?.cancel()
        networkReconnectJob = scope.launch {
            if (!immediate) {
                delay(NETWORK_RECONNECT_DEBOUNCE_MS)
            }
            Log.d(TAG, "[Reconnect] Restarting sync runtime: $reason")
            activeRuntimeFingerprint = currentRuntimeFingerprint()
            startPeriodicSync()
            startHealthMonitor()
        }
    }

    private fun updateForegroundState() {
        if (!shouldRunInForeground()) {
            stopForegroundState()
            return
        }
        if (foregroundActive) {
            // Already in the foreground: only the notification text can be stale. Re-posting it
            // with notify() rather than calling startForeground() again keeps this off the
            // Android 12+ background-start path, whose failure branch would otherwise clear
            // foregroundActive for a service that is in fact still in the foreground.
            refreshForegroundNotification()
            return
        }
        startForegroundCompat()
    }

    /**
     * Foreground state: quick sync enabled **and** the screen interactive.
     *
     * It used to also require the screenshot-sync preference, which produced two bad outcomes
     * (see C17): with screenshot sync off this was a plain background Service that Android 8+
     * kills at will, and with it on the notification was permanent while sync itself was
     * suspended most of the time. Dropping that requirement alone went too far the other way:
     * [shouldRunSyncLoops] is false while the screen is off, so the service held a dataSync
     * foreground notification all night without running a single loop — and Android 15 grants
     * dataSync only about 6 hours per 24, after which it refuses to start one at all. Screen-off
     * therefore releases the foreground state, and ACTION_SCREEN_ON re-acquires it.
     */
    private fun shouldRunInForeground(): Boolean {
        return prefs.getBoolean(PREF_QUICK_SYNC, DEFAULT_QUICK_SYNC_ENABLED) && isScreenInteractive()
    }

    private fun createNotificationChannelIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.keep_alive_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.keep_alive_notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun startForegroundCompat() {
        val notification = buildForegroundNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Must match the manifest declaration, which is dataSync (see C21).
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            foregroundActive = true
        } catch (e: Exception) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is android.app.ForegroundServiceStartNotAllowedException
            ) {
                Log.w(
                    TAG,
                    "[Service] Foreground service start not allowed; pausing sync until explicitly enabled.",
                    e
                )
                pauseSyncAndStop()
            } else {
                throw e
            }
            foregroundActive = false
        }
    }

    /**
     * Android 15+ dataSync quota expiry (roughly 6 hours per day).
     *
     * Stop the service and persist the paused state. IME focus and screen broadcasts
     * must not immediately restart it while the quota is still exhausted.
     */
    @RequiresApi(35)
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "[Service] Foreground dataSync quota expired (startId=$startId), pausing sync loops")
        pauseSyncAndStop()
    }

    /**
     * Re-post the foreground notification so its state line matches reality.
     *
     * [buildForegroundNotificationText] derives active/idle/paused from the runtime mode, but the
     * notification used to be built only when the foreground state was (re)entered — so after the
     * screen went off it kept reading "syncing" while the loops were stopped. The state sources
     * (screen, IME focus, power save, quota timeout) now call this.
     */
    private fun refreshForegroundNotification() {
        if (!foregroundActive) return
        runCatching {
            (getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager)
                ?.notify(NOTIFICATION_ID, buildForegroundNotification())
        }.onFailure { Log.w(TAG, "[Service] Failed to refresh foreground notification", it) }
    }

    private fun stopForegroundState() {
        if (!foregroundActive) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        foregroundActive = false
    }

    private fun buildForegroundNotification() = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_notify_sync)
        .setContentTitle(getString(R.string.keep_alive_notification_title))
        .setContentText(buildForegroundNotificationText())
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                1,
                Intent(this, ClipboardSyncSettingsActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        .addAction(
            android.R.drawable.ic_popup_sync,
            getString(R.string.keep_alive_notification_reconnect),
            PendingIntent.getService(
                this,
                2,
                Intent(this, MainService::class.java).apply { action = ACTION_RECONNECT_SYNC },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        .addAction(
            android.R.drawable.ic_media_pause,
            getString(R.string.keep_alive_notification_pause),
            PendingIntent.getService(
                this,
                3,
                Intent(this, MainService::class.java).apply { action = ACTION_PAUSE_SYNC },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        .addAction(
            android.R.drawable.ic_menu_send,
            getString(R.string.keep_alive_notification_capture),
            PendingIntent.getActivity(
                this,
                4,
                Intent(this, ClipboardCaptureActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
        .build()

    private fun buildForegroundNotificationText(): String {
        val serverLabel = getString(R.string.syncclipboard_name)
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoringBatteryOptimization = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            powerManager?.isIgnoringBatteryOptimizations(packageName) == true
        } else {
            true
        }
        // Say what is actually happening. The notification used to read "syncing in background"
        // even while the loops were stopped (see C17).
        val stateLabel = when {
            !shouldRunSyncLoops() -> getString(R.string.keep_alive_notification_state_paused)
            currentRuntimeMode() == RuntimeMode.NORMAL -> getString(R.string.keep_alive_notification_state_active)
            else -> getString(R.string.keep_alive_notification_state_idle)
        }
        val base = if (ignoringBatteryOptimization) {
            getString(R.string.keep_alive_notification_text, serverLabel)
        } else {
            getString(R.string.keep_alive_notification_text_battery, serverLabel)
        }
        return "$stateLabel · $base"
    }

    private fun rememberIgnoredRemoteClipboardContent(content: String) {
        if (content.isBlank()) return
        synchronized(ignoredRemoteClipboardContents) {
            ignoredRemoteClipboardContents.remove(content)
            ignoredRemoteClipboardContents.add(content)
            while (ignoredRemoteClipboardContents.size > 8) {
                val first = ignoredRemoteClipboardContents.firstOrNull() ?: break
                ignoredRemoteClipboardContents.remove(first)
            }
        }
    }

    private fun consumeIgnoredRemoteClipboardContent(content: String): Boolean {
        synchronized(ignoredRemoteClipboardContents) {
            return ignoredRemoteClipboardContents.remove(content)
        }
    }

    private fun suppressRemoteClipboardContents(contents: Collection<String>) {
        val normalized = contents
            .asSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        if (normalized.isEmpty()) return
        synchronized(suppressedRemoteClipboardContents) {
            normalized.forEach { content ->
                suppressedRemoteClipboardContents.remove(content)
                suppressedRemoteClipboardContents.add(content)
            }
            while (suppressedRemoteClipboardContents.size > MAX_SUPPRESSED_REMOTE_ITEMS) {
                val first = suppressedRemoteClipboardContents.firstOrNull() ?: break
                suppressedRemoteClipboardContents.remove(first)
            }
        }
        persistSuppressedRemoteClipboardContents()
    }

    private fun isSuppressedRemoteClipboard(data: ClipboardData): Boolean {
        val remoteText = data.text.trim()
        if (remoteText.isEmpty()) return false
        val normalized = filteredRemoteText(data).trim()
        synchronized(suppressedRemoteClipboardContents) {
            return remoteText in suppressedRemoteClipboardContents || normalized in suppressedRemoteClipboardContents
        }
    }

    private fun ensureSelfStarted() {
        if (selfStarted) return
        runCatching {
            startSyncService(this, "self-start")
            selfStarted = true
            Log.d(TAG, "MainService promoted to started service")
        }.onFailure {
            Log.w(TAG, "Failed to self-start MainService; background sync may depend on IME binding", it)
        }
    }

    private fun resetRemoteCache() {
        activeEndpointIdentity = null
        lastRemoteRevision = null
        lastRemoteContent = null
    }

    private fun resetFailureState() {
        if (prefs.getBoolean(PREF_QUICK_SYNC_UNREACHABLE, false)) {
            prefs.edit().putBoolean(PREF_QUICK_SYNC_UNREACHABLE, false).apply()
        }
    }

    /**
     * Whether the pull/health loops should run at all.
     *
     * Deliberately does **not** consult [PREF_IME_SYNC_ACTIVE]. That flag is set on
     * `onStartInput` and cleared as soon as any text field loses focus, so sync stopped
     * completely on every defocus and could not come back: `scheduleReconnect()` starts with
     * this same check, so neither screen-on nor unlock recovered it — the user had to tap into a
     * text field again (see C17). The IME being in front now only affects how often we poll,
     * via [RuntimeMode.IME_IDLE].
     */
    private fun shouldRunSyncLoops(): Boolean {
        val quickSyncEnabled = prefs.getBoolean(PREF_QUICK_SYNC, DEFAULT_QUICK_SYNC_ENABLED)
        return quickSyncEnabled && isScreenInteractive()
    }

    private fun isImeSyncActive(): Boolean =
        prefs.getBoolean(PREF_IME_SYNC_ACTIVE, false)

    private fun isScreenInteractive(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT_WATCH) {
            powerManager.isInteractive
        } else {
            @Suppress("DEPRECATION")
            powerManager.isScreenOn
        }
    }

    private fun isPowerSaveEnabled(): Boolean {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && powerManager.isPowerSaveMode
    }

    private fun currentRuntimeMode(): RuntimeMode {
        return when {
            isPowerSaveEnabled() -> RuntimeMode.POWER_SAVE
            !isScreenInteractive() -> RuntimeMode.SCREEN_OFF
            !isImeSyncActive() -> RuntimeMode.IME_IDLE
            else -> RuntimeMode.NORMAL
        }
    }

    private fun currentPollingIntervalSeconds(baseIntervalSeconds: Long): Long {
        return when (currentRuntimeMode()) {
            RuntimeMode.NORMAL -> baseIntervalSeconds
            RuntimeMode.IME_IDLE -> maxOf(baseIntervalSeconds, IME_IDLE_POLL_INTERVAL_SECONDS)
            RuntimeMode.SCREEN_OFF -> maxOf(baseIntervalSeconds, SCREEN_OFF_POLL_INTERVAL_SECONDS)
            RuntimeMode.POWER_SAVE -> maxOf(baseIntervalSeconds, POWER_SAVE_POLL_INTERVAL_SECONDS)
            RuntimeMode.AGGRESSIVE -> maxOf(baseIntervalSeconds, AGGRESSIVE_POLL_INTERVAL_SECONDS)
        }
    }

    private fun currentHealthCheckDelayMs(): Long {
        return when (currentRuntimeMode()) {
            RuntimeMode.NORMAL -> HEALTH_CHECK_MS
            RuntimeMode.IME_IDLE -> maxOf(HEALTH_CHECK_MS, SCREEN_OFF_HEALTH_CHECK_MS)
            RuntimeMode.SCREEN_OFF -> SCREEN_OFF_HEALTH_CHECK_MS
            RuntimeMode.POWER_SAVE -> POWER_SAVE_HEALTH_CHECK_MS
            RuntimeMode.AGGRESSIVE -> AGGRESSIVE_HEALTH_CHECK_MS
        }
    }

    /** Construction/publication and invalidation share one monitor. */
    private val receiveFilterCache = ReceiveFilterCache<ReceiveFilter>()

    /**
     * The active receive filter.
     *
     * Cached because this is called once per candidate item, and building it reads four
     * preferences and splits a string with a regex — 50 history entries meant 50 rebuilds
     * (see G3).
     */
    private fun currentReceiveFilter(): ReceiveFilter = receiveFilterCache.getOrLoad {
        val state = SyncFilterPrefs.loadState(prefs)
        val filter = if (!state.hasActiveRule) {
            ReceiveFilter(
                blockedExtensions = emptySet(),
                minFileSizeBytes = null,
                maxFileSizeBytes = null,
                minTextChars = null,
                maxTextChars = null
            )
        } else {
            ReceiveFilter(
                blockedExtensions = state.blockedExtensions,
                minFileSizeBytes = null,
                maxFileSizeBytes = state.maxFileSizeBytes,
                minTextChars = state.minTextChars,
                maxTextChars = state.maxTextChars
            ).normalized()
        }
        filter
    }

    private fun invalidateReceiveFilterCache() {
        receiveFilterCache.invalidate()
    }

    private fun shouldAcceptIncomingMetadata(data: ClipboardData): Boolean {
        if (isRecentUploadedFileEcho(data)) {
            Log.d(TAG, "[Pull] Skipping echoed uploaded file metadata: name=${data.dataName}")
            return false
        }
        return if (isBinaryClipboardData(data)) {
            shouldAcceptIncomingBinary(
                fileName = inferIncomingFileName(data),
                sizeBytes = data.size.takeIf { it > 0 }
            )
        } else {
            shouldAcceptIncomingText(data.text)
        }
    }

    private fun isRecentUploadedFileEcho(data: ClipboardData): Boolean {
        if (!isBinaryClipboardData(data)) return false
        val fileName = inferIncomingFileName(data)?.takeIf { it.isNotBlank() } ?: return false
        val size = data.size.takeIf { it > 0 }
        pruneRecentUploadedFiles()
        return synchronized(recentUploadedFiles) {
            recentUploadedFiles.any { uploaded ->
                uploaded.fileName == fileName &&
                    (size == null || uploaded.size == size)
            }
        }
    }

    private fun shouldAcceptIncomingClipboard(data: ClipboardData): Boolean {
        return if (isBinaryClipboardData(data)) {
            shouldAcceptIncomingBinary(
                fileName = inferIncomingFileName(data),
                sizeBytes = data.size.takeIf { it > 0 }
            )
        } else {
            shouldAcceptIncomingText(data.text)
        }
    }

    private fun shouldAcceptIncomingText(text: String): Boolean {
        val filter = currentReceiveFilter()
        val length = text.codePointCount(0, text.length)
        filter.minTextChars?.let { minChars ->
            if (length < minChars) {
                return false
            }
        }
        filter.maxTextChars?.let { maxChars ->
            if (length > maxChars) {
                return false
            }
        }
        return true
    }

    private fun shouldAcceptIncomingBinary(fileName: String?, sizeBytes: Long?): Boolean {
        val filter = currentReceiveFilter()
        val extension = fileName
            ?.substringAfterLast('.', "")
            ?.trim()
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        if (extension.isNotEmpty() && extension in filter.blockedExtensions) {
            return false
        }
        sizeBytes?.takeIf { it > 0 }?.let { actualSize ->
            filter.minFileSizeBytes?.let { minSize ->
                if (actualSize < minSize) {
                    return false
                }
            }
            filter.maxFileSizeBytes?.let { maxSize ->
                if (actualSize > maxSize) {
                    return false
                }
            }
        }
        return true
    }

    private fun isBinaryClipboardData(data: ClipboardData): Boolean {
        return !data.type.equals("text", ignoreCase = true) ||
            data.hasData ||
            data.dataName.isNotBlank()
    }

    private fun inferIncomingFileName(data: ClipboardData): String? {
        if (data.dataName.isNotBlank()) {
            return data.dataName
        }
        if (data.type.equals("text", ignoreCase = true)) {
            return null
        }
        return data.text
            .substringAfterLast('/')
            .substringBefore('?')
            .takeIf { it.isNotBlank() }
    }

    private suspend fun handleConnectivityFailure(
        endpoint: ServerEndpoint,
        cause: Exception
    ): Boolean {
        Log.e(TAG, "[Pull] Error checking remote clipboard for the configured SyncClipboard server", cause)

        if (verifyEndpointRecovered(endpoint)) {
            Log.d(TAG, "[Pull] Endpoint recovered during connectivity retry: ${endpoint.address}")
            resetFailureState()
            return true
        }

        Log.e(TAG, "[Pull] SyncClipboard is unreachable, keeping quick sync enabled and waiting to retry")
        prefs.edit().putBoolean(PREF_QUICK_SYNC_UNREACHABLE, true).apply()
        stopPeriodicSync()
        return true
    }

    private suspend fun verifyEndpointRecovered(endpoint: ServerEndpoint): Boolean {
        val username = SyncServerPreferences.username(prefs)
        val password = SyncServerPreferences.password(prefs)

        CONNECTIVITY_RETRY_DELAYS_MS.forEach { delayMs ->
            delay(delayMs)
            val result = SyncClient.testConnection(
                serverUrl = endpoint.address,
                username = username,
                pass = password
            )
            if (result.isSuccess) {
                return true
            }
        }
        return false
    }

    private fun currentEndpoint(): ServerEndpoint = ServerEndpoint(SyncServerPreferences.address(prefs))

    private data class ServerEndpoint(val address: String) {
        // Preserve existing SyncClipboard revision keys across the removal of profiles.
        val identity: String get() = "syncclipboard|${address.trim()}"
    }

    @Serializable
    private data class PendingUploadEntry(
        val content: String,
        val enqueuedAt: Long = System.currentTimeMillis()
    )

    @Serializable
    private data class RecentUploadedFile(
        val fileName: String,
        val size: Long,
        val hash: String,
        val uploadedAt: Long = System.currentTimeMillis()
    )

    private fun loadPersistentSyncState() {
        pendingUploads.clear()
        syncStateStore.read(PREF_PENDING_UPLOADS)
            ?.let { serialized ->
                runCatching {
                    stateJson.decodeFromString<List<PendingUploadEntry>>(serialized)
                }.onSuccess { restored ->
                    pendingUploads += restored
                }.onFailure { error ->
                    Log.w(TAG, "[State] Failed to restore pending uploads", error)
                }
            }

        synchronized(storedRemoteRevisions) { storedRemoteRevisions.clear() }
        syncStateStore.read(PREF_REMOTE_REVISIONS)
            ?.let { serialized ->
                runCatching {
                    stateJson.decodeFromString<Map<String, String>>(serialized)
                }.onSuccess { restored ->
                    synchronized(storedRemoteRevisions) { storedRemoteRevisions.putAll(restored) }
                }.onFailure { error ->
                    Log.w(TAG, "[State] Failed to restore remote revisions", error)
                }
            }

        suppressedRemoteClipboardContents.clear()
        syncStateStore.read(PREF_SUPPRESSED_REMOTE_ITEMS)
            ?.let { serialized ->
                runCatching {
                    stateJson.decodeFromString<List<String>>(serialized)
                }.onSuccess { restored ->
                    restored.forEach { item ->
                        if (item.isNotBlank()) {
                            suppressedRemoteClipboardContents.add(item)
                        }
                    }
                }.onFailure { error ->
                    Log.w(TAG, "[State] Failed to restore suppressed remote clipboard items", error)
                }
            }

        synchronized(recentUploadedFiles) {
            recentUploadedFiles.clear()
            syncStateStore.read(PREF_RECENT_UPLOADED_FILES)
                ?.let { serialized ->
                    runCatching {
                        stateJson.decodeFromString<List<RecentUploadedFile>>(serialized)
                    }.onSuccess { restored ->
                        recentUploadedFiles += restored
                    }.onFailure { error ->
                        Log.w(TAG, "[State] Failed to restore recent uploaded files", error)
                    }
                }
        }
        pruneRecentUploadedFiles()
    }

    private fun persistPendingUploadsLocked() {
        // Only persist entries small enough to be worth restoring; oversized ones stay in
        // memory for this session (see SyncStateStore.MAX_PERSISTED_CONTENT_LENGTH).
        val persistable = pendingUploads.filter { SyncStateStore.isPersistable(it.content) }
        val dropped = pendingUploads.size - persistable.size
        if (dropped > 0) {
            // Say so: these uploads are lost if the process dies before they drain, and a silent
            // difference between memory and disk is exactly what makes that hard to diagnose.
            Log.w(TAG, "[State] $dropped pending upload(s) too large to persist")
        }
        syncStateStore.write(PREF_PENDING_UPLOADS, stateJson.encodeToString(persistable))
    }

    private fun persistRemoteRevisions() {
        // Snapshot under the same lock the mutations use, like the other persist* helpers
        // (see C18). encodeToString iterates the map, and only remoteFetchMutex happened to keep
        // the writers away from it — an invariant nothing states or enforces.
        val snapshot = synchronized(storedRemoteRevisions) { storedRemoteRevisions.toMap() }
        syncStateStore.write(PREF_REMOTE_REVISIONS, stateJson.encodeToString(snapshot))
    }

    private fun persistSuppressedRemoteClipboardContents() {
        // Snapshot inside the lock, filter outside it: the copy is private to this call.
        val snapshot = synchronized(suppressedRemoteClipboardContents) {
            suppressedRemoteClipboardContents.toList()
        }
        val persistable = snapshot.filter { SyncStateStore.isPersistable(it) }
        if (snapshot.size > persistable.size) {
            // An unpersisted suppression means that remote item comes back after a restart.
            Log.w(
                TAG,
                "[State] ${snapshot.size - persistable.size} suppressed item(s) too large to persist"
            )
        }
        syncStateStore.write(
            PREF_SUPPRESSED_REMOTE_ITEMS,
            stateJson.encodeToString(persistable)
        )
    }

    private fun persistRecentUploadedFiles() {
        // Snapshot inside the lock before serializing: this list is mutated from the upload
        // path while the receive path prunes it, and encodeToString iterates it.
        val snapshot = synchronized(recentUploadedFiles) { recentUploadedFiles.toList() }
        syncStateStore.write(PREF_RECENT_UPLOADED_FILES, stateJson.encodeToString(snapshot))
    }

    private fun persistLastSyncedContent(content: String) {
        if (!SyncStateStore.isPersistable(content)) {
            // Too large to keep on disk. Leave the previous value in place instead of deleting
            // it: that value is content this device really did sync, so keeping it still
            // suppresses one round trip, whereas clearing the key left the next start with no
            // baseline at all — the remote item was re-imported and could be uploaded straight
            // back by the local clipboard listener.
            Log.w(TAG, "[State] Last synced content too large to persist (${content.length} chars)")
            return
        }
        syncStateStore.write(PREF_LAST_SYNCED_CONTENT, content)
    }

    private suspend fun enqueuePendingUpload(content: String): Boolean {
        return pendingUploadMutex.withLock {
            if (content.isEmpty()) {
                return@withLock false
            }
            pendingUploads.removeAll { it.content == content }
            pendingUploads += PendingUploadEntry(content = content)
            val overflow = pendingUploads.size - MAX_PENDING_UPLOADS
            if (overflow > 0) {
                repeat(overflow) {
                    pendingUploads.removeAt(0)
                }
            }
            persistPendingUploadsLocked()
            true
        }
    }

    private suspend fun acknowledgePendingUploads(content: String): Boolean {
        if (content.isBlank()) return false
        return pendingUploadMutex.withLock {
            val matchedIndex = pendingUploads.indexOfLast { it.content == content }
            if (matchedIndex < 0) {
                return@withLock false
            }
            repeat(matchedIndex + 1) {
                pendingUploads.removeAt(0)
            }
            persistPendingUploadsLocked()
            true
        }
    }

    private fun shouldSkipRemoteImportForLocalEcho(
        data: ClipboardData,
        remoteText: String
    ): Boolean {
        if (remoteText.isBlank()) return false
        if (!data.type.equals("Text", ignoreCase = true)) {
            return isRecentUploadedFileEcho(data)
        }
        return remoteText == lastLocalContent || remoteText == lastUploadedContent
    }

    private fun rememberUploadedFile(content: String) {
        val uri = content
            .takeIf { it.startsWith("content://") || it.startsWith("file://") }
            ?.let(Uri::parse)
            ?: return
        // 只读一遍，同时拿到 size 与 hash：这里原先用 readBytes() 把整个文件（上限 32MB）
        // 读进堆，只为算一个哈希，峰值内存与 GC 压力都随文件大小走；改为固定缓冲区流式摘要后
        // 峰值内存是常量。runCatching 的失败语义保持不变——打不开或读失败直接 return，
        // 不写入任何记录，也不向调用方抛新异常。
        val (size, hash) = runCatching {
            contentResolver.openInputStream(uri)?.use { HashUtils.sha256AndSize(it) }
        }.getOrNull() ?: return
        val fileName = queryDisplayName(uri)
            ?: uri.lastPathSegment?.substringAfterLast('/')
            ?: return
        val uploaded = RecentUploadedFile(
            fileName = fileName,
            size = size,
            hash = hash
        )
        synchronized(recentUploadedFiles) {
            recentUploadedFiles.removeAll {
                it.fileName == uploaded.fileName && it.size == uploaded.size && it.hash.equals(uploaded.hash, ignoreCase = true)
            }
            recentUploadedFiles += uploaded
        }
        pruneRecentUploadedFiles()
        persistRecentUploadedFiles()
    }

    private fun pruneRecentUploadedFiles() {
        val cutoff = System.currentTimeMillis() - RECENT_UPLOADED_FILE_TTL_MS
        var changed = false
        synchronized(recentUploadedFiles) {
            changed = recentUploadedFiles.removeAll { it.uploadedAt < cutoff } || changed
            val overflow = recentUploadedFiles.size - MAX_RECENT_UPLOADED_FILES
            if (overflow > 0) {
                repeat(overflow) {
                    recentUploadedFiles.removeAt(0)
                }
                changed = true
            }
        }
        if (changed) {
            persistRecentUploadedFiles()
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                    } else {
                        null
                    }
                }
        }.getOrNull()
    }

    private fun ensureEndpointState(endpoint: ServerEndpoint) {
        if (activeEndpointIdentity == endpoint.identity) {
            return
        }
        activeEndpointIdentity = endpoint.identity
        lastRemoteRevision = synchronized(storedRemoteRevisions) {
            storedRemoteRevisions[endpoint.identity]
        }
        lastRemoteContent = null
    }

    private fun persistRemoteRevision(endpoint: ServerEndpoint, revision: String) {
        synchronized(storedRemoteRevisions) { storedRemoteRevisions[endpoint.identity] = revision }
        persistRemoteRevisions()
    }

    private suspend fun flushPendingUploads(reason: String, force: Boolean = false) {
        if (!force && !prefs.getBoolean(PREF_QUICK_SYNC, DEFAULT_QUICK_SYNC_ENABLED)) {
            return
        }
        pendingUploadDrainMutex.withLock {
            while (true) {
                val next = pendingUploadMutex.withLock {
                    pendingUploads.firstOrNull()
                } ?: return

                try {
                    pushClipboardToCloud(next.content)
                    pendingUploadMutex.withLock {
                        if (pendingUploads.firstOrNull() == next) {
                            pendingUploads.removeAt(0)
                        } else {
                            pendingUploads.removeAll { it.content == next.content }
                        }
                        persistPendingUploadsLocked()
                    }
                    Log.d(TAG, "[Push] Uploaded queued clipboard item from $reason")
                } catch (e: SyncClient.StaleClipboardContentException) {
                    Log.w(TAG, "[Push] Dropping stale clipboard item from queue: ${next.content}", e)
                    pendingUploadMutex.withLock {
                        if (pendingUploads.firstOrNull() == next) {
                            pendingUploads.removeAt(0)
                        } else {
                            pendingUploads.removeAll { it.content == next.content }
                        }
                        persistPendingUploadsLocked()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "[Push] Failed to upload queued clipboard item from $reason", e)
                    return
                }
            }
        }
    }

    private suspend fun pushClipboardToCloud(text: String) {
        val endpoint = currentEndpoint()
        val url = endpoint.address
        val user = SyncServerPreferences.username(prefs)
        val pass = SyncServerPreferences.password(prefs)

        if (url.isBlank()) {
            throw IOException("Server address is blank")
        }

        SyncClient.putClipboard(this@MainService, url, user, pass, text)
        lastUploadedContent = text
        rememberUploadedFile(text)
        persistLastSyncedContent(text)
    }

    private fun forceUploadClipboard(content: String, origin: String) {
        if (content.isBlank()) return
        clipboardTasks.submit(scope, prepare = {
            val normalizedContent = HostClipboardFilter.transform(content)
            currentCoroutineContext().ensureActive()
            enqueuePendingUpload(normalizedContent)
        }, consume = { queued ->
            if (queued) {
                Log.d(TAG, "[Push] Received explicit upload request from $origin")
                flushPendingUploads("explicit:$origin", force = true)
            }
        })
    }

    private enum class RuntimeMode {
        NORMAL,

        /**
         * Screen on, quick sync on, but no text field focused.
         *
         * Replaces the old behaviour of stopping the loops entirely in this state (see C17).
         */
        IME_IDLE,
        SCREEN_OFF,
        POWER_SAVE,
        AGGRESSIVE
    }

    private data class ReceiveFilter(
        val blockedExtensions: Set<String>,
        val minFileSizeBytes: Long?,
        val maxFileSizeBytes: Long?,
        val minTextChars: Int?,
        val maxTextChars: Int?
    ) {
        fun normalized(): ReceiveFilter {
            val normalizedFileBounds = normalizeBounds(minFileSizeBytes, maxFileSizeBytes)
            val normalizedTextBounds = normalizeBounds(minTextChars, maxTextChars)
            return copy(
                minFileSizeBytes = normalizedFileBounds.first,
                maxFileSizeBytes = normalizedFileBounds.second,
                minTextChars = normalizedTextBounds.first,
                maxTextChars = normalizedTextBounds.second
            )
        }

        private fun normalizeBounds(minValue: Long?, maxValue: Long?): Pair<Long?, Long?> {
            return when {
                minValue == null -> null to maxValue
                maxValue == null -> minValue to null
                minValue <= maxValue -> minValue to maxValue
                else -> maxValue to minValue
            }
        }

        private fun normalizeBounds(minValue: Int?, maxValue: Int?): Pair<Int?, Int?> {
            return when {
                minValue == null -> null to maxValue
                maxValue == null -> minValue to null
                minValue <= maxValue -> minValue to maxValue
                else -> maxValue to minValue
            }
        }
    }

    private fun createScope() = CoroutineScope(Dispatchers.IO + SupervisorJob())
}
