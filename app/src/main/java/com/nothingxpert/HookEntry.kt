package com.nothingxpert

import android.content.Context
import android.util.Log
import androidx.core.content.ContextCompat
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import com.nothingxpert.hooks.*

/**
 * Main entry point for NothingXpert Xposed module.
 * Dispatches hook installation to specialized hook modules.
 */
class HookEntry : IXposedHookLoadPackage, XPrefs.OnPreferenceUpdateListener {
    
    private val hooks = listOf(
        KeyguardHooks(),
        VolumeHooks(),
        SafeVolumeHooks(),
        PowerButtonHooks(),
        PlugWakeHooks(),
        SecureFlagHooks(),
        NavbarHooks(),
        PowerMenuHooks(),
        LauncherHooks(),
        AppLockHooks(),
        NotificationHooks(),
        SystemHooks(),
        FloatingWindowHooks(),
        DepthWallpaperHooks()
    )
    
    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        val pkg = lpparam.packageName
        
        // Initialize module on first load
        if (!initialized) {
            initialized = true
            XposedBridge.log("NothingXpert: Module loaded, installing hooks...")
            runCatching { Log.i("NothingXpert", "Module loaded, installing hooks...") }
        }
        
        // Store SystemUI classloader for tap position methods
        if (pkg == SYSTEMUI_PKG) {
            KeyguardHooks.systemUiClassLoader = lpparam.classLoader
        }

        // Initialize XPrefs early in every hooked app process (not system_server,
        // which initializes it through NotificationHooks and adds the listener at systemReady).
        if (pkg != "android") {
            initializeXPrefs(lpparam)
        }

        // Install all hooks
        hooks.forEach { hook ->
            try {
                hook.install(lpparam)
            } catch (t: Throwable) {
                XposedBridge.log("NothingXpert: ${hook.tag} installation failed: $t")
            }
        }
        
