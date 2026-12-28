package com.nothingxpert

import android.os.Bundle

class MiscSettingsActivity : BaseSubActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupSubScreen(R.layout.activity_settings, R.string.pref_category_misc)
        replaceSettingsFragment(savedInstanceState) { MiscSettingsFragment() }
    }
}
