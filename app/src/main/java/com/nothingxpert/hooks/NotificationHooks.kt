package com.nothingxpert.hooks

import android.service.notification.StatusBarNotification
import com.nothingxpert.XPrefs
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.ref.WeakReference

class NotificationHooks : BaseHook() {
    override val tag = "Notification"

    override fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        when (lpparam.packageName) {
            SYSTEMUI_PKG -> {
                // Always install the hook - check preference inside the hook callback
                installUndismissableNotificationsHook(lpparam.classLoader)
                installEssentialSuggestionHook(lpparam.classLoader)
            }
            "android" -> {
                // System server: notification sound/vibration behavior
                installUnobtrusiveNotificationsHook(lpparam)
            }
        }
    }

    private fun installEssentialSuggestionHook(classLoader: ClassLoader) {
        safeHook("NTEssentialNotificationSuggestionManager") {
            val managerClass = XposedHelpers.findClassIfExists(
                ESSENTIAL_SUGGESTION_MANAGER_CLASS,
                classLoader
            )
            if (managerClass == null) {
                log("NTEssentialNotificationSuggestionManager not found; essential suggestion toggle disabled")
                return@safeHook
            }

            XposedBridge.hookAllConstructors(
                managerClass,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        suggestionManagerRef = WeakReference(param.thisObject)
                    }
                }
            )

            XposedBridge.hookAllMethods(
                managerClass,
                "isEssentialSuggestionNotification",
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (suggestionManagerRef?.get() == null) {
                            suggestionManagerRef = WeakReference(param.thisObject)
                        }
                        if (isEssentialSuggestionsDisabled()) {
                            param.result = false
                        }
                    }
                }
            )

            val skipWhenDisabledMethods = listOf(
                "processNewNotification",
                "onNotificationPosted",
                "onNotificationRemoved",
                "onNotificationTap",
                "onNotificationReply",
                "onNotificationRankingUpdate",
                "updatePickupSuggestionRule"
            )
            for (methodName in skipWhenDisabledMethods) {
                XposedBridge.hookAllMethods(
                    managerClass,
                    methodName,
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (suggestionManagerRef?.get() == null) {
                                suggestionManagerRef = WeakReference(param.thisObject)
                            }
                            if (isEssentialSuggestionsDisabled()) {
                                param.result = null
                            }
                        }
                    }
                )
            }
        }
    }

    private fun installUndismissableNotificationsHook(classLoader: ClassLoader) {
        safeHook("StatusBarNotification.isNonDismissable") {
            try {
                val sbnClass = XposedHelpers.findClass("android.service.notification.StatusBarNotification", classLoader)
                XposedHelpers.findAndHookMethod(
                    sbnClass,
                    "isNonDismissable",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            // Use process-local snapshot to avoid hitting the synchronized
                            // pref cache on every single notification isNonDismissable check.
                            val undismissablePackages = undismissableSnapshot
                                ?: getPreferenceStringSet("pref_undismissable_packages", emptySet())
                                    .also { undismissableSnapshot = it }
                            if (undismissablePackages.isEmpty()) return

                            val sbn = param.thisObject
                            val pkg = XposedHelpers.getObjectField(sbn, "packageName") as? String ?: return

                            if (undismissablePackages.contains(pkg)) {
                                param.result = true
                            }
                        }
                    }
                )
            } catch (t: Throwable) {
                log("Failed to hook StatusBarNotification: $t")
            }
        }
    }

    private fun installUnobtrusiveNotificationsHook(lpparam: XC_LoadPackage.LoadPackageParam) {
        safeHook("NotificationAttentionHelper (unobtrusive)") {
            initRemotePrefsForSystemServer()
            val helperClass = XposedHelpers.findClassIfExists(
                "com.android.server.notification.NotificationAttentionHelper",
                lpparam.classLoader
            )
            if (helperClass == null) {
                log("NotificationAttentionHelper not found; unobtrusive notifications disabled")
                return@safeHook
            }

            // Target the real alerting methods (NothingOS uses NotificationAttentionHelper -> playSound/playVibration/vibrate).
            hookSilenceMethod(helperClass, "playSound", returnsBoolean = true)
            hookSilenceMethod(helperClass, "playVibration", returnsBoolean = true)
            hookSilenceMethod(helperClass, "vibrate", returnsBoolean = false)
        }
    }

    private fun initRemotePrefsForSystemServer() {
        if (remotePrefsInitAttempted) return
        remotePrefsInitAttempted = true
        val ctx = getSystemContext() ?: return
        try {
            XPrefs.init(ctx.applicationContext)
            // Do not register content observer yet; IContentService is null during handleLoadPackage("android").
            // HookEntry calls registerPreferenceChangeListener() once ActivityManagerService.systemReady completes.
            useRemotePrefs = true
            log("RemotePreferences enabled for system_server prefs")
        } catch (t: Throwable) {
            useRemotePrefs = false
            log("RemotePreferences init failed in system_server: $t")
        }
    }

    private fun hookSilenceMethod(targetClass: Class<*>, methodName: String, returnsBoolean: Boolean) {
        safeHook("${targetClass.name}.$methodName") {
            XposedBridge.hookAllMethods(
                targetClass,
                methodName,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!getPreferenceBoolean(PREF_UNOBTRUSIVE_SCREEN_ON, false)) return
                        if (!isHelperScreenOnAndUserPresent(param.thisObject)) return
                        param.result = if (returnsBoolean) false else null
                    }
                }
            )
        }
    }

    private fun isHelperScreenOnAndUserPresent(helper: Any?): Boolean {
        if (helper == null) return false
        return try {
            val screenOn = XposedHelpers.getBooleanField(helper, "mScreenOn")
            val userPresent = XposedHelpers.getBooleanField(helper, "mUserPresent")
            screenOn && userPresent
        } catch (_: Throwable) {
            false
        }
    }

    companion object {
        const val PREF_DISABLE_ESSENTIAL_SUGGESTIONS = "pref_disable_essential_suggestions"
        private const val ESSENTIAL_SUGGESTION_MANAGER_CLASS =
            "com.nothing.systemui.statusbar.notification.NTEssentialNotificationSuggestionManager"
        private const val PREF_UNOBTRUSIVE_SCREEN_ON = "pref_unobtrusive_notifs_screen_on"
        @Volatile private var remotePrefsInitAttempted: Boolean = false

        // Snapshot of the undismissable packages set. Avoids hitting the synchronized
        // pref cache on every notification event. Cleared by HookEntry on pref change.
        @Volatile var undismissableSnapshot: Set<String>? = null

        @Volatile private var suggestionManagerRef: WeakReference<Any>? = null
        @Volatile private var disableEssentialSuggestionsSnapshot: Boolean? = null

        private fun isEssentialSuggestionsDisabled(): Boolean {
            return disableEssentialSuggestionsSnapshot
                ?: getPreferenceBoolean(PREF_DISABLE_ESSENTIAL_SUGGESTIONS, false)
                    .also { disableEssentialSuggestionsSnapshot = it }
        }

        fun onEssentialSuggestionsPrefChanged() {
            val disabled = getPreferenceBoolean(PREF_DISABLE_ESSENTIAL_SUGGESTIONS, false)
            disableEssentialSuggestionsSnapshot = disabled
            val manager = suggestionManagerRef?.get() ?: return
            try {
                if (disabled) {
                    XposedHelpers.callMethod(manager, "dispatchRebuildList")
                } else {
                    XposedHelpers.callMethod(manager, "updatePickupSuggestionRule")
                }
            } catch (t: Throwable) {
                XposedBridge.log("NothingXpert/Notification: Failed to refresh essential suggestions: $t")
            }
        }
    }
}
