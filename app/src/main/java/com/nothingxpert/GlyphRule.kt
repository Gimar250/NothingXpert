package com.nothingxpert

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * One glyph notification rule: an app (or [WILDCARD_PACKAGE] for any app) with the
 * zones to light and optional notification filters.
 *
 * Rules are stored in [GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_MAPPINGS] as a
 * string set of JSON objects. Legacy entries ("package:ZONE1,ZONE2") are migrated
 * on read.
 */
data class GlyphRule(
    val packageName: String,
    val zones: Set<String>,
    val animation: String = GlyphAnimation.STATIC,
    val intensity: String = GlyphIntensity.AUTO,
    val filterMode: String = FilterMode.ALL,
    val conversations: List<String> = emptyList(),
    val id: String = packageName
) {
    val isWildcard: Boolean get() = packageName == WILDCARD_PACKAGE

    fun toJson(): String = JSONObject().apply {
        put("id", id)
        put("pkg", packageName)
        put("zones", JSONArray(zones.toList()))
        put("animation", animation)
        put("intensity", intensity)
        put("filter", filterMode)
        put("conversations", JSONArray(conversations))
    }.toString()

    fun matchesConversation(candidates: Collection<String>): Boolean {
        if (filterMode != FilterMode.SELECTED) return true
        if (conversations.isEmpty()) return false
        return conversations.any { selected ->
            candidates.any { candidate ->
                candidate.equals(selected, ignoreCase = true) ||
                    candidate.contains(selected, ignoreCase = true) ||
                    selected.contains(candidate, ignoreCase = true)
            }
        }
    }

    object FilterMode {
        const val ALL = "all"
        const val SELECTED = "selected"
    }

    companion object {
        /** Pseudo package that matches notifications from any app. */
        const val WILDCARD_PACKAGE = "*"

        fun fromJson(raw: String): GlyphRule? = try {
            val o = JSONObject(raw)
            val pkg = o.optString("pkg")
            if (pkg.isBlank()) null else GlyphRule(
                packageName = pkg,
                zones = o.optJSONArray("zones").toStringSet(),
                animation = o.optString("animation", GlyphAnimation.STATIC)
                    .takeIf { it in GlyphAnimation.ALL } ?: GlyphAnimation.STATIC,
                intensity = o.optString("intensity", GlyphIntensity.AUTO)
                    .takeIf { it in GlyphIntensity.ALL } ?: GlyphIntensity.AUTO,
                filterMode = o.optString("filter", FilterMode.ALL)
                    .takeIf { it == FilterMode.ALL || it == FilterMode.SELECTED } ?: FilterMode.ALL,
                conversations = o.optJSONArray("conversations").toStringList(),
                id = o.optString("id").ifBlank { pkg }
            )
        } catch (_: Exception) {
            null
        }

        /** Parses the legacy "package:ZONE1,ZONE2" format. */
        fun fromLegacy(raw: String): GlyphRule? {
            val parts = raw.split(":", limit = 2)
            if (parts.size != 2 || parts[0].isBlank()) return null
            val zones = parts[1].split(",").filter { it.isNotBlank() }.toSet()
            if (zones.isEmpty()) return null
            return GlyphRule(packageName = parts[0], zones = zones)
        }

        fun parse(raw: String): GlyphRule? =
            if (raw.trimStart().startsWith("{")) fromJson(raw) else fromLegacy(raw)

        /** Parses every stored rule entry, preserving their order. */
        fun parseAll(raw: Collection<String>?): List<GlyphRule> =
            raw.orEmpty().mapNotNull { parse(it) }
    }
}

/**
 * Ordered rule storage. Rules are kept as a JSON array so several rules can
 * share an app, and the first matching rule wins.
 */
object GlyphRuleStore {
    private const val KEY = GlyphNotifSettingsActivity.PREF_GLYPH_NOTIF_MAPPINGS

    fun load(prefs: SharedPreferences): List<GlyphRule> {
        val raw = prefs.all[KEY] ?: return emptyList()
        val rules = when (raw) {
            is String -> parseArray(raw)
            is Set<*> -> raw.filterIsInstance<String>().mapNotNull { GlyphRule.parse(it) }
            else -> emptyList()
        }
        // Migrate legacy string-set storage to the ordered array format.
        if (raw !is String) save(prefs, rules)
        return rules
    }

    fun save(prefs: SharedPreferences, rules: List<GlyphRule>) {
        val array = JSONArray()
        rules.forEach { array.put(JSONObject(it.toJson())) }
        prefs.edit().putString(KEY, array.toString()).commit()
    }

    private fun parseArray(raw: String): List<GlyphRule> = try {
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { GlyphRule.fromJson(array.optString(it)) }
    } catch (_: Exception) {
        emptyList()
    }
}

/**
 * Glyph brightness per rule. The Nothing glyph service takes one 0-4095 value per
 * channel; [AUTO] follows the system Glyph brightness setting.
 */
object GlyphIntensity {
    const val AUTO = "auto"
    const val LOW = "low"
    const val MID = "mid"
    const val HIGH = "high"

    val ALL = listOf(AUTO, LOW, MID, HIGH)

    fun brightnessValue(level: String, systemValue: Int): Int = when (level) {
        LOW -> 1_000
        MID -> 2_500
        HIGH -> 4_095
        else -> systemValue.coerceIn(1, 4_095)
    }
}

/** Frame pattern used by the glyph animation loop. */
object GlyphAnimation {
    const val STATIC = "static"
    const val PULSE = "pulse"
    const val FLICKER = "flicker"
    const val BREATHING = "breathing"
    const val WAVE = "wave"
    const val PING_PONG = "ping_pong"

    val ALL = listOf(STATIC, PULSE, FLICKER, BREATHING, WAVE, PING_PONG)
}

private fun JSONArray?.toStringSet(): Set<String> {
    if (this == null) return emptySet()
    val result = linkedSetOf<String>()
    for (i in 0 until length()) {
        optString(i).takeIf { it.isNotBlank() }?.let { result.add(it) }
    }
    return result
}

private fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    val result = mutableListOf<String>()
    for (i in 0 until length()) {
        optString(i).takeIf { it.isNotBlank() }?.let { result.add(it) }
    }
    return result
}
