package com.nothingxpert

import com.nothingxpert.HookEntry.Companion.UNDISMISSABLE_PACKAGES

/** Undismissable notifications: which apps' notifications cannot be swiped away. */
class UndismissableNotifsSettingsFragment : AppSelectionFragment() {

    override val prefKey = UNDISMISSABLE_PACKAGES
    override val titleRes = R.string.pref_undismissable_notifs_title
    override val summaryRes = R.string.pref_undismissable_notifs_picker_summary
    override val filterOnRes = R.string.undismissable_notifs_filter_selected
    override val filterOffRes = R.string.undismissable_notifs_filter_all
}
