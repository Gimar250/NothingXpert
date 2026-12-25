package com.nothingxpert.hooks

import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

class PowerMenuHooks : BaseHook() {
    override val tag = "PowerMenu"

    override fun install(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != SYSTEMUI_PKG) return

        safeHook("GlobalActionsDialogLite.getDefaultActions") {
            XposedHelpers.findAndHookMethod(
                GLOBAL_ACTIONS_DIALOG_CLASS,
                lpparam.classLoader,
                "getDefaultActions",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val hideEmergency = getPreferenceBoolean(PREF_HIDE_EMERGENCY, false)
                        val hideLockdown = getPreferenceBoolean(PREF_HIDE_LOCKDOWN, false)
                        if (!hideEmergency && !hideLockdown) return

                        val actions = param.result as? Array<*> ?: return
                        param.result = actions
                            .filterIsInstance<String>()
                            .filter { key ->
                                !(hideEmergency && key == GLOBAL_ACTION_EMERGENCY) &&
                                    !(hideLockdown && key == GLOBAL_ACTION_LOCKDOWN)
                            }
                            .toTypedArray()
                    }
                }
            )
        }
    }

    companion object {
        const val PREF_HIDE_EMERGENCY = "pref_power_menu_hide_emergency"
        const val PREF_HIDE_LOCKDOWN = "pref_power_menu_hide_lockdown"

        private const val GLOBAL_ACTIONS_DIALOG_CLASS =
            "com.android.systemui.globalactions.GlobalActionsDialogLite"
        private const val GLOBAL_ACTION_EMERGENCY = "emergency"
        private const val GLOBAL_ACTION_LOCKDOWN = "lockdown"
    }
}
