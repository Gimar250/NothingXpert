package com.nothingxpert

/** App Lock: which apps ask for unlock. */
class AppLockSettingsFragment : AppSelectionFragment() {

    override val prefKey = "pref_locked_packages"
    override val titleRes = R.string.app_lock_title
    override val summaryRes = R.string.app_lock_summary
    override val filterOnRes = R.string.app_lock_filter_locked
    override val filterOffRes = R.string.app_lock_filter_all
}
