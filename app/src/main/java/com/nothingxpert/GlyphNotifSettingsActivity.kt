package com.nothingxpert

import android.content.ComponentName
import android.content.SharedPreferences
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.materialswitch.MaterialSwitch

class GlyphNotifSettingsActivity : BaseActivity() {

    companion object {
        const val PREF_GLYPH_NOTIF_ENABLED = "pref_glyph_notif_enabled"
        const val PREF_GLYPH_NOTIF_MAPPINGS = "pref_glyph_notif_mappings"
        const val PREF_GLYPH_NOTIF_SCREEN_ON = "pref_glyph_notif_screen_on"
        const val PREF_GLYPH_NOTIF_RESPECT_DND = "pref_glyph_notif_respect_dnd"
        const val PREF_GLYPH_NOTIF_RELIGHT_ON_SCREEN_OFF = "pref_glyph_notif_relight_on_screen_off"
        const val PREF_GLYPH_NOTIF_INTENSITY = "pref_glyph_notif_intensity"
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var intensitySummary: TextView
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyState: TextView
    private lateinit var adapter: MappingAdapter
    private val mappings = mutableListOf<GlyphRule>()

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this) {
            finish()
            applyForwardAnimation()
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_glyph_notif_settings)

        val appBar = findViewById<AppBarLayout>(R.id.appbar)
        ViewCompat.setOnApplyWindowInsetsListener(appBar) { view, insets ->
            val statusBarInsets = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            view.updatePadding(top = statusBarInsets.top)
            insets
        }

