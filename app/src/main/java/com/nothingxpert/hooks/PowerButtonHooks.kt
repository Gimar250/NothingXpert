package com.nothingxpert.hooks

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

class PowerButtonHooks : BaseHook() {
    override val tag = "PowerButton"

    override fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != ANDROID_PKG) return

        safeHook("PhoneWindowManager.powerLongPress") {
            XposedHelpers.findAndHookMethod(
                PHONE_WINDOW_MANAGER_CLASS,
                lpparam.classLoader,
                "powerLongPress",
                Long::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val action = KeyActions.powerHold
                        val context = XposedHelpers.getObjectField(param.thisObject, "mContext") as? Context
                        KeyActions.registerReceiver(context)
                        if (action == KeyActions.ACTION_DEFAULT) return
                        val ok = executePowerAction(action, param.thisObject, context)
                        log("power hold action=$action ok=$ok")
                        param.result = null
                    }
                }
            )
        }
    }

    private fun executePowerAction(action: Int, phoneWindowManager: Any, context: Context?): Boolean {
        return try {
            when (action) {
                KeyActions.ACTION_NONE -> true
                KeyActions.ACTION_POWER_MENU -> {
                    XposedHelpers.callMethod(phoneWindowManager, "showGlobalActions")
                    true
                }
                KeyActions.ACTION_TORCH -> toggleFlashlight(context)
                KeyActions.ACTION_MEDIA_PLAY_PAUSE -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, context)
                KeyActions.ACTION_MEDIA_NEXT -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, context)
                KeyActions.ACTION_MEDIA_PREV -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, context)
                else -> false
            }
        } catch (t: Throwable) {
            log("executePowerAction failed: $t")
            false
        }
    }

    private fun sendMediaKey(keyCode: Int, context: Context?): Boolean {
        val ctx = context ?: return false
        val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            val now = SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
            true
        } catch (t: Throwable) {
            log("sendMediaKey failed: $t")
            false
        }
    }

    companion object {
        private const val ANDROID_PKG = "android"
        private const val PHONE_WINDOW_MANAGER_CLASS = "com.android.server.policy.PhoneWindowManager"
    }
}
