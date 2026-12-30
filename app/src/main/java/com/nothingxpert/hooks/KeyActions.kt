package com.nothingxpert.hooks

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.nothingxpert.HookEntry
import java.io.File

/**
 * Last known values of the button remap preferences.
 *
 * The key handlers run in hot paths of system_server, so they must never query the
 * settings provider there (it can block while the user is locked, and the app may
 * write a different copy of the preferences than the one it serves). The settings UI
 * broadcasts the values whenever they change; system_server keeps them in memory and
 * persists them so they survive until the app is opened again.
 */
object KeyActions {
    const val PREF_VOLUME_UP = "pref_volume_up_action"
    const val PREF_VOLUME_DOWN = "pref_volume_down_action"
    const val PREF_POWER_HOLD = "pref_power_hold_action"
    const val PREF_APPLY_SCREEN_ON = "pref_apply_remaps_screen_on"

    const val ACTION_DEFAULT = 0
    const val ACTION_NONE = -1
    const val ACTION_TORCH = 1
    const val ACTION_MEDIA_PLAY_PAUSE = 5
    const val ACTION_MEDIA_NEXT = 6
    const val ACTION_MEDIA_PREV = 7
    const val ACTION_POWER_MENU = 8

    private val keys = listOf(PREF_VOLUME_UP, PREF_VOLUME_DOWN, PREF_POWER_HOLD, PREF_APPLY_SCREEN_ON)
    private val cacheFile = File("/data/system/nothingxpert_key_actions")

    @Volatile private var registered = false
    private val registerLock = Any()

    @Volatile var volumeUp = ACTION_DEFAULT
    @Volatile var volumeDown = ACTION_DEFAULT
    @Volatile var powerHold = ACTION_DEFAULT

    /** Apply the volume remaps even while the screen is on (off by default). */
    @Volatile var applyWithScreenOn = false

    init {
        load()
    }

    /** Registers the receiver for preference updates sent by the settings app. */
    fun registerReceiver(context: Context?) {
        if (registered || context == null) return
        synchronized(registerLock) {
            if (registered) return
            try {
                val filter = IntentFilter(HookEntry.ACTION_KEY_ACTIONS_CHANGED)
                // Signature permission: only this module (same signing key) may push remaps.
                ContextCompat.registerReceiver(
                    context,
                    object : BroadcastReceiver() {
                        override fun onReceive(context: Context?, intent: Intent?) {
                            if (intent != null) updateFrom(intent)
                        }
                    },
                    filter,
                    "com.nothingxpert.permission.APP_LOCK",
                    null,
                    ContextCompat.RECEIVER_EXPORTED
                )
                registered = true
            } catch (t: Throwable) {
                android.util.Log.e("NothingXpert/KeyActions", "registerReceiver failed", t)
            }
        }
    }

    private fun updateFrom(intent: Intent) {
        volumeUp = intent.getIntExtra(PREF_VOLUME_UP, volumeUp)
        volumeDown = intent.getIntExtra(PREF_VOLUME_DOWN, volumeDown)
        powerHold = intent.getIntExtra(PREF_POWER_HOLD, powerHold)
        applyWithScreenOn = intent.getIntExtra(PREF_APPLY_SCREEN_ON, if (applyWithScreenOn) 1 else 0) != 0
        save()
    }

    private fun load() {
        try {
            cacheFile.readLines().forEach { line ->
                val parts = line.split('=', limit = 2)
                if (parts.size != 2) return@forEach
                val action = parts[1].toIntOrNull() ?: return@forEach
                when (parts[0]) {
                    PREF_VOLUME_UP -> volumeUp = action
                    PREF_VOLUME_DOWN -> volumeDown = action
                    PREF_POWER_HOLD -> powerHold = action
                    PREF_APPLY_SCREEN_ON -> applyWithScreenOn = action != 0
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun save() {
        try {
            val content = keys.joinToString("\n") { "$it=${valueOf(it)}" } + "\n"
            val tmpFile = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
            tmpFile.writeText(content)
            if (!tmpFile.renameTo(cacheFile)) {
                cacheFile.writeText(content)
                tmpFile.delete()
            }
        } catch (_: Throwable) {
        }
    }

    private fun valueOf(key: String): Int = when (key) {
        PREF_VOLUME_UP -> volumeUp
        PREF_VOLUME_DOWN -> volumeDown
        PREF_APPLY_SCREEN_ON -> if (applyWithScreenOn) 1 else 0
        else -> powerHold
    }
}
