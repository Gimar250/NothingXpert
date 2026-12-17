package com.nothingxpert

import android.content.Context
import android.content.SharedPreferences

/**
 * Single source of truth for this app's preferences.
 *
 * They live in device-protected storage: unlike credential-encrypted storage it is
 * readable both before and after the user unlocks, so the settings UI, the services
 * started at boot and the Xposed hooks all see the same file.
 */
object AppPrefs {
    fun get(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences("${HookEntry.MODULE_PKG}_preferences", Context.MODE_PRIVATE)
}
