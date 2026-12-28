package com.nothingxpert

import android.os.Bundle

class UndismissableNotifsSettingsActivity : BaseSubActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupSubScreen(R.layout.activity_settings, R.string.pref_category_apps)
        replaceSettingsFragment(savedInstanceState) { UndismissableNotifsSettingsFragment() }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.menu_app_lock, menu)
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        val frag = supportFragmentManager.findFragmentById(R.id.settings_container)
            as? UndismissableNotifsSettingsFragment
        return when (item.itemId) {
            android.R.id.home -> {
                onSupportNavigateUp()
                true
            }
            R.id.action_sort -> {
                frag?.toggleSort()
                true
            }
            R.id.action_filter -> {
                frag?.toggleFilter()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
