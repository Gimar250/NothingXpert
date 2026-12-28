package com.nothingxpert

import android.content.Intent
import android.os.Bundle

class AppsActivity : BaseSubActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupSubScreen(R.layout.activity_apps, R.string.pref_category_apps, R.id.content_scroll)

        // Configure App Lock row
        val row = findViewById<android.view.View>(R.id.row_app_lock)
        val icon = row.findViewById<android.widget.ImageView>(R.id.category_icon)
        val title = row.findViewById<android.widget.TextView>(R.id.category_title)
        val summary = row.findViewById<android.widget.TextView>(R.id.category_summary)

        icon.setImageResource(R.drawable.ic_settings_apps)
        val bgTint = androidx.core.content.ContextCompat.getColor(this, R.color.main_preference_color_1)
        val iconTint = androidx.core.content.ContextCompat.getColor(this, R.color.main_preference_on_color_1)
        icon.background.setTint(bgTint)
        icon.imageTintList = android.content.res.ColorStateList.valueOf(iconTint)

        title.text = getString(R.string.app_lock_title).uppercase()
        summary.text = getString(R.string.app_lock_summary)

        row.setOnClickListener {
            startActivity(Intent(this, AppLockSettingsActivity::class.java))
            applyBackAnimation()
        }

        // Configure Undismissable Notifications row
        val notifRow = findViewById<android.view.View>(R.id.row_undismissable_notifs)
        val notifIcon = notifRow.findViewById<android.widget.ImageView>(R.id.category_icon)
        val notifTitle = notifRow.findViewById<android.widget.TextView>(R.id.category_title)
        val notifSummary = notifRow.findViewById<android.widget.TextView>(R.id.category_summary)

        notifIcon.setImageResource(R.drawable.ic_settings_apps)
        val notifBgTint = androidx.core.content.ContextCompat.getColor(this, R.color.main_preference_color_2)
        val notifIconTint = androidx.core.content.ContextCompat.getColor(this, R.color.main_preference_on_color_2)
        notifIcon.background.setTint(notifBgTint)
        notifIcon.imageTintList = android.content.res.ColorStateList.valueOf(notifIconTint)

        notifTitle.text = getString(R.string.pref_undismissable_notifs_title).uppercase()
        notifSummary.text = getString(R.string.pref_undismissable_notifs_summary)

        notifRow.setOnClickListener {
            startActivity(Intent(this, UndismissableNotifsSettingsActivity::class.java))
            applyBackAnimation()
        }
    }
}
