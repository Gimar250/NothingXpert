package com.nothingxpert

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.StatusBarNotification
import android.util.Log
import com.nothing.ketchum.Common
import com.nothing.ketchum.Glyph
import com.nothing.ketchum.GlyphException
import com.nothing.ketchum.GlyphFrame
import com.nothing.ketchum.GlyphManager
import com.nothingxpert.util.RootShell
import java.time.DayOfWeek
import java.time.LocalTime
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Listens for notifications and activates the corresponding Glyph LEDs
 * when the screen is off and the feature is enabled.
 *
 * Glyphs stay on until the notification is dismissed.
 * Uses root to temporarily toggle Glyph SDK debug mode while actively controlling Glyphs.
 */
class GlyphNotificationService : NotificationListenerService() {

    companion object {
        private const val TAG = "GlyphNotifService"
        private const val KETCHUM_PKG = "com.nothing.ketchum"
        private const val DEBUG_ENABLE_CMD = "settings put global nt_glyph_interface_debug_enable 1"
        private const val DEBUG_DISABLE_CMD = "settings put global nt_glyph_interface_debug_enable 0"
        private const val ESSENTIAL_LIST_CMD = "dumpsys notification --noredact | grep 'AppSettings:' | grep 'essential=true'"
        private const val ESSENTIAL_REFRESH_INTERVAL_MS = 15 * 60 * 1000L
        private const val ESSENTIAL_SYNC_REFRESH_TIMEOUT_MS = 8_000L
        private const val ESSENTIAL_IN_FLIGHT_WAIT_MS = 1_500L
        private const val ESSENTIAL_SYNC_RETRY_WINDOW_MS = 5_000L
        private const val GLYPH_MASTER_ENABLE = "led_effect_enable"
        private const val GLYPH_BRIGHTNESS = "led_brightness_value"
        private const val GLYPH_BEDTIME_ENABLED = "led_effect_schedule_time_ebable"
        private const val GLYPH_BEDTIME_START = "led_bed_time_custom_start_time"
        private const val GLYPH_BEDTIME_END = "led_bed_time_custom_end_time"
        private const val GLYPH_BEDTIME_WEEK = "led_bed_time_custom_week"

        private val ESSENTIAL_PACKAGE_REGEX =
            Regex("""AppSettings:\s+([A-Za-z0-9._]+)\s+\([0-9]+\).*?\bessential=true\b""")

        // Phone (1) channel constants.
        private const val CH_P1_A1 = 0
        private const val CH_P1_B1 = 1
        private val CH_P1_C1_TO_C4 = 2..5
        private const val CH_P1_E1 = 6
        private val CH_P1_D1_1_TO_D1_8 = 7..14

        // Phone (2) channel constants from Glyph$Code_22111.
        private const val CH_P2_A1 = 0
        private const val CH_P2_A2 = 1
        private const val CH_P2_B1 = 2
        private val CH_P2_C1 = 3..18
        private const val CH_P2_C2 = 19
        private const val CH_P2_C3 = 20
        private const val CH_P2_C4 = 21
        private const val CH_P2_C5 = 22
        private const val CH_P2_C6 = 23
        private const val CH_P2_E1 = 24
        private val CH_P2_D1_1_TO_D1_8 = 25..32

        @Volatile
        private var instance: GlyphNotificationService? = null

        fun setPickerPreviewZones(zones: Set<String>?) {
            instance?.setManualPreviewZones(zones)
        }

        fun setPickerPreviewAnimation(
            animation: String,
            zones: Set<String>,
            intensity: String = GlyphIntensity.AUTO
        ) {
            instance?.setManualPreview(animation, zones, intensity)
        }

        fun clearPickerPreview() {
            instance?.setManualPreviewZones(null)
        }
    }

    private var glyphManager: GlyphManager? = null
    @Volatile private var isSessionOpen = false
    @Volatile private var isServiceConnected = false
    @Volatile private var isGlyphSdkAuthorized = false

    // Phone (1) sysfs fallback. Only used when the Ketchum SDK can't drive the LEDs
    // (e.g. running as a regular user app on Phone (1) where the SDK requires
    // platform-signed/system_app caller). Phone (2) stays on the SDK path.
    @Volatile private var sysfsFallbackReady = false
    @Volatile private var sysfsFallbackActive = false
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: SharedPreferences

