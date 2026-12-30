package com.nothingxpert.hooks

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

class SecureFlagHooks : BaseHook() {
    override val tag = "SecureFlag"
    
    override fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        // Install unconditionally and read a cached flag in each callback so the
        // toggle works live without querying ContentProvider under system_server locks
        // (e.g. SurfaceControl.Builder.setSecure called while holding ProcLock/WM lock).
        installWindowManagerHooks(lpparam)
        installWindowHooks(lpparam)
        installSurfaceHooks(lpparam)
        installLayoutParamsHook()
    }
    
    private fun installWindowManagerHooks(lpparam: XC_LoadPackage.LoadPackageParam) {
        tryStripFlagSecure(lpparam.classLoader, "android.view.WindowManagerImpl", "addView")
        
        safeHook("WindowManagerGlobal.addView") {
            val displayClass = Class.forName("android.view.Display", false, lpparam.classLoader)
            val windowClass = Class.forName("android.view.Window", false, lpparam.classLoader)
            tryStripFlagSecure(
                lpparam.classLoader,
                "android.view.WindowManagerGlobal",
                "addView",
                View::class.java,
                ViewGroup.LayoutParams::class.java,
                displayClass,
                windowClass
            )
        }
    }
    
    private fun installWindowHooks(lpparam: XC_LoadPackage.LoadPackageParam) {
        safeHook("Window.addFlags") {
            XposedHelpers.findAndHookMethod(
                "android.view.Window",
                lpparam.classLoader,
                "addFlags",
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!isAllowSecureScreenshots()) return
                        var flags = param.args.getOrNull(0) as? Int ?: return
                        if (flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
                            flags = flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
                            param.args[0] = flags
                        }
                    }
                }
            )
        }
        
        safeHook("Window.setFlags") {
            XposedHelpers.findAndHookMethod(
                "android.view.Window",
                lpparam.classLoader,
                "setFlags",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!isAllowSecureScreenshots()) return
                        var flags = param.args.getOrNull(0) as? Int ?: return
                        val mask = param.args.getOrNull(1) as? Int ?: return
                        if (mask and WindowManager.LayoutParams.FLAG_SECURE != 0 &&
                            flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
                            flags = flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
                            param.args[0] = flags
                        }
                    }
                }
            )
        }
    }
    
    private fun installSurfaceHooks(lpparam: XC_LoadPackage.LoadPackageParam) {
        safeHook("SurfaceControl.Builder.setSecure") {
            XposedHelpers.findAndHookMethod(
                "android.view.SurfaceControl\$Builder",
                lpparam.classLoader,
                "setSecure",
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!isAllowSecureScreenshots()) return
                        param.args[0] = false
                    }
                }
            )
        }
        
        safeHook("SurfaceView.setSecure") {
            XposedHelpers.findAndHookMethod(
                "android.view.SurfaceView",
                lpparam.classLoader,
                "setSecure",
                Boolean::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!isAllowSecureScreenshots()) return
                        param.args[0] = false
                    }
                }
            )
        }
    }
    
    private fun installLayoutParamsHook() {
        safeHook("WindowManager.LayoutParams constructor") {
            XposedHelpers.findAndHookConstructor(
                WindowManager.LayoutParams::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!isAllowSecureScreenshots()) return
                        val lp = param.thisObject as? WindowManager.LayoutParams ?: return
                        stripSecure(lp)
                    }
                }
            )
        }
    }
    
    private fun tryStripFlagSecure(cl: ClassLoader, clazz: String, method: String) {
        tryStripFlagSecure(cl, clazz, method, View::class.java, ViewGroup.LayoutParams::class.java)
    }
    
    private fun tryStripFlagSecure(cl: ClassLoader, clazz: String, method: String, vararg sig: Class<*>) {
        safeHook("$clazz.$method") {
            XposedHelpers.findAndHookMethod(
                clazz,
                cl,
                method,
                *sig,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!isAllowSecureScreenshots()) return
                        val lpIndex = param.args.indexOfFirst { it is WindowManager.LayoutParams }
                        if (lpIndex >= 0) {
                            val lp = param.args[lpIndex] as WindowManager.LayoutParams
                            stripSecure(lp)
                        }
                    }
                }
            )
        }
    }
    
    private fun stripSecure(lp: WindowManager.LayoutParams) {
        if (lp.flags and WindowManager.LayoutParams.FLAG_SECURE != 0) {
            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_SECURE.inv()
            log("cleared FLAG_SECURE on ${lp.packageName}")
        }
    }
    
    private fun isAllowSecureScreenshots() = cachedAllowSecure
    
    companion object {
        const val PREF_ALLOW_SECURE = "pref_allow_secure_screenshot"
        @Volatile private var cachedAllowSecure = false

        fun refreshFromPrefs() {
            cachedAllowSecure = getPreferenceBoolean(PREF_ALLOW_SECURE, false)
        }
    }
}