        // Handle navigation bar / gesture insets so list and FAB clear the gesture bar
        val contentScroll = findViewById<View>(R.id.content_scroll)
        val fabAdd = findViewById<FloatingActionButton>(R.id.fab_add)
        val fabBaseMarginPx = (fabAdd.layoutParams as android.view.ViewGroup.MarginLayoutParams).bottomMargin
        ViewCompat.setOnApplyWindowInsetsListener(contentScroll) { view, insets ->
            val navInsets = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.systemGestures()
            )
            view.updatePadding(bottom = navInsets.bottom)
            val lp = fabAdd.layoutParams as android.view.ViewGroup.MarginLayoutParams
            lp.bottomMargin = fabBaseMarginPx + navInsets.bottom
            fabAdd.layoutParams = lp
            insets
        }

        val toolbar: MaterialToolbar = findViewById(R.id.toolbar)
        toolbar.title = getString(R.string.glyph_notif_title)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        try {
            prefs = AppPrefs.get(this)
        } catch (e: Exception) {
            prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
        }

        // Survives dialog recreation (rotation): the result is delivered on re-attach.
        supportFragmentManager.setFragmentResultListener(
            GlyphAppPickerDialog.RESULT_KEY,
            this
        ) { _, result ->
            val pickedPackage = result.getString(GlyphAppPickerDialog.RESULT_PACKAGE) ?: return@setFragmentResultListener
            GlyphRuleEditorActivity.launch(this, pickedPackage)
        }

        setupNotifAccessBanner()
        setupOptions()
        setupMappingsList()
        setupFab()
    }

    override fun onResume() {
        super.onResume()
        updateNotifAccessBanner()
        refreshMappings()
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val cn = ComponentName(this, GlyphNotificationService::class.java)
        val flat = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
        return flat != null && flat.contains(cn.flattenToString())
    }

    private fun setupNotifAccessBanner() {
        val openSettingsBtn = findViewById<com.google.android.material.button.MaterialButton>(R.id.btn_open_notif_settings)
        openSettingsBtn.setOnClickListener {
            startActivity(android.content.Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
    }

    private fun updateNotifAccessBanner() {
        val banner = findViewById<View>(R.id.notif_access_banner)
        banner.visibility = if (isNotificationListenerEnabled()) View.GONE else View.VISIBLE
    }

    private data class Option(
        val titleRes: Int,
        val summaryRes: Int,
        val key: String,
        val defaultValue: Boolean
    )

    /**
     * Builds the options with the app's preference row look (title/summary + MaterialSwitch
     * in one rounded container) instead of standalone cards.
     */
    private fun setupOptions() {
        val container = findViewById<LinearLayout>(R.id.options_container)
        // The master switch is its own thing, not one more option: keep it apart.
        addOptionRows(
            container,
            listOf(
                Option(R.string.glyph_notif_enable, R.string.glyph_notif_enable_summary, PREF_GLYPH_NOTIF_ENABLED, false)
            )
        )
        container.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (12 * resources.displayMetrics.density).toInt()
            )
        })
        val group = listOf(
            Option(R.string.glyph_notif_screen_on_title, R.string.glyph_notif_screen_on_summary, PREF_GLYPH_NOTIF_SCREEN_ON, false),
            Option(R.string.glyph_notif_respect_dnd_title, R.string.glyph_notif_respect_dnd_summary, PREF_GLYPH_NOTIF_RESPECT_DND, false),
            Option(R.string.glyph_notif_relight_title, R.string.glyph_notif_relight_summary, PREF_GLYPH_NOTIF_RELIGHT_ON_SCREEN_OFF, true)
        )
        // Intensity joins the group as its last row (a value row, not a switch).
        addOptionRows(container, group, tailRows = 1)
        addIntensityRow(container, group.size, group.size + 1)
    }

    /**
     * Intensity is one setting, not one per rule: a glyph frame carries a single
     * brightness for all its channels, so the newest notification's value would win
     * for every light anyway.
     */
    private fun addIntensityRow(container: LinearLayout, index: Int, total: Int) {
        val row = inflateOptionRow(container, index, total)
        row.findViewById<TextView>(android.R.id.title).text =
            getString(R.string.glyph_notif_intensity_title)
        intensitySummary = row.findViewById(android.R.id.summary)

        val widgetFrame = row.findViewById<ViewGroup>(android.R.id.widget_frame)
        val chevron = ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_right)
            val tint = android.util.TypedValue()
            if (theme.resolveAttribute(com.google.android.material.R.attr.colorOnSurfaceVariant, tint, true)) {
                setColorFilter(tint.data)
            }
        }
        widgetFrame.addView(chevron)

        row.setOnClickListener { showIntensityPicker() }
        updateIntensityRow()
        container.addView(row)
    }

    private fun currentIntensity(): String =
        prefs.getString(PREF_GLYPH_NOTIF_INTENSITY, GlyphIntensity.AUTO) ?: GlyphIntensity.AUTO

    private fun updateIntensityRow() {
        intensitySummary.text = getString(intensityLabelRes(currentIntensity()))
    }

    private fun showIntensityPicker() {
        val labels = GlyphIntensity.ALL.map { getString(intensityLabelRes(it)) }.toTypedArray()
        val checked = GlyphIntensity.ALL.indexOf(currentIntensity()).coerceAtLeast(0)
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle(R.string.glyph_notif_intensity_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                prefs.edit().putString(PREF_GLYPH_NOTIF_INTENSITY, GlyphIntensity.ALL[which]).commit()
                PrefsUtil.ensurePrefsAccessible(this)
                updateIntensityRow()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun addOptionRows(container: LinearLayout, options: List<Option>, tailRows: Int = 0) {
        val total = options.size + tailRows

        options.forEachIndexed { index, option ->
            val row = inflateOptionRow(container, index, total)

            row.findViewById<TextView>(android.R.id.title).text = getString(option.titleRes)
            row.findViewById<TextView>(android.R.id.summary).text = getString(option.summaryRes)

            val widgetFrame = row.findViewById<ViewGroup>(android.R.id.widget_frame)
            val switch = layoutInflater.inflate(
                R.layout.custom_preference_material_switch,
                widgetFrame,
                false
            ) as MaterialSwitch
            switch.isChecked = prefs.getBoolean(option.key, option.defaultValue)
            // The row handles the tap, like a real preference.
            switch.isClickable = false
            switch.isFocusable = false
            widgetFrame.addView(switch)

            row.setOnClickListener {
                switch.isChecked = !switch.isChecked
                prefs.edit().putBoolean(option.key, switch.isChecked).commit()
                PrefsUtil.ensurePrefsAccessible(this)
            }
            container.addView(row)
        }
    }

    /** Inflates one preference row, rounding the container by its position in the group. */
    private fun inflateOptionRow(container: LinearLayout, index: Int, total: Int): View {
        val row = layoutInflater.inflate(R.layout.custom_preference_switch, container, false)
        row.clipToOutline = true
        row.setBackgroundResource(
            when {
                total == 1 -> R.drawable.container_single
                index == 0 -> R.drawable.container_top
                index == total - 1 -> R.drawable.container_bottom
                else -> R.drawable.container_mid
            }
        )
        (row.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
            // The container already applies the side inset used by the other screens.
            params.marginStart = 0
            params.marginEnd = 0
            params.topMargin = if (index == 0) (12 * resources.displayMetrics.density).toInt() else 0
        }
        return row
    }

    private fun setupMappingsList() {
        recyclerView = findViewById(R.id.recycler_mappings)
        emptyState = findViewById(R.id.empty_state)

        adapter = MappingAdapter(
            items = mappings,
            isPhone1 = GlyphsActivity.isPhone1ForGlyphUi(this),
            onDelete = { mapping ->
                removeRule(mapping.id)
                refreshMappings()
                Toast.makeText(this, R.string.glyph_notif_mapping_deleted, Toast.LENGTH_SHORT).show()
            },
            onEdit = { mapping ->
                GlyphRuleEditorActivity.launch(this, mapping.packageName, mapping.id)
            }
        )

        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = adapter
    }

    private fun setupFab() {
        val fab = findViewById<FloatingActionButton>(R.id.fab_add)
        fab.setOnClickListener {
            val view = layoutInflater.inflate(R.layout.dialog_glyph_add_rule, null)
            FontHelper.applyToView(this, view)
            val dialog = com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(R.string.glyph_notif_add_rule_title)
                .setView(view)
                .create()
            view.findViewById<View>(R.id.option_app_rule).setOnClickListener {
                dialog.dismiss()
                GlyphAppPickerDialog.show(supportFragmentManager, emptySet())
            }
            view.findViewById<View>(R.id.option_contact_filter).setOnClickListener {
                dialog.dismiss()
                GlyphRuleEditorActivity.launch(this, GlyphRule.WILDCARD_PACKAGE)
            }
            dialog.show()
        }
    }


    private fun getRules(): List<GlyphRule> = GlyphRuleStore.load(prefs)

    private fun saveRules(rules: List<GlyphRule>) {
        GlyphRuleStore.save(prefs, rules)
        PrefsUtil.ensurePrefsAccessible(this)
    }

    private fun removeRule(ruleId: String) {
        saveRules(getRules().filterNot { it.id == ruleId })
    }

    private fun refreshMappings() {
        mappings.clear()
        mappings.addAll(getRules())
        adapter.notifyDataSetChanged()
        emptyState.visibility = if (mappings.isEmpty()) View.VISIBLE else View.GONE
        findViewById<View>(R.id.rules_title).visibility = if (mappings.isEmpty()) View.GONE else View.VISIBLE
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        applyForwardAnimation()
        return true
    }

    // --- Adapter ---

    class MappingAdapter(
        private val items: List<GlyphRule>,
        private val isPhone1: Boolean,
        private val onDelete: (GlyphRule) -> Unit,
        private val onEdit: (GlyphRule) -> Unit
    ) : RecyclerView.Adapter<MappingAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val appIcon: ImageView = view.findViewById(R.id.app_icon)
            val appName: TextView = view.findViewById(R.id.app_name)
            val zoneLabels: TextView = view.findViewById(R.id.zone_labels)
            val ruleSummary: TextView = view.findViewById(R.id.rule_summary)
            val btnDelete: ImageView = view.findViewById(R.id.btn_delete)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_glyph_app_mapping, parent, false)
            // Keeps the ripple inside the rounded row background.
            view.clipToOutline = true
            FontHelper.applyToView(parent.context, view)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            val context = holder.itemView.context

            // One grouped container for the whole section, like the preference screens.
            val isFirst = position == 0
            val isLast = position == itemCount - 1
            holder.itemView.setBackgroundResource(
                when {
                    isFirst && isLast -> R.drawable.container_single
                    isFirst -> R.drawable.container_top
                    isLast -> R.drawable.container_bottom
                    else -> R.drawable.container_mid
                }
            )
            (holder.itemView.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin =
                if (isFirst) (12 * context.resources.displayMetrics.density).toInt() else 0

            val label = if (item.isWildcard) {
                context.getString(R.string.glyph_notif_any_app)
            } else {
                labelCache.getOrPut(item.packageName) {
                    try {
                        context.packageManager.getApplicationLabel(
                            context.packageManager.getApplicationInfo(item.packageName, 0)
                        ).toString()
                    } catch (_: Exception) {
                        item.packageName
                    }
                }
            }
            holder.appName.text = label

            holder.zoneLabels.text = item.zones
                .sortedBy { zoneSortKey(it) }
                .joinToString(" · ") { zoneDisplayName(it) }

            val animationLabel = context.getString(animationLabelRes(item.animation))
            val filterLabel = if (item.filterMode == GlyphRule.FilterMode.SELECTED) {
                if (item.conversations.isEmpty()) {
                    context.getString(R.string.glyph_notif_filter_none_selected)
                } else {
                    item.conversations.take(3).joinToString(", ") +
                        if (item.conversations.size > 3) " +${item.conversations.size - 3}" else ""
                }
            } else {
                context.getString(R.string.glyph_notif_filter_all)
            }
            holder.ruleSummary.text = "$animationLabel · $filterLabel"

            if (item.isWildcard) {
                holder.appIcon.setImageResource(R.drawable.ic_settings_apps)
            } else {
                val cachedIcon = iconCache.getOrPut(item.packageName) {
                    try {
                        context.packageManager.getApplicationIcon(item.packageName)
                    } catch (_: Exception) {
                        null
                    }
                }
                if (cachedIcon != null) {
                    holder.appIcon.setImageDrawable(cachedIcon)
                } else {
                    holder.appIcon.setImageResource(R.drawable.ic_settings_apps)
                }
            }

            holder.itemView.setOnClickListener { onEdit(item) }
            holder.btnDelete.setOnClickListener { onDelete(item) }
        }

        private val labelCache = HashMap<String, String>()
        private val iconCache = HashMap<String, android.graphics.drawable.Drawable?>()

        private fun zoneSortKey(zone: String): Int = GlyphZoneNames.sortKey(zone, isPhone1)

        private fun zoneDisplayName(zone: String): String = GlyphZoneNames.displayName(zone, isPhone1)

        override fun getItemCount() = items.size
    }
}

/** Maps an intensity id to its display string resource. */
fun intensityLabelRes(intensity: String): Int = when (intensity) {
    GlyphIntensity.LOW -> R.string.glyph_intensity_low
    GlyphIntensity.MID -> R.string.glyph_intensity_mid
    GlyphIntensity.HIGH -> R.string.glyph_intensity_high
    else -> R.string.glyph_intensity_auto
}

/** Maps an animation id to its display string resource. */
fun animationLabelRes(animation: String): Int = when (animation) {
    GlyphAnimation.PULSE -> R.string.glyph_anim_pulse
    GlyphAnimation.FLICKER -> R.string.glyph_anim_flicker
    GlyphAnimation.BREATHING -> R.string.glyph_anim_breathing
    GlyphAnimation.WAVE -> R.string.glyph_anim_wave
    GlyphAnimation.PING_PONG -> R.string.glyph_anim_ping_pong
    else -> R.string.glyph_anim_static
}
