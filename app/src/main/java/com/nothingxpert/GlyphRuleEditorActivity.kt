package com.nothingxpert

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Editor for one glyph notification rule: zones, animation and conversation filters.
 * Rules are saved into [GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_MAPPINGS].
 */
class GlyphRuleEditorActivity : BaseActivity() {

    companion object {
        private const val EXTRA_PACKAGE = "extra_package"
        private const val EXTRA_RULE_ID = "extra_rule_id"
        private const val STATE_RULE = "state_rule"

        fun launch(context: Context, packageName: String, ruleId: String? = null) {
            context.startActivity(
                Intent(context, GlyphRuleEditorActivity::class.java)
                    .putExtra(EXTRA_PACKAGE, packageName)
                    .putExtra(EXTRA_RULE_ID, ruleId)
            )
        }
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var packageName: String
    private var rule: GlyphRule? = null

    private lateinit var zonesValue: TextView
    private lateinit var animationValue: TextView
    private lateinit var intensityValue: TextView
    private lateinit var conversationsValue: TextView
    private lateinit var saveButton: MaterialButton

    private val contactsPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                showConversationPicker()
            } else {
                Toast.makeText(this, R.string.glyph_notif_contacts_permission_needed, Toast.LENGTH_SHORT).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        onBackPressedDispatcher.addCallback(this) {
            finish()
            applyForwardAnimation()
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_glyph_rule_editor)

        val appBar = findViewById<AppBarLayout>(R.id.appbar)
        ViewCompat.setOnApplyWindowInsetsListener(appBar) { view, insets ->
            val statusBarInsets = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            view.updatePadding(top = statusBarInsets.top)
            insets
        }
        val contentScroll = findViewById<View>(R.id.content_scroll)
        ViewCompat.setOnApplyWindowInsetsListener(contentScroll) { view, insets ->
            val navInsets = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.systemGestures()
            )
            view.updatePadding(bottom = navInsets.bottom)
            insets
        }

        packageName = intent.getStringExtra(EXTRA_PACKAGE) ?: run {
            finish()
            return
        }

        try {
            prefs = AppPrefs.get(this)
        } catch (e: Exception) {
            prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(this)
        }

        val ruleId = intent.getStringExtra(EXTRA_RULE_ID)
        rule = savedInstanceState?.getString(STATE_RULE)?.let { GlyphRule.fromJson(it) }
            ?: GlyphRuleStore.load(prefs).firstOrNull { it.id == ruleId }
            ?: GlyphRule(
                packageName = packageName,
                zones = emptySet(),
                id = java.util.UUID.randomUUID().toString()
            )

