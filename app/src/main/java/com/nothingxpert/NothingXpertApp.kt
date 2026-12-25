package com.nothingxpert

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import com.google.android.material.color.DynamicColors
import com.nothingxpert.hooks.KeyActions
import com.nothingxpert.hooks.SafeVolumeHooks

class NothingXpertApp : Application() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(LocaleHelper.setLocale(base))
    }

    override fun onCreate() {
        super.onCreate()
        DynamicColors.applyToActivitiesIfAvailable(this)
        // Ensure locale is set
        LocaleHelper.setLocale(this)
        registerKeyActionBroadcaster()
    }

    /**
     * Key remaps are applied in system_server, which cannot read this app's preferences
     * (SELinux) and must not query the settings provider from its key handlers. Broadcast
     * the values so it can keep a safe in-memory copy.
     */
    private val keyActionListeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()

    private fun registerKeyActionBroadcaster() {
        val prefs = AppPrefs.get(this)
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KeyActions.PREF_VOLUME_UP ||
                key == KeyActions.PREF_VOLUME_DOWN ||
                key == KeyActions.PREF_POWER_HOLD ||
                key == KeyActions.PREF_APPLY_SCREEN_ON
            ) {
                sendKeyActions(prefs)
            }
            if (key == SafeVolumeHooks.PREF_DISABLE_SAFE_VOLUME_WARNING) {
                sendSafeVolumePreference(prefs)
            }
        }
        keyActionListeners += listener
        prefs.registerOnSharedPreferenceChangeListener(listener)
        sendKeyActions(prefs)
        sendSafeVolumePreference(prefs)
    }

    private fun sendSafeVolumePreference(prefs: SharedPreferences) {
        val intent = Intent(HookEntry.ACTION_SAFE_VOLUME_CHANGED)
            .setPackage("android")
            .putExtra(
                SafeVolumeHooks.PREF_DISABLE_SAFE_VOLUME_WARNING,
                prefs.getBoolean(SafeVolumeHooks.PREF_DISABLE_SAFE_VOLUME_WARNING, false)
            )
        sendBroadcast(intent)
    }

    private fun sendKeyActions(prefs: SharedPreferences) {
        val intent = Intent(HookEntry.ACTION_KEY_ACTIONS_CHANGED)
            .setPackage("android")
            .putExtra(KeyActions.PREF_VOLUME_UP, prefs.getString(KeyActions.PREF_VOLUME_UP, "0")?.toIntOrNull() ?: 0)
            .putExtra(KeyActions.PREF_VOLUME_DOWN, prefs.getString(KeyActions.PREF_VOLUME_DOWN, "0")?.toIntOrNull() ?: 0)
            .putExtra(KeyActions.PREF_POWER_HOLD, prefs.getString(KeyActions.PREF_POWER_HOLD, "0")?.toIntOrNull() ?: 0)
            .putExtra(
                KeyActions.PREF_APPLY_SCREEN_ON,
                if (prefs.getBoolean(KeyActions.PREF_APPLY_SCREEN_ON, false)) 1 else 0
            )
        sendBroadcast(intent)
    }
}