        // Defer IME toggle receiver and remote-pref listener until systemReady
        // (IActivityManager and IContentService are null during handleLoadPackage("android")).
        if (pkg == "android") {
            deferSystemServerInit(lpparam)
        }
    }

    private fun deferSystemServerInit(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            val amsClass = XposedHelpers.findClass(
                "com.android.server.am.ActivityManagerService",
                lpparam.classLoader
            )
            XposedBridge.hookAllMethods(
                amsClass,
                "systemReady",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        registerImeToggleReceiver()
                        KeyActions.registerReceiver(BaseHook.getSystemContext())
                        if (XPrefs.prefs != null) {
                            XPrefs.addOnPreferenceUpdateListener(this@HookEntry)
                            XPrefs.registerPreferenceChangeListener()
                            SecureFlagHooks.refreshFromPrefs()
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("NothingXpert: Failed to hook ActivityManagerService.systemReady: $t")
        }
    }
    
    private fun initializeXPrefs(lpparam: XC_LoadPackage.LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                android.app.Instrumentation::class.java,
                "callApplicationOnCreate",
                android.app.Application::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.args.getOrNull(0) as? Context ?: return
                        synchronized(prefsInitLock) {
                            if (xPrefsInitializedInProcess) return
                            try {
                                XPrefs.init(app.applicationContext)
                                XPrefs.addOnPreferenceUpdateListener(this@HookEntry)
                                XPrefs.registerPreferenceChangeListener()
                                BaseHook.useRemotePrefs = true
                                xPrefsInitializedInProcess = true
                                SecureFlagHooks.refreshFromPrefs()
                                runCatching {
                                    Log.i(
                                        "NothingXpert",
                                        "XPrefs initialized in ${lpparam.packageName} via Instrumentation.callApplicationOnCreate"
                                    )
                                }
                            } catch (t: Throwable) {
                                XposedBridge.log("NothingXpert: Failed to initialize XPrefs: $t")
                                BaseHook.useRemotePrefs = false
                                runCatching {
                                    Log.e(
                                        "NothingXpert",
                                        "Failed to initialize XPrefs in ${lpparam.packageName}",
                                        t
                                    )
                                }
                            }
                        }
                    }
                }
            )
        } catch (t: Throwable) {
            XposedBridge.log("NothingXpert: Failed to hook for XPrefs: $t")
            runCatching {
                Log.e(
                    "NothingXpert",
                    "Failed to hook for XPrefs in ${lpparam.packageName}",
                    t
                )
            }
        }
    }
    
    override fun onPreferenceUpdated(key: String?) {
        BaseHook.clearCache(key)
        if (key == SystemHooks.PREF_SHAKE_TORCH) {
            SystemHooks.refreshFromPrefs()
        }
        if (key == SystemHooks.PREF_LOCKSCREEN_FLASHLIGHT_TAP) {
            SystemHooks.refreshLockscreenFlashlightIndication()
        }
        if (key == PlugWakeHooks.PREF_NO_WAKE_ON_PLUG) {
            PlugWakeHooks.refreshFromPrefs()
        }
        if (key == SafeVolumeHooks.PREF_DISABLE_SAFE_VOLUME_WARNING) {
            SafeVolumeHooks.refreshFromPrefs()
        }
        if (key == FloatingWindowHooks.PREF_FLOATING_WINDOW_ENABLED ||
            key == FloatingWindowHooks.PREF_FLOATING_WINDOW_SIZE) {
            FloatingWindowHooks.refreshFromPrefs()
        }
        if (key == null || key == SecureFlagHooks.PREF_ALLOW_SECURE) {
            SecureFlagHooks.refreshFromPrefs()
        }
        if (key == null || key == "pref_locked_packages") {
            AppLockHooks.lockedPackagesSnapshot = null
        }
        if (key == null || key == "pref_undismissable_packages") {
            NotificationHooks.undismissableSnapshot = null
        }
        if (key == null || key == NotificationHooks.PREF_DISABLE_ESSENTIAL_SUGGESTIONS) {
            NotificationHooks.onEssentialSuggestionsPrefChanged()
        }
        if (key == DepthWallpaperHooks.PREF_DEPTH_ENABLED ||
            key == DepthWallpaperHooks.PREF_DEPTH_IMAGE ||
            key == DepthWallpaperHooks.PREF_DEPTH_OPACITY) {
            DepthWallpaperHooks.refreshFromPrefs()
        }
    }
    
    private fun registerImeToggleReceiver() {
        val ctx = BaseHook.getSystemContext() ?: return
        synchronized(imeLock) {
            if (imeReceiverRegistered) return
            try {
                val filter = android.content.IntentFilter(ACTION_IME_BAR_TOGGLED)
                val receiver = object : android.content.BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: android.content.Intent?) {
                        if (intent?.action != ACTION_IME_BAR_TOGGLED) return
                        forceStopPackage(ctx, GBOARD_PKG)
                    }
                }
                ContextCompat.registerReceiver(
                    ctx,
                    receiver,
                    filter,
                    "com.nothingxpert.permission.APP_LOCK",
                    null,
                    ContextCompat.RECEIVER_EXPORTED
                )
                imeReceiver = receiver
                imeReceiverContext = ctx
                imeReceiverRegistered = true
                XposedBridge.log("NothingXpert: IME toggle receiver registered")
            } catch (t: Throwable) {
                XposedBridge.log("NothingXpert: Failed to register IME toggle receiver: $t")
            }
        }
    }
    
    private fun forceStopPackage(context: Context, pkg: String) {
        try {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return
            val method = am.javaClass.getMethod("forceStopPackage", String::class.java)
            method.invoke(am, pkg)
            XposedBridge.log("NothingXpert: force-stopped $pkg")
        } catch (t: Throwable) {
            XposedBridge.log("NothingXpert: force-stop failed for $pkg: $t")
        }
    }
    
    companion object {
        const val MODULE_PKG = "com.nothingxpert"
        const val ACTION_KEY_ACTIONS_CHANGED = "com.nothingxpert.action.KEY_ACTIONS_CHANGED"
        const val ACTION_SAFE_VOLUME_CHANGED = "com.nothingxpert.action.SAFE_VOLUME_CHANGED"
        const val SYSTEMUI_PKG = "com.android.systemui"
        const val GBOARD_PKG = "com.google.android.inputmethod.latin"
        const val ACTION_IME_BAR_TOGGLED = "com.nothingxpert.action.IME_BAR_TOGGLED"
        const val EXTRA_IME_BAR_ENABLED = "enabled"
        const val PREF_HIDE_IME_BAR = "pref_hide_ime_bar"
        const val PREF_UNDISMISSABLE_NOTIFS = "pref_undismissable_notifs"
        const val UNDISMISSABLE_PACKAGES = "pref_undismissable_packages"

        @Volatile private var initialized = false
        @Volatile private var xPrefsInitializedInProcess = false
        private val prefsInitLock = Any()
        @Volatile private var imeReceiverRegistered = false
        @Volatile private var imeReceiver: android.content.BroadcastReceiver? = null
        @Volatile private var imeReceiverContext: Context? = null

        fun unregisterImeReceiver() {
            synchronized(imeLock) {
                if (!imeReceiverRegistered) return
                try {
                    val ctx = imeReceiverContext ?: return
                    val recv = imeReceiver ?: return
                    ctx.unregisterReceiver(recv)
                    imeReceiver = null
                    imeReceiverContext = null
                    imeReceiverRegistered = false
                } catch (_: Throwable) {}
            }
        }
    }

    private object imeLock
}
