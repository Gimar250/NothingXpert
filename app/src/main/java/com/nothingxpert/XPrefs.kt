package com.nothingxpert

import android.content.Context
import android.content.SharedPreferences
import com.crossbowffs.remotepreferences.RemotePreferences
import de.robv.android.xposed.XposedBridge
import java.util.concurrent.CopyOnWriteArrayList

object XPrefs {
    private const val TAG = "NothingXpert"
    private const val AUTHORITY = RemotePrefProvider.AUTHORITY
    private const val PREF_FILE = RemotePrefProvider.PREF_FILE
    
    @Volatile
    var prefs: RemotePreferences? = null
        private set
    
    @Volatile
    private var prefsInitialized = false
    private val initLock = Any()
    private val preferenceChangeListeners = CopyOnWriteArrayList<OnPreferenceUpdateListener>()
    
    private val sharedPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        XposedBridge.log("$TAG: Preference changed: $key")
        notifyPreferenceUpdate(key)
    }
    
    fun init(context: Context) {
        if (prefsInitialized) return
        synchronized(initLock) {
            if (prefsInitialized) return
            try {
                prefs = RemotePreferences(context, AUTHORITY, PREF_FILE, true)
                prefsInitialized = true
                XposedBridge.log("$TAG: RemotePreferences initialized")
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: Failed to init RemotePreferences: $t")
            }
        }
    }
    
    fun registerPreferenceChangeListener() {
        try {
            prefs?.registerOnSharedPreferenceChangeListener(sharedPrefsListener)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG: Failed to register pref listener: $t")
        }
    }
    
    fun addOnPreferenceUpdateListener(listener: OnPreferenceUpdateListener) {
        if (!preferenceChangeListeners.contains(listener)) {
            preferenceChangeListeners.add(listener)
        }
    }
    
    fun removeOnPreferenceUpdateListener(listener: OnPreferenceUpdateListener) {
        preferenceChangeListeners.remove(listener)
    }
    
    private fun notifyPreferenceUpdate(key: String?) {
        preferenceChangeListeners.forEach { listener ->
            try {
                listener.onPreferenceUpdated(key)
            } catch (t: Throwable) {
                XposedBridge.log("$TAG: Error notifying listener: $t")
            }
        }
    }
    
    fun getBoolean(key: String, defValue: Boolean): Boolean =
        getBooleanOrNull(key, defValue) ?: defValue

    fun getBooleanOrNull(key: String, defValue: Boolean): Boolean? {
        val remote = prefs ?: return null
        return try {
            if (remote.contains(key)) remote.getBoolean(key, defValue) else null
        } catch (_: Throwable) {
            null
        }
    }
    
    fun getString(key: String, defValue: String): String =
        getStringOrNull(key) ?: defValue

    fun getStringOrNull(key: String): String? {
        val remote = prefs ?: return null
        return try {
            remote.getString(key, null)
        } catch (_: Throwable) {
            null
        }
    }
    
    fun getInt(key: String, defValue: Int): Int =
        getIntOrNull(key, defValue) ?: defValue

    fun getIntOrNull(key: String, defValue: Int): Int? {
        val remote = prefs ?: return null
        return try {
            if (remote.contains(key)) remote.getInt(key, defValue) else null
        } catch (_: Throwable) {
            null
        }
    }
    
    fun getStringSet(key: String, defValue: Set<String>): Set<String> =
        getStringSetOrNull(key) ?: defValue

    fun getStringSetOrNull(key: String): Set<String>? {
        val remote = prefs ?: return null
        return try {
            if (remote.contains(key)) remote.getStringSet(key, null) else null
        } catch (_: Throwable) {
            null
        }
    }
    
    fun interface OnPreferenceUpdateListener {
        fun onPreferenceUpdated(key: String?)
    }
}
