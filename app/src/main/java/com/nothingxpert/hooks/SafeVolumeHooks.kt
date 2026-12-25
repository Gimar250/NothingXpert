package com.nothingxpert.hooks

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.nothingxpert.HookEntry
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File

/**
 * Disables Android's high-volume safety warning and volume cap in system_server.
 *
 * Uses the same broadcast + /data/system snapshot pattern as [KeyActions]:
 * system_server cannot read the module preferences file directly (SELinux) and
 * the settings provider is unreachable while the user is locked.
 * Retries receiver registration from SoundDoseHelper.<init> and AudioService.systemReady.
 */
class SafeVolumeHooks : BaseHook() {
    override val tag = "SafeVolume"

    override fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != ANDROID_PKG) return

        // Keep the cached value loaded from /data/system/nothingxpert_disable_safe_volume;
        // updates arrive via broadcast once the user unlocks and opens NothingXpert (or toggles it).

        val soundDoseClass = try {
            XposedHelpers.findClass(SOUND_DOSE_HELPER_CLASS, lpparam.classLoader)
        } catch (t: Throwable) {
            log("Class not found: $SOUND_DOSE_HELPER_CLASS ($t)")
            return
        }

        safeHook("SoundDoseHelper.<init>") {
            XposedBridge.hookAllConstructors(
                soundDoseClass,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val ctx = try {
                            XposedHelpers.getObjectField(param.thisObject, "mContext") as? Context
                        } catch (_: Throwable) {
                            null
                        }
                        if (ctx != null) {
                            cachedContext = ctx
                            registerReceiver(ctx)
                        }
                    }
                }
            )
        }

        safeHook("AudioService.systemReady") {
            val audioServiceClass = XposedHelpers.findClass(AUDIO_SERVICE_CLASS, lpparam.classLoader)
            XposedHelpers.findAndHookMethod(
                audioServiceClass,
                "systemReady",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val ctx = try {
                            XposedHelpers.getObjectField(param.thisObject, "mContext") as? Context
                        } catch (_: Throwable) {
                            null
                        }
                        if (ctx != null) cachedContext = ctx
                        registerReceiver(ctx ?: cachedContext ?: getSystemContext())
                    }
                }
            )
        }

        val returnFalseWhenDisabled = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (disableSafeVolume) {
                    param.result = false
                }
            }
        }

        safeHook("SoundDoseHelper.checkSafeMediaVolume") {
            XposedHelpers.findAndHookMethod(
                soundDoseClass,
                "checkSafeMediaVolume",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                returnFalseWhenDisabled
            )
        }

        safeHook("SoundDoseHelper.willDisplayWarningAfterCheckVolume") {
            XposedHelpers.findAndHookMethod(
                soundDoseClass,
                "willDisplayWarningAfterCheckVolume",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                returnFalseWhenDisabled
            )
        }

        safeHook("SoundDoseHelper.raiseVolumeDisplaySafeMediaVolume") {
            XposedHelpers.findAndHookMethod(
                soundDoseClass,
                "raiseVolumeDisplaySafeMediaVolume",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                returnFalseWhenDisabled
            )
        }

        safeHook("SoundDoseHelper.enforceSafeMediaVolume") {
            XposedHelpers.findAndHookMethod(
                soundDoseClass,
                "enforceSafeMediaVolume",
                String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (disableSafeVolume) {
                            param.result = null
                        }
                    }
                }
            )
        }

        safeHook("SoundDoseHelper.getSafeMediaVolumeIndex") {
            XposedHelpers.findAndHookMethod(
                soundDoseClass,
                "getSafeMediaVolumeIndex",
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (disableSafeVolume) {
                            param.result = -1
                        }
                    }
                }
            )
        }
    }

    companion object {
        const val PREF_DISABLE_SAFE_VOLUME_WARNING = "pref_disable_safe_volume_warning"

        private const val ANDROID_PKG = "android"
        private const val AUDIO_SERVICE_CLASS = "com.android.server.audio.AudioService"
        private const val SOUND_DOSE_HELPER_CLASS = "com.android.server.audio.SoundDoseHelper"

        private val cacheFile = File("/data/system/nothingxpert_disable_safe_volume")

        private val registerLock = Any()

        @Volatile private var cachedContext: Context? = null
        @Volatile private var registered = false
        @Volatile private var disableSafeVolume = loadCached()

        fun refreshFromPrefs() {
            val value = BaseHook.getPreferenceBoolean(PREF_DISABLE_SAFE_VOLUME_WARNING, disableSafeVolume)
            disableSafeVolume = value
            saveCached(value)
            XposedBridge.log("NothingXpert/SafeVolume: refreshed from prefs disableSafeVolume=$value")
        }

        fun registerReceiver(context: Context?) {
            if (registered || context == null) return
            synchronized(registerLock) {
                if (registered) return
                try {
                    val filter = IntentFilter(HookEntry.ACTION_SAFE_VOLUME_CHANGED)
                    ContextCompat.registerReceiver(
                        context,
                        object : BroadcastReceiver() {
                            override fun onReceive(context: Context?, intent: Intent?) {
                                if (intent == null) return
                                val value = intent.getBooleanExtra(
                                    PREF_DISABLE_SAFE_VOLUME_WARNING,
                                    disableSafeVolume
                                )
                                disableSafeVolume = value
                                saveCached(value)
                                XposedBridge.log("NothingXpert/SafeVolume: broadcast received disableSafeVolume=$value")
                            }
                        },
                        filter,
                        "com.nothingxpert.permission.APP_LOCK",
                        null,
                        ContextCompat.RECEIVER_EXPORTED
                    )
                    registered = true
                    XposedBridge.log("NothingXpert/SafeVolume: receiver registered")
                } catch (t: Throwable) {
                    XposedBridge.log("NothingXpert/SafeVolume: registerReceiver failed: $t")
                }
            }
        }

        private fun loadCached(): Boolean = try {
            cacheFile.readText().trim().toBoolean()
        } catch (_: Throwable) {
            false
        }

        private fun saveCached(value: Boolean) {
            try {
                val tmpFile = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
                tmpFile.writeText(value.toString())
                if (!tmpFile.renameTo(cacheFile)) {
                    cacheFile.writeText(value.toString())
                    tmpFile.delete()
                }
            } catch (_: Throwable) {
            }
        }
    }
}