        val toolbar: MaterialToolbar = findViewById(R.id.toolbar)
        toolbar.title = if (packageName == GlyphRule.WILDCARD_PACKAGE) {
            getString(R.string.glyph_notif_any_app)
        } else try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
        } catch (e: Exception) { packageName }
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        zonesValue = findViewById(R.id.zones_value)
        animationValue = findViewById(R.id.animation_value)
        intensityValue = findViewById(R.id.intensity_value)
        conversationsValue = findViewById(R.id.conversations_value)
        saveButton = findViewById(R.id.btn_save)
        findViewById<TextView>(R.id.conversations_title).text = getString(
            if (packageName == GlyphRule.WILDCARD_PACKAGE) R.string.glyph_notif_contacts_title
            else R.string.glyph_notif_conversations_title
        )

        supportFragmentManager.setFragmentResultListener(
            GlyphZonePickerDialog.RESULT_KEY,
            this
        ) { _, result ->
            val zones = result.getStringArrayList(GlyphZonePickerDialog.RESULT_ZONES)?.toSet() ?: return@setFragmentResultListener
            rule = rule?.copy(zones = zones)
            render()
            previewAnimation()
        }
        supportFragmentManager.setFragmentResultListener(
            GlyphConversationPickerDialog.RESULT_KEY,
            this
        ) { _, result ->
            val mode = result.getString(GlyphConversationPickerDialog.RESULT_MODE) ?: return@setFragmentResultListener
            val titles = result.getStringArrayList(GlyphConversationPickerDialog.RESULT_TITLES)?.toList() ?: emptyList()
            rule = rule?.copy(filterMode = mode, conversations = titles)
            render()
        }

        findViewById<View>(R.id.card_zones).setOnClickListener { showZonePicker() }
        findViewById<View>(R.id.card_animation).setOnClickListener { showAnimationPicker() }
        findViewById<View>(R.id.card_intensity).setOnClickListener { showIntensityPicker() }
        findViewById<View>(R.id.card_conversations).setOnClickListener { showConversationPicker() }
        saveButton.setOnClickListener { save() }

        render()
    }

    private fun showZonePicker() {
        val current = rule ?: return
        val deviceType = if (GlyphsActivity.isPhone1ForGlyphUi(this)) {
            com.nothingxpert.ui.GlyphZoneView.DeviceType.PHONE_1
        } else {
            com.nothingxpert.ui.GlyphZoneView.DeviceType.PHONE_2
        }
        GlyphZonePickerDialog.show(supportFragmentManager, deviceType, current.zones)
    }

    private fun showAnimationPicker() {
        val current = rule ?: return
        val labels = GlyphAnimation.ALL.map { getString(animationLabelRes(it)) }.toTypedArray()
        val checked = GlyphAnimation.ALL.indexOf(current.animation).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.glyph_notif_animation_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                rule = rule?.copy(animation = GlyphAnimation.ALL[which])
                render()
                previewAnimation()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showIntensityPicker() {
        val current = rule ?: return
        val labels = GlyphIntensity.ALL.map { getString(intensityLabelRes(it)) }.toTypedArray()
        val checked = GlyphIntensity.ALL.indexOf(current.intensity).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.glyph_notif_intensity_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                rule = rule?.copy(intensity = GlyphIntensity.ALL[which])
                render()
                previewAnimation()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showConversationPicker() {
        val current = rule ?: return
        if (current.isWildcard && !GlyphConversationPickerDialog.hasContactsPermission(this)) {
            contactsPermissionLauncher.launch(android.Manifest.permission.READ_CONTACTS)
            return
        }
        GlyphConversationPickerDialog.show(
            supportFragmentManager,
            packageName,
            current.filterMode,
            current.conversations
        )
    }

    private fun previewAnimation() {
        val current = rule ?: return
        if (current.zones.isEmpty()) return
        GlyphNotificationService.setPickerPreviewAnimation(
            current.animation,
            current.zones,
            current.intensity
        )
    }

    private fun render() {
        val current = rule ?: return
        saveButton.isEnabled = current.zones.isNotEmpty()

        zonesValue.text = if (current.zones.isEmpty()) {
            getString(R.string.glyph_notif_no_zones_selected)
        } else {
            current.zones.sorted().joinToString(" · ")
        }

        animationValue.text = getString(animationLabelRes(current.animation))
        intensityValue.text = getString(intensityLabelRes(current.intensity))

        conversationsValue.text = if (current.filterMode == GlyphRule.FilterMode.SELECTED) {
            if (current.conversations.isEmpty()) {
                getString(R.string.glyph_notif_filter_none_selected)
            } else {
                current.conversations.joinToString(", ")
            }
        } else {
            getString(R.string.glyph_notif_filter_all)
        }
    }

    private fun save() {
        val current = rule ?: return
        if (current.zones.isEmpty()) {
            Toast.makeText(this, R.string.glyph_notif_no_zones_selected, Toast.LENGTH_SHORT).show()
            return
        }
        val normalized = if (current.isWildcard) {
            // Cross-app rules only make sense with explicit conversation filters.
            current.copy(
                filterMode = GlyphRule.FilterMode.SELECTED,
                animation = current.animation
            )
        } else current

        if (normalized.isWildcard && normalized.conversations.isEmpty()) {
            Toast.makeText(this, R.string.glyph_notif_wildcard_needs_conversations, Toast.LENGTH_SHORT).show()
            return
        }

        val rules = GlyphRuleStore.load(prefs)
        val updated = if (rules.any { it.id == normalized.id }) {
            rules.map { if (it.id == normalized.id) normalized else it }
        } else {
            rules + normalized
        }
        GlyphRuleStore.save(prefs, updated)
        PrefsUtil.ensurePrefsAccessible(this)
        finish()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Keep unsaved zone/animation/filter edits across rotation.
        rule?.let { outState.putString(STATE_RULE, it.toJson()) }
    }

    override fun onDestroy() {
        GlyphNotificationService.clearPickerPreview()
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        applyForwardAnimation()
        return true
    }
}
