package com.nothingxpert

import android.os.Bundle

class StatusBarSettingsActivity : BaseSubActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupSubScreen(R.layout.activity_settings, R.string.pref_category_status_bar)
        replaceSettingsFragment(savedInstanceState) { StatusBarSettingsFragment() }
    }
}