    // Single-threaded executor that serializes all blocking glyph work (root shell calls,
    // SDK session toggles, frame builds). Keeps the main thread free of ANRs and avoids
    // racing between concurrent refreshGlyphs() callers.
    private val glyphExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "GlyphNotif-Worker").apply { isDaemon = true }
    }

    // Dedicated executor for slow root dumpsys refreshes so they don't stall LED writes
    // and can be cleanly shut down in onDestroy().
    private val essentialExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "GlyphNotif-Essential").apply { isDaemon = true }
    }

    private data class ActiveLighting(val zones: Set<String>, val animation: String)

    // Track active notification keys → their lighting, in arrival order.
    // When all are dismissed, glyphs turn off. The most recent entry wins.
    private val activeNotifications = LinkedHashMap<String, ActiveLighting>()

    // Glyph animation loop state. Bumped to cancel the running animation.
    @Volatile private var animationGeneration = 0
    @Volatile private var animationRunnable: Runnable? = null
    private val destroyed = AtomicBoolean(false)

    // The glyph service may drop the session when the screen turns on; reset and
    // reopen it on the next refresh so active notifications can light again.
    @Volatile private var reopenSessionOnNextRefresh = false

    // Track active Essential notification keys separately.
    // These do not directly drive custom frames unless another custom notification is active.
    private val activeEssentialNotifications = mutableSetOf<String>()

    // Cache of package → ordered rules for quick lookup
    @Volatile
    private var mappingsCache: Map<String, List<GlyphRule>>? = null
    private val mappingsLock = Any()

    // Package label cache used for substitute app-name fallback matching.
    private val appLabelCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    // Temporary zones previewed from the picker dialog.
    @Volatile
    private var manualPreviewZones: Set<String>? = null

    // Animation previewed alongside [manualPreviewZones] (null = static).
    @Volatile
    private var manualPreviewAnimation: String? = null

    // Intensity previewed alongside [manualPreviewZones].
    @Volatile
    private var manualPreviewIntensity: String = GlyphIntensity.AUTO

    @Volatile
    private var essentialPackages: Set<String> = emptySet()

    @Volatile
    private var hasCompletedEssentialRefresh: Boolean = false

    @Volatile
    private var lastEssentialPackagesRefreshMs: Long = 0L

    @Volatile
    private var lastEssentialSyncAttemptMs: Long = 0L

    private val essentialRefreshInFlight = AtomicBoolean(false)
    private val bedtimeSettingUris by lazy {
        listOf(
            Settings.Global.getUriFor(GLYPH_MASTER_ENABLE),
            Settings.Global.getUriFor(GLYPH_BEDTIME_ENABLED),
            Settings.Global.getUriFor(GLYPH_BEDTIME_START),
            Settings.Global.getUriFor(GLYPH_BEDTIME_END),
            Settings.Global.getUriFor(GLYPH_BEDTIME_WEEK)
        )
    }
    private val bedtimeSettingsObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean, uri: Uri?) {
            Log.d(TAG, "Glyph bedtime setting changed: $uri")
            refreshGlyphs()
        }
    }
    private val timeTickReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED -> {
                    // Only bedtime/DND state of something already lit changes with the
                    // clock: skip the refresh (and its root calls) when nothing is on.
                    val hasActive = synchronized(activeNotifications) {
                        activeNotifications.isNotEmpty() || activeEssentialNotifications.isNotEmpty()
                    }
                    if (!hasActive && manualPreviewZones == null) return
                    if (!prefs.getBoolean(GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_ENABLED, false)) return
                    refreshGlyphs()
                }
            }
        }
    }
    private val screenStateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    if (prefs.getBoolean(
                            GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_RELIGHT_ON_SCREEN_OFF,
                            true
                        )
                    ) {
                        reopenSessionOnNextRefresh = true
                    }
                    Log.d(TAG, "Screen off; forcing glyph refresh")
                    refreshGlyphs()
                }
                Intent.ACTION_SCREEN_ON,
                Intent.ACTION_USER_PRESENT -> {
                    reopenSessionOnNextRefresh = true
                    if (!prefs.getBoolean(
                            GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_RELIGHT_ON_SCREEN_OFF,
                            true
                        )
                    ) {
                        // Relighting is disabled: forget what was lit so turning the
                        // screen off again cannot bring old notifications back.
                        synchronized(activeNotifications) {
                            activeNotifications.clear()
                            activeEssentialNotifications.clear()
                        }
                    }
                    Log.d(TAG, "Screen on (${intent.action}); forcing glyph refresh")
                    refreshGlyphs()
                }
            }
        }
    }

    private val prefChangeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_MAPPINGS -> {
                invalidateMappingsCache()
                refreshGlyphsForMappingChange()
            }
            GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_ENABLED -> {
                if (!prefs.getBoolean(GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_ENABLED, false)) {
                    synchronized(activeNotifications) {
                        activeNotifications.clear()
                        activeEssentialNotifications.clear()
                    }
                    refreshGlyphs()
                }
            }
            GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_INTENSITY,
            GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_SCREEN_ON,
            GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_RELIGHT_ON_SCREEN_OFF -> {
                refreshGlyphs()
            }
        }
    }

    private fun refreshGlyphsForMappingChange() {
        if (destroyed.get()) return
        try {
            glyphExecutor.execute {
                if (destroyed.get()) return@execute
                recomputeTrackedNotificationsFromSystem()
                refreshGlyphsBlocking()
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        }
    }

    private fun recomputeTrackedNotificationsFromSystem() {
        val sbns = try {
            super.getActiveNotifications()
        } catch (_: Exception) {
            null
        } ?: return

        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val screenOn = pm?.isInteractive == true
        val keepWithScreenOn =
            prefs.getBoolean(GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_SCREEN_ON, false)
        val respectDnd =
            prefs.getBoolean(GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_RESPECT_DND, false)

        val newCustom = LinkedHashMap<String, ActiveLighting>()
        val newEssential = linkedSetOf<String>()

        for (sbn in sbns.sortedBy { it.postTime }) {
            val key = sbn.key ?: continue
            val resolved = resolveRuleForNotification(sbn) ?: continue
            val mappedPackage = resolved.first.packageName
            if (isEssentialPackage(mappedPackage)) {
                newEssential.add(key)
                continue
            }
            if (screenOn && !keepWithScreenOn) continue
            if (respectDnd && (isDndActive() || isSilentNotification(sbn))) continue
            newCustom.remove(key)
            newCustom[key] = ActiveLighting(resolved.second, resolved.first.animation)
        }

        synchronized(activeNotifications) {
            activeNotifications.clear()
            activeNotifications.putAll(newCustom)
            activeEssentialNotifications.clear()
            activeEssentialNotifications.addAll(newEssential)
        }
        Log.d(
            TAG,
            "Recomputed tracked notifications after mapping change: custom=${newCustom.keys} essential=$newEssential"
        )
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service created")
        instance = this

        try {
            prefs = AppPrefs.get(this)
        } catch (e: Exception) {
            prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
        }

        // Clear any stale debug state at startup. We enable it lazily only while a session is active.
        disableDebugModeAsync(force = true)

        // Initialize Glyph SDK
        initGlyphManager()
        // Probe sysfs LED driver in the background (Phone (1) only).
        initSysfsFallbackAsync()
        registerBedtimeObservers()

        refreshEssentialPackagesAsync(force = true)

        try {
            prefs.registerOnSharedPreferenceChangeListener(prefChangeListener)
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        Log.d(TAG, "Service destroyed")
        destroyed.set(true)
        // Stop the animation loop and drop pending callbacks before shutting down executors.
        stopGlyphAnimation()
        handler.removeCallbacksAndMessages(null)
        try {
            prefs.unregisterOnSharedPreferenceChangeListener(prefChangeListener)
        } catch (_: Exception) {}
        synchronized(activeNotifications) {
            activeNotifications.clear()
            activeEssentialNotifications.clear()
        }
        manualPreviewZones = null
        unregisterBedtimeObservers()
        closeGlyphSession()
        glyphManager?.unInit()
        glyphManager = null
        if (instance === this) {
            instance = null
        }
        try {
            glyphExecutor.shutdown()
        } catch (_: Exception) {}
        try {
            essentialExecutor.shutdownNow()
        } catch (_: Exception) {}
        super.onDestroy()
    }

    @Volatile
    private var debugModeEnabled = false

    private fun enableDebugModeSync() {
        try {
            val res = RootShell.exec(DEBUG_ENABLE_CMD)
            if (res?.exitCode == 0) {
                debugModeEnabled = true
                Log.d(TAG, "Glyph debug mode enabled via root")
            } else {
                Log.w(TAG, "Failed to enable glyph debug mode")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to enable glyph debug mode: ${e.message}")
        }
    }

    private fun registerBedtimeObservers() {
        try {
            bedtimeSettingUris.forEach { uri ->
                contentResolver.registerContentObserver(uri, false, bedtimeSettingsObserver)
            }
            val timeFilter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            }
            registerReceiver(timeTickReceiver, timeFilter)

            val screenFilter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            registerReceiver(screenStateReceiver, screenFilter)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register bedtime/screen observers: ${e.message}")
        }
    }

    private fun unregisterBedtimeObservers() {
        try {
            contentResolver.unregisterContentObserver(bedtimeSettingsObserver)
        } catch (_: Exception) {}
        try {
            unregisterReceiver(timeTickReceiver)
        } catch (_: Exception) {}
        try {
            unregisterReceiver(screenStateReceiver)
        } catch (_: Exception) {}
    }

    private fun disableDebugModeAsync(force: Boolean = false) {
        // Skip the per-minute root round-trip when debug mode was never enabled.
        if (!force && !debugModeEnabled) return
        try {
            glyphExecutor.execute {
                try {
                    val res = RootShell.exec(DEBUG_DISABLE_CMD)
                    if (res?.exitCode == 0) {
                        debugModeEnabled = false
                        Log.d(TAG, "Glyph debug mode disabled via root")
                    } else {
                        Log.w(TAG, "Failed to disable glyph debug mode")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to disable glyph debug mode: ${e.message}")
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            // Service is shutting down.
        }
    }

    private fun initSysfsFallbackAsync() {
        if (!GlyphsActivity.isPhone1()) return
        glyphExecutor.execute {
            sysfsFallbackReady = SysfsGlyphController.init()
            Log.d(TAG, "Sysfs fallback ready=$sysfsFallbackReady")
        }
    }

    private fun initGlyphManager() {
        try {
            glyphManager = GlyphManager.getInstance(applicationContext)
            glyphManager?.init(object : GlyphManager.Callback {
                override fun onServiceConnected(componentName: ComponentName?) {
                    Log.d(TAG, "GlyphManager service connected")
                    isServiceConnected = true
                    refreshGlyphs()
                }

                override fun onServiceDisconnected(componentName: ComponentName?) {
                    Log.d(TAG, "GlyphManager service disconnected")
                    isServiceConnected = false
                    isSessionOpen = false
                    isGlyphSdkAuthorized = false
                }
            })
        } catch (e: Exception) {
            Log.e(TAG, "Failed to init GlyphManager: ${e.message}")
        }
    }

    private fun registerDevice(): Boolean {
        try {
            val gm = glyphManager ?: return false
            val targetDevice = when {
                Common.is20111() -> Glyph.DEVICE_20111
                Common.is22111() -> Glyph.DEVICE_22111
                Common.is23111() -> Glyph.DEVICE_23111
                Common.is23113() -> Glyph.DEVICE_23113
                Common.is24111() -> Glyph.DEVICE_24111
                else -> {
                    when (Build.DEVICE?.lowercase()) {
                        "spacewar" -> Glyph.DEVICE_20111
                        "pong" -> Glyph.DEVICE_22111
                        else -> null
                    }
                }
            }

            if (targetDevice == null) {
                isGlyphSdkAuthorized = false
                Log.w(TAG, "Unknown device for Glyph registration: model=${Build.MODEL} device=${Build.DEVICE}")
                return false
            }

            isGlyphSdkAuthorized = gm.register(targetDevice)
            Log.d(
                TAG,
                "Glyph SDK register result: authorized=$isGlyphSdkAuthorized target=$targetDevice model=${Build.MODEL} device=${Build.DEVICE}"
            )
            return isGlyphSdkAuthorized
        } catch (e: Exception) {
            isGlyphSdkAuthorized = false
            Log.e(TAG, "Failed to register device: ${e.message}")
            return false
        }
    }

    private fun openGlyphSession() {
        if (!isGlyphSdkAuthorized) {
            isSessionOpen = false
            Log.w(TAG, "Skip opening Glyph session: SDK not authorized")
            return
        }
        try {
            glyphManager?.openSession()
            isSessionOpen = true
            Log.d(TAG, "Glyph session opened")
        } catch (e: GlyphException) {
            Log.e(TAG, "Failed to open glyph session: ${e.message}")
            isSessionOpen = false
        }
    }

    private fun closeGlyphSession() {
        try {
            if (isSessionOpen) {
                glyphManager?.closeSession()
                Log.d(TAG, "Glyph session closed")
            }
        } catch (e: GlyphException) {
            Log.e(TAG, "Failed to close glyph session: ${e.message}")
        } finally {
            isSessionOpen = false
            // Do not keep Ketchum debug mode enabled while idle.
            disableDebugModeAsync()
        }
    }

    /**
     * Drops the local session state after the glyph service may have closed the
     * session itself (e.g. screen state changes). Tries to turn off and close the
     * session first so a stale frame cannot stay lit when the service did not
     * actually drop it.
     */
    private fun resetGlyphSession() {
        stopGlyphAnimation()
        val gm = glyphManager
        if (gm != null && isSessionOpen) {
            try {
                gm.turnOff()
                Log.d(TAG, "Glyphs turned off (session reset)")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to turn off glyphs during session reset: ${e.message}")
            }
            try {
                gm.closeSession()
                Log.d(TAG, "Glyph session closed (session reset)")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to close glyph session during reset: ${e.message}")
            }
        }
        isSessionOpen = false
    }

    // ════════════════════════════════════════
    //  Notification events
    // ════════════════════════════════════════

    private fun suppressKetchumNotificationIfNeeded(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName != KETCHUM_PKG) return false

        val key = sbn.key ?: return false
        return try {
            cancelNotification(key)
            Log.d(TAG, "Suppressed Ketchum notification: key=$key")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to suppress Ketchum notification: ${t.message}")
            false
        }
    }

    private fun suppressExistingKetchumNotifications() {
        val active = try {
            super.getActiveNotifications()
        } catch (_: Exception) {
            null
        } ?: return

        for (sbn in active) {
            suppressKetchumNotificationIfNeeded(sbn)
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return

        // Hide Ketchum foreground debug cards from the shade.
        if (suppressKetchumNotificationIfNeeded(sbn)) return

        // Check if feature is enabled
        if (!prefs.getBoolean(GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_ENABLED, false)) return

        // Cache conversations seen in notifications so the picker can list them.
        sbn.packageName?.takeIf { it.isNotBlank() }?.let {
            GlyphNotificationUtils.recordDetectedConversation(prefs, sbn, it)
        }

        // Track screen state. Non-essential custom lighting is only when screen is off,
        // but essential tracking should still work while screen is on.
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val isScreenOn = pm?.isInteractive == true

        // Resolve mapped zones, including delegated/reposted notifications.
        val resolved = resolveRuleForNotification(sbn)
        if (resolved == null) {
            val opPkg = try {
                sbn.opPkg
            } catch (_: Throwable) {
                null
            }
            Log.d(
                TAG,
                "No mapping match for notif: host=${sbn.packageName} opPkg=$opPkg key=${sbn.key}"
            )
            // A re-posted notification may stop matching (edited group title, another
            // sender): drop it so its old zones do not stay lit.
            val key = sbn.key
            val wasActive = if (key != null) synchronized(activeNotifications) {
                val was = activeNotifications.remove(key) != null
                activeEssentialNotifications.remove(key)
                was
            } else false
            if (wasActive) refreshGlyphs()
            return
        }
        val mappedPackage = resolved.first.packageName
        val key = sbn.key ?: return

        // Track Essential notifications so we can yield Glyph control to the system
        // while Essential is active.
        if (isEssentialPackage(mappedPackage)) {
            synchronized(activeNotifications) {
                activeEssentialNotifications.add(key)
            }
            if (!isScreenOn) {
                refreshGlyphs()
            }
            Log.d(TAG, "Essential notification tracked: pkg=$mappedPackage key=$key screenOn=$isScreenOn")
            return
        }

        if (isScreenOn && !prefs.getBoolean(GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_SCREEN_ON, false)) {
            val removed = synchronized(activeNotifications) {
                val hadCustom = activeNotifications.remove(key) != null
                val hadEssential = activeEssentialNotifications.remove(key)
                hadCustom || hadEssential
            }
            if (removed) refreshGlyphs()
            Log.d(TAG, "Skip notification while screen on: host=${sbn.packageName} key=$key")
            return
        }

        if (prefs.getBoolean(GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_RESPECT_DND, false) &&
            (isDndActive() || isSilentNotification(sbn))
        ) {
            Log.d(TAG, "Skip notification due to DND/silent mode: host=${sbn.packageName} key=${sbn.key}")
            return
        }

        val zones = resolved.second

        // Track this notification.
        val essentialEmpty: Boolean
        synchronized(activeNotifications) {
            // Re-insert so the most recent notification is last (highest priority).
            activeNotifications.remove(key)
            activeNotifications[key] = ActiveLighting(
                zones,
                resolved.first.animation
            )
            essentialEmpty = activeEssentialNotifications.isEmpty()
        }

        // If we missed an Essential post event (e.g., arrived while screen was on before tracking),
        // recover currently active Essential notifications from the system snapshot.
        // Dispatched to the glyph executor; the eventual refreshGlyphs() will reflect it.
        if (essentialEmpty) {
            try {
                glyphExecutor.execute { syncActiveEssentialNotificationsFromSystem() }
            } catch (_: Exception) {}
        }

        // Activate glyphs with all currently active zones merged
        refreshGlyphs()

        Log.d(
            TAG,
            "Notification posted: host=${sbn.packageName}, mapped=$mappedPackage (key=$key), zones=$zones"
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        val key = sbn.key ?: return

        val wasTrackedCustom: Boolean
        val wasTrackedEssential: Boolean
        synchronized(activeNotifications) {
            wasTrackedCustom = activeNotifications.remove(key) != null
            wasTrackedEssential = activeEssentialNotifications.remove(key)
        }

        if (wasTrackedCustom || wasTrackedEssential) {
            refreshGlyphs()
            Log.d(
                TAG,
                "Notification dismissed: ${sbn.packageName} (key=$key), custom=$wasTrackedCustom essential=$wasTrackedEssential"
            )
        }
    }

    /**
     * Rebuild glyph frame from active mapped notifications.
     * Essential notifications are represented as a fixed indicator overlay (B1 / CAMERA).
     *
     * Always dispatched to [glyphExecutor] because it performs blocking root shell calls
     * and Glyph SDK operations that must not run on the main thread.
     */
    private fun refreshGlyphs() {
        try {
            glyphExecutor.execute { refreshGlyphsBlocking() }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to dispatch refreshGlyphs: ${e.message}")
        }
    }

    private fun refreshGlyphsBlocking() {
        if (destroyed.get()) return
        if (reopenSessionOnNextRefresh) {
            reopenSessionOnNextRefresh = false
            resetGlyphSession()
        }
        // Skip expensive Essential notification sync when only showing a picker preview
        // with no real notifications tracked — avoids blocking root calls for a UI-only action.
        val previewOnly = manualPreviewZones != null && synchronized(activeNotifications) {
            activeNotifications.isEmpty() && activeEssentialNotifications.isEmpty()
        }
        if (!previewOnly) {
            syncActiveEssentialNotificationsFromSystem()
        }

        val allZones: Set<String>
        var newestAnimation = GlyphAnimation.STATIC
        synchronized(activeNotifications) {
            val activeZones = activeNotifications.values.flatMap { it.zones }
            newestAnimation = activeNotifications.values.lastOrNull()?.animation
                ?: GlyphAnimation.STATIC
            val previewZones = manualPreviewZones ?: emptySet()
            val merged = (activeZones + previewZones).toMutableSet()
            if (activeEssentialNotifications.isNotEmpty()) {
                merged.add(essentialOverlayZone())
            }
            allZones = merged.toSet()
        }

        val screenOn = (getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive == true
        val keepWithScreenOn =
            prefs.getBoolean(GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_SCREEN_ON, false)
        if (screenOn && !keepWithScreenOn) {
            turnOffGlyphs()
            return
        }

        if (isWithinGlyphBedtime() || isGlyphInterfaceDisabled()) {
            if (allZones.isNotEmpty()) {
                Log.d(TAG, "Suppress glyphs: bedtime or Glyph Interface disabled")
            }
            turnOffGlyphs()
        } else if (allZones.isEmpty()) {
            turnOffGlyphs()
        } else {
            val animation = if (manualPreviewZones != null) {
                manualPreviewAnimation ?: GlyphAnimation.STATIC
            } else {
                newestAnimation
            }
            // One intensity for the whole frame: the glyph service takes a single
            // brightness for every channel of the frame, so it is a global option.
            val intensity = if (manualPreviewZones != null) {
                manualPreviewIntensity
            } else {
                prefs.getString(
                    GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_INTENSITY,
                    GlyphIntensity.AUTO
                ) ?: GlyphIntensity.AUTO
            }
            if (animation == GlyphAnimation.STATIC) {
                stopGlyphAnimation()
                activateGlyphs(allZones, intensity)
            } else {
                startGlyphAnimation(animation, allZones, intensity)
            }
        }
    }

    private fun isWithinGlyphBedtime(): Boolean {
        return try {
            if (Settings.Global.getInt(contentResolver, GLYPH_BEDTIME_ENABLED, 0) != 1) {
                return false
            }

            val start = parseGlyphBedtimeValue(Settings.Global.getString(contentResolver, GLYPH_BEDTIME_START))
                ?: return false
            val end = parseGlyphBedtimeValue(Settings.Global.getString(contentResolver, GLYPH_BEDTIME_END))
                ?: return false
            val week = Settings.Global.getString(contentResolver, GLYPH_BEDTIME_WEEK).orEmpty()
            if (week.length != 7 || week.any { it != '0' && it != '1' }) return false

            val now = LocalTime.now()
            val todayIndex = dayToWeekIndex(DayOfWeek.from(java.time.LocalDate.now()))
            val previousIndex = (todayIndex + 6) % 7

            when {
                start == end -> week[todayIndex] == '1'
                start < end -> week[todayIndex] == '1' && now >= start && now < end
                else -> {
                    (week[todayIndex] == '1' && now >= start) ||
                        (week[previousIndex] == '1' && now < end)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to evaluate Glyph bedtime: ${e.message}")
            false
        }
    }

    private fun parseGlyphBedtimeValue(value: String?): LocalTime? {
        if (value.isNullOrBlank()) return null
        val parts = value.split(",")
        if (parts.size != 2) return null
        val hour = parts[0].toIntOrNull() ?: return null
        val minute = parts[1].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return LocalTime.of(hour, minute)
    }

    private fun isDndActive(): Boolean = try {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm != null && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
    } catch (_: Exception) {
        false
    }

    private fun isSilentNotification(sbn: StatusBarNotification): Boolean {
        val key = sbn.key ?: return false
        return try {
            val ranking = Ranking()
            getCurrentRanking()?.getRanking(key, ranking) == true &&
                ranking.importance <= NotificationManager.IMPORTANCE_LOW
        } catch (_: Exception) {
            false
        }
    }

    /** True when the system "Glyph Interface" master switch is off. */
    private fun isGlyphInterfaceDisabled(): Boolean = try {
        Settings.Global.getInt(contentResolver, GLYPH_MASTER_ENABLE, 1) == 0
    } catch (_: Exception) {
        false
    }

    private fun systemGlyphBrightness(): Int = try {
        Settings.Global.getInt(contentResolver, GLYPH_BRIGHTNESS, 2_500)
    } catch (_: Exception) {
        2_500
    }

    private fun brightnessFor(intensity: String): Int =
        GlyphIntensity.brightnessValue(intensity, systemGlyphBrightness())

    private fun dayToWeekIndex(dayOfWeek: DayOfWeek): Int {
        return when (dayOfWeek) {
            DayOfWeek.MONDAY -> 0
            DayOfWeek.TUESDAY -> 1
            DayOfWeek.WEDNESDAY -> 2
            DayOfWeek.THURSDAY -> 3
            DayOfWeek.FRIDAY -> 4
            DayOfWeek.SATURDAY -> 5
            DayOfWeek.SUNDAY -> 6
        }
    }

    // ════════════════════════════════════════
    //  Glyph control
    // ════════════════════════════════════════

    private fun getRulesForPackage(packageName: String): List<GlyphRule> =
        synchronized(mappingsLock) {
            // Check-and-publish under one lock: a rebuild racing an invalidation must
            // not resurrect the old rule set.
            val cache = mappingsCache ?: buildMappingsCache().also { mappingsCache = it }
            cache[packageName].orEmpty()
        }

    private fun resolveRuleForNotification(sbn: StatusBarNotification): Pair<GlyphRule, Set<String>>? {
        val candidates = linkedSetOf<String>()
        val conversationCandidates = GlyphNotificationUtils.extractConversationCandidates(sbn)

        val hostPkg = sbn.packageName
        if (!hostPkg.isNullOrBlank()) candidates.add(hostPkg)

        val opPkg = try {
            sbn.opPkg
        } catch (_: Throwable) {
            null
        }
        if (!opPkg.isNullOrBlank()) candidates.add(opPkg)

        val uid = try {
            sbn.uid
        } catch (_: Throwable) {
            -1
        }
        if (uid > 0) {
            val uidPackages = try {
                packageManager.getPackagesForUid(uid)?.toList().orEmpty()
            } catch (_: Throwable) {
                emptyList()
            }
            candidates.addAll(uidPackages)
        }

        val extras = sbn.notification?.extras
        val extraPackageKeys = arrayOf(
            "android.originatingPackage",
            "android.sourcePackage",
            "sourcePackage",
            "source_package",
            "originatingPackage",
            "originating_package",
            "package",
            "pkg"
        )

        if (extras != null) {
            for (key in extraPackageKeys) {
                val maybePkg = extras.getString(key)
                if (!maybePkg.isNullOrBlank()) {
                    candidates.add(maybePkg)
                }
            }
        }

        for (candidate in candidates) {
            for (rule in getRulesForPackage(candidate)) {
                if (!rule.matchesConversation(conversationCandidates)) {
                    Log.d(
                        TAG,
                        "Rule ${rule.id} ($candidate) filtered out: selected=${rule.conversations} candidates=$conversationCandidates"
                    )
                    continue
                }
                return rule to rule.zones
            }
        }

        // Wildcard rules ("*") match notifications from any app: all notifications,
        // or only the selected conversations.
        for (rule in getRulesForPackage(GlyphRule.WILDCARD_PACKAGE)) {
            if (rule.filterMode == GlyphRule.FilterMode.ALL ||
                rule.matchesConversation(conversationCandidates)
            ) {
                return rule to rule.zones
            }
        }

        // If the source is marked as Essential but not explicitly mapped,
        // still route it so refreshGlyphs can add the Essential overlay indicator.
        val essentialCandidate = candidates.firstOrNull { isEssentialPackage(it) }
        if (!essentialCandidate.isNullOrBlank()) {
            val rule = getRulesForPackage(essentialCandidate).firstOrNull()
                ?: GlyphRule(essentialCandidate, emptySet())
            return rule to rule.zones
        }

        val substituteAppName = (
            extras?.getCharSequence("android.substName")
                ?: extras?.getCharSequence("android.substituteAppName")
            )?.toString()?.trim()

        if (!substituteAppName.isNullOrEmpty()) {
            val cache = synchronized(mappingsLock) {
                mappingsCache ?: buildMappingsCache().also { mappingsCache = it }
            }
            for ((pkg, rules) in cache) {
                if (pkg == GlyphRule.WILDCARD_PACKAGE) continue
                val rule = rules.firstOrNull() ?: continue
                val label = resolveAppLabel(pkg) ?: continue
                if (label.equals(substituteAppName, ignoreCase = true)) {
                    return rule to rule.zones
                }
            }

            val essentialByLabel = essentialPackages.firstOrNull { pkg ->
                resolveAppLabel(pkg)?.equals(substituteAppName, ignoreCase = true) == true
            }
            if (!essentialByLabel.isNullOrBlank()) {
                val rule = getRulesForPackage(essentialByLabel).firstOrNull()
                    ?: GlyphRule(essentialByLabel, emptySet())
                return rule to rule.zones
            }
        }

        if (hostPkg == "android" || hostPkg?.startsWith("com.nothing") == true) {
            Log.d(
                TAG,
                "No mapping for delegated notif: host=$hostPkg opPkg=$opPkg candidates=$candidates subApp=$substituteAppName"
            )
        }

        return null
    }

    private fun essentialOverlayZone(): String {
        // Phone (2): B1 is CAMERA. Phone (1) also uses CAMERA as the closest equivalent segment.
        return "CAMERA"
    }

    private fun isEssentialPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false

        val cached = essentialPackages
        if (cached.contains(packageName)) return true

        val now = SystemClock.elapsedRealtime()
        if (!hasCompletedEssentialRefresh) {
            if (now - lastEssentialSyncAttemptMs >= ESSENTIAL_SYNC_RETRY_WINDOW_MS) {
                lastEssentialSyncAttemptMs = now
                refreshEssentialPackagesAsync(force = true)
            }
            return false
        }

        if (now - lastEssentialPackagesRefreshMs > ESSENTIAL_REFRESH_INTERVAL_MS) {
            refreshEssentialPackagesAsync(force = false)
        }
        return false
    }

    private fun refreshEssentialPackagesAsync(force: Boolean) {
        if (destroyed.get()) return
        val now = SystemClock.elapsedRealtime()
        if (!force && hasCompletedEssentialRefresh &&
            now - lastEssentialPackagesRefreshMs <= ESSENTIAL_REFRESH_INTERVAL_MS
        ) return
        if (!essentialRefreshInFlight.compareAndSet(false, true)) return

        try {
            essentialExecutor.execute {
                try {
                    val res = RootShell.exec(ESSENTIAL_LIST_CMD, timeoutMs = 12_000L)
                    if (res != null) {
                        essentialPackages = parseEssentialPackages(res.stdout)
                        hasCompletedEssentialRefresh = true
                        lastEssentialPackagesRefreshMs = SystemClock.elapsedRealtime()
                        Log.d(TAG, "Essential package cache refreshed: ${essentialPackages.size}")
                    } else {
                        Log.w(TAG, "Failed to refresh essential package cache")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Essential package refresh error: ${e.message}")
                } finally {
                    essentialRefreshInFlight.set(false)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            essentialRefreshInFlight.set(false)
        }
    }

    private fun parseEssentialPackages(raw: String): Set<String> {
        if (raw.isBlank()) return emptySet()

        val result = linkedSetOf<String>()

        for (line in raw.lineSequence()) {
            val pkg = ESSENTIAL_PACKAGE_REGEX.find(line)?.groupValues?.getOrNull(1)
            if (!pkg.isNullOrBlank()) result.add(pkg)
        }

        return result
    }

    private fun syncActiveEssentialNotificationsFromSystem() {
        val sbns = try {
            super.getActiveNotifications()
        } catch (_: Exception) {
            null
        } ?: return

        val snapshotKeys = linkedSetOf<String>()
        for (sbn in sbns) {
            val key = sbn.key
            if (!key.isNullOrBlank()) snapshotKeys.add(key)
        }

        val previouslyTrackedEssential = synchronized(activeNotifications) {
            activeEssentialNotifications.toSet()
        }

        val essentialKeys = linkedSetOf<String>()

        // Preserve already-tracked Essential keys if they are still present in the active
        // notification snapshot. Some Nothing Essential notifications can no longer be
        // resolved back to their originating package when read via getActiveNotifications(),
        // but their notification key still remains stable until the notification is truly gone.
        essentialKeys.addAll(previouslyTrackedEssential.filter { it in snapshotKeys })

        for (sbn in sbns) {
            val resolved = resolveRuleForNotification(sbn) ?: continue
            if (isEssentialPackage(resolved.first.packageName)) {
                val key = sbn.key
                if (!key.isNullOrBlank()) essentialKeys.add(key)
            }
        }

        synchronized(activeNotifications) {
            activeEssentialNotifications.clear()
            activeEssentialNotifications.addAll(essentialKeys)
        }

        Log.d(
            TAG,
            "Synced active essential notifications: ${essentialKeys.size} keys=$essentialKeys snapshot=$snapshotKeys preserved=${previouslyTrackedEssential.intersect(snapshotKeys)}"
        )
    }

    private fun resolveAppLabel(packageName: String): String? {
        appLabelCache[packageName]?.let { return it }

        return try {
            val ai = packageManager.getApplicationInfo(packageName, 0)
            val label = packageManager.getApplicationLabel(ai).toString()
            appLabelCache[packageName] = label
            label
        } catch (_: Exception) {
            null
        }
    }

    private fun buildMappingsCache(): Map<String, List<GlyphRule>> =
        GlyphRuleStore.load(prefs).groupBy { it.packageName }

    fun invalidateMappingsCache() {
        synchronized(mappingsLock) {
            mappingsCache = null
        }
        appLabelCache.clear()
    }

    private fun setManualPreviewZones(zones: Set<String>?) {
        val normalized = zones?.toSet()?.filter { it.isNotBlank() }?.toSet()
        manualPreviewZones = if (normalized.isNullOrEmpty()) null else normalized
        manualPreviewAnimation = null
        manualPreviewIntensity = GlyphIntensity.AUTO
        refreshGlyphs()
    }

    private fun setManualPreview(animation: String?, zones: Set<String>?, intensity: String = GlyphIntensity.AUTO) {
        val normalized = zones?.toSet()?.filter { it.isNotBlank() }?.toSet()
        manualPreviewZones = if (normalized.isNullOrEmpty()) null else normalized
        manualPreviewAnimation = animation?.takeIf { it in GlyphAnimation.ALL }
        manualPreviewIntensity = intensity.takeIf { it in GlyphIntensity.ALL } ?: GlyphIntensity.AUTO
        refreshGlyphs()
    }

    /** Opens the glyph session if needed. Returns true when the SDK can be driven. */
    private fun ensureGlyphSession(): Boolean {
        if (glyphManager == null) return false
        if (!isServiceConnected) return false
        if (!isSessionOpen) {
            Log.d(TAG, "Preparing Glyph SDK authorization")
            enableDebugModeSync()
            if (!registerDevice()) {
                Log.w(TAG, "SDK register failed; will try sysfs fallback if available")
                return false
            }
            openGlyphSession()
        }
        return isGlyphSdkAuthorized && isSessionOpen
    }

    /** Applies [zones] once (empty turns the glyphs off), keeping the session open. */
    private fun applyZones(zones: Set<String>, intensity: String = GlyphIntensity.AUTO) {
        val gm = glyphManager
        val brightness = brightnessFor(intensity)

        if (gm != null && ensureGlyphSession()) {
            try {
                val builder = gm.glyphFrameBuilder
                if (builder != null) {
                    val isPhone1Channels = resolvePhone1ChannelMode()
                    // The Nothing service expects one brightness value per channel,
                    // indexed by channel id (0 = off, up to 4095).
                    for (zone in zones) {
                        for (channel in channelsForZone(zone, isPhone1Channels)) {
                            builder.buildChannel(channel, brightness)
                        }
                    }
                    gm.toggle(builder.build())
                    return
                }
                Log.w(TAG, "Glyph frame builder unavailable")
            } catch (e: Exception) {
                Log.e(TAG, "SDK activation failed, will try sysfs fallback: ${e.message}")
            }
        }

        // Sysfs fallback (Phone (1) only).
        if (GlyphsActivity.isPhone1() && sysfsFallbackReady) {
            try {
                if (zones.isEmpty()) {
                    SysfsGlyphController.turnOff()
                    sysfsFallbackActive = false
                    return
                }
                val zoneFlags = zonesToPhone1Flags(zones)
                if (!zoneFlags.any { it }) {
                    Log.d(TAG, "No Phone(1) zones resolved from $zones; skipping sysfs write")
                    return
                }
                SysfsGlyphController.activateZones(zoneFlags, brightness)
                sysfsFallbackActive = true
                Log.d(TAG, "Glyphs activated via sysfs for zones: $zones")
                return
            } catch (e: Exception) {
                Log.e(TAG, "Sysfs activation failed: ${e.message}")
            }
        }

        if (gm == null || !isServiceConnected) {
            Log.w(TAG, "Skip glyph activation: SDK unavailable and no sysfs fallback. zones=$zones")
        }
    }

    private fun activateGlyphs(zones: Set<String>, intensity: String = GlyphIntensity.AUTO) {
        applyZones(zones, intensity)
        Log.d(TAG, "Glyphs activated for zones: $zones intensity=$intensity")
    }

    /**
     * Plays [animation] over [zones] until the next refresh cancels it.
     * Frames go through the glyph executor so SDK calls stay serialized.
     */
    private fun startGlyphAnimation(
        animation: String,
        zones: Set<String>,
        intensity: String = GlyphIntensity.AUTO
    ) {
        stopGlyphAnimation()
        if (destroyed.get()) return
        val frames = GlyphAnimator.framesFor(animation, zones)
        if (frames.isEmpty()) {
            activateGlyphs(zones, intensity)
            return
        }

        val generation = ++animationGeneration
        var index = 0
        val runnable = object : Runnable {
            override fun run() {
                if (destroyed.get() || generation != animationGeneration) return
                val frame = frames[index % frames.size]
                index++
                if (frame.durationMs == Long.MAX_VALUE) {
                    try {
                        glyphExecutor.execute {
                            if (destroyed.get() || generation != animationGeneration) return@execute
                            applyZones(frame.zones, intensity)
                        }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {}
                    return
                }
                try {
                    glyphExecutor.execute {
                        if (destroyed.get() || generation != animationGeneration) return@execute
                        applyZones(frame.zones, intensity)
                    }
                } catch (_: java.util.concurrent.RejectedExecutionException) {
                    return
                }
                handler.postDelayed(this, frame.durationMs)
            }
        }
        animationRunnable = runnable
        handler.post(runnable)
        Log.d(TAG, "Started glyph animation: $animation zones=$zones")
    }

    private fun stopGlyphAnimation() {
        animationGeneration++
        animationRunnable?.let { handler.removeCallbacks(it) }
        animationRunnable = null
    }

    /**
     * Map user-facing Phone (1) zone names to the 5-element boolean array
     * SysfsGlyphController.activateZones() expects.
     * Index: 0=A1 Camera, 1=B1 Diagonal, 2=C1-C4 Battery, 3=D1 Center, 4=E1 Bottom.
     */
    private fun zonesToPhone1Flags(zones: Set<String>): BooleanArray {
        val flags = BooleanArray(SysfsGlyphController.PHONE1_ZONE_COUNT)
        for (zone in zones) {
            when (zone) {
                "CAMERA" -> flags[0] = true
                "DIAGONAL" -> flags[1] = true
                "BATTERY" -> flags[2] = true
                "CENTER" -> flags[3] = true
                "BOTTOM" -> flags[4] = true
                else -> Log.w(TAG, "Unknown Phone(1) zone for sysfs fallback: $zone")
            }
        }
        return flags
    }

    private fun resolvePhone1ChannelMode(): Boolean {
        val physicalPhone1 = GlyphsActivity.isPhone1()
        val physicalPhone2 = GlyphsActivity.isPhone2()
        val uiPhone1 = GlyphsActivity.isPhone1ForGlyphUi(this)

        return when {
            // Phone (1) cannot safely emit Phone (2)-only channels.
            physicalPhone1 -> true
            // Phone (2) can test both channel semantics safely.
            physicalPhone2 -> uiPhone1
            else -> uiPhone1
        }
    }

    private fun channelsForZone(zone: String, isPhone1: Boolean): List<Int> {
        val channels = mutableListOf<Int>()
        if (isPhone1) {
            when (zone) {
                "CAMERA" -> channels.add(CH_P1_A1)
                "DIAGONAL" -> channels.add(CH_P1_B1)
                "BATTERY" -> channels.addAll(CH_P1_C1_TO_C4)
                "CENTER" -> channels.addAll(CH_P1_D1_1_TO_D1_8)
                "BOTTOM" -> channels.add(CH_P1_E1)
                else -> Log.w(TAG, "Unknown Phone(1) zone: $zone")
            }
        } else {
            when (zone) {
                "TOP_LEFT" -> channels.add(CH_P2_A1)
                "TOP_RIGHT" -> channels.add(CH_P2_A2)
                "CAMERA" -> channels.add(CH_P2_B1)
                "STRIP_LEFT" -> channels.add(CH_P2_C2)
                "STRIP_RIGHT" -> channels.addAll(CH_P2_C1)
                "STRIP" -> {
                    // Backward compatibility for old saved mappings.
                    channels.addAll(CH_P2_C1)
                    channels.add(CH_P2_C2)
                }
                "CURVE_LEFT" -> channels.add(CH_P2_C3)
                "CURVE_BOTTOM_LEFT" -> channels.add(CH_P2_C4)
                "CURVE_BOTTOM_RIGHT" -> channels.add(CH_P2_C5)
                "CURVE_RIGHT" -> channels.add(CH_P2_C6)
                "CURVE" -> {
                    // Backward compatibility for old saved mappings.
                    channels.add(CH_P2_C2)
                    channels.add(CH_P2_C3)
                    channels.add(CH_P2_C4)
                    channels.add(CH_P2_C5)
                    channels.add(CH_P2_C6)
                }
                "USB" -> channels.addAll(CH_P2_D1_1_TO_D1_8)
                "BOTTOM" -> channels.add(CH_P2_E1)
                else -> Log.w(TAG, "Unknown Phone(2) zone: $zone")
            }
        }
        return channels
    }

    private fun turnOffGlyphs() {
        stopGlyphAnimation()
        try {
            if (isSessionOpen) {
                glyphManager?.turnOff()
                Log.d(TAG, "Glyphs turned off")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to turn off glyphs: ${e.message}")
        } finally {
            // Release SDK control when idle so Nothing OS features (e.g. music visualizer)
            // can acquire the Glyph session.
            closeGlyphSession()
        }
        if (sysfsFallbackActive) {
            try {
                SysfsGlyphController.turnOff()
                Log.d(TAG, "Sysfs glyphs turned off")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to turn off sysfs glyphs: ${e.message}")
            } finally {
                sysfsFallbackActive = false
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.d(TAG, "Notification listener connected")
        invalidateMappingsCache()
        try {
            glyphExecutor.execute {
                suppressExistingKetchumNotifications()
                refreshGlyphsBlocking()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to dispatch onListenerConnected work: ${e.message}")
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        Log.d(TAG, "Notification listener disconnected")
        synchronized(activeNotifications) {
            activeNotifications.clear()
            activeEssentialNotifications.clear()
        }
        manualPreviewZones = null
        try {
            glyphExecutor.execute { turnOffGlyphs() }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to dispatch turnOffGlyphs: ${e.message}")
        }
    }
}
