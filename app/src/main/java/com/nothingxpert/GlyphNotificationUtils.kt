package com.nothingxpert

import android.app.Notification
import android.content.SharedPreferences
import android.service.notification.StatusBarNotification
import org.json.JSONObject

/** A conversation (group or contact) seen in a notification, cached for the picker UI. */
data class DetectedConversation(
    val packageName: String,
    val title: String,
    val isGroup: Boolean,
    val lastSeen: Long
) {
    fun toJson(): String = JSONObject().apply {
        put("pkg", packageName)
        put("title", title)
        put("group", isGroup)
        put("seen", lastSeen)
    }.toString()

    companion object {
        fun fromJson(raw: String): DetectedConversation? = try {
            val o = JSONObject(raw)
            val pkg = o.optString("pkg")
            val title = o.optString("title")
            if (pkg.isBlank() || title.isBlank()) null
            else DetectedConversation(pkg, title, o.optBoolean("group"), o.optLong("seen"))
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Extraction and matching of conversation identities from notifications, plus the
 * cache of detected conversations shared between the listener service and the UI.
 */
object GlyphNotificationUtils {
    const val PREF_GLYPH_NOTIF_CONVERSATIONS = "pref_glyph_notif_conversations"
    private const val MAX_DETECTED_CONVERSATIONS = 300

    // In-memory copy of the detected-conversation cache: the listener hits this for
    // every notification, so the JSON is only parsed once and rewritten debounced.
    private val detectedLock = Any()
    private var detectedCache: MutableMap<String, DetectedConversation>? = null
    private var detectedPersistScheduled = false
    private val detectedPersistExecutor = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "GlyphNotif-DetectedPersist").apply { isDaemon = true }
    }

    /** Names a notification can be matched against (group/contact/sender). */
    fun extractConversationCandidates(sbn: StatusBarNotification): List<String> {
        val extras = sbn.notification?.extras ?: return emptyList()
        val out = linkedSetOf<String>()

        fun add(value: CharSequence?) {
            value?.toString()?.let { normalizeTitle(it) }?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
        }

        add(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE))
        add(extras.getCharSequence(Notification.EXTRA_TITLE))
        add(extras.getCharSequence(Notification.EXTRA_SUB_TEXT))

        val people = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST, android.app.Person::class.java)
        } else {
            @Suppress("DEPRECATION")
            extras.getParcelableArrayList<android.app.Person>(Notification.EXTRA_PEOPLE_LIST)
        }
        people?.forEach { add(it.name) }

        @Suppress("DEPRECATION")
        (extras.getParcelable("android.messagingStyle") as? Notification.MessagingStyle)
            ?.messages
            ?.forEach { add(it.sender) }

        return out.toList()
    }

    /**
     * Group summaries append a message counter to the title ("Team (3 messages)").
     * Strip it so the same conversation keeps one identity.
     */
    fun normalizeTitle(raw: String): String =
        raw.replace(Regex("""\s*\(\d+\s*(messages?|mensajes?)\)\s*$"""), "").trim()

    /** Primary conversation identity shown in the picker: (title, isGroup). */
    fun extractPrimaryConversation(sbn: StatusBarNotification): Pair<String, Boolean>? {
        val extras = sbn.notification?.extras ?: return null
        val conversationTitle =
            extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.let { normalizeTitle(it) }
        @Suppress("DEPRECATION")
        val messaging = extras.getParcelable("android.messagingStyle") as? Notification.MessagingStyle

        if (!conversationTitle.isNullOrEmpty()) return conversationTitle to true
        if (messaging != null && messaging.isGroupConversation) {
            val title = messaging.conversationTitle?.toString()?.let { normalizeTitle(it) }
                ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.let { normalizeTitle(it) }
            if (!title.isNullOrEmpty()) return title to true
        }
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.let { normalizeTitle(it) }
        if (!title.isNullOrEmpty()) return title to false
        return null
    }

    /** Stores the conversation of [sbn] in the picker cache, keeping the most recent. */
    fun recordDetectedConversation(prefs: SharedPreferences, sbn: StatusBarNotification, packageName: String) {
        val (title, isGroup) = extractPrimaryConversation(sbn) ?: return
        val now = System.currentTimeMillis()
        synchronized(detectedLock) {
            val cache = detectedCache ?: prefs
                .getStringSet(PREF_GLYPH_NOTIF_CONVERSATIONS, emptySet()).orEmpty()
                .mapNotNull { DetectedConversation.fromJson(it) }
                .associateBy { "${it.packageName}\u0001${it.title}" }
                .toMutableMap()
                .also { detectedCache = it }
            cache["$packageName\u0001$title"] = DetectedConversation(packageName, title, isGroup, now)
            if (cache.size > MAX_DETECTED_CONVERSATIONS) {
                val keep = cache.entries
                    .sortedByDescending { it.value.lastSeen }
                    .take(MAX_DETECTED_CONVERSATIONS)
                    .associateBy({ it.key }, { it.value })
                cache.clear()
                cache.putAll(keep)
            }
            if (detectedPersistScheduled) return
            detectedPersistScheduled = true
        }
        detectedPersistExecutor.schedule({
            val snapshot = synchronized(detectedLock) {
                detectedPersistScheduled = false
                detectedCache?.values?.map { it.toJson() }?.toSet() ?: emptySet()
            }
            prefs.edit().putStringSet(PREF_GLYPH_NOTIF_CONVERSATIONS, snapshot).apply()
        }, 500L, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    fun loadDetectedConversations(prefs: SharedPreferences, packageName: String? = null): List<DetectedConversation> {
        val persisted = prefs.getStringSet(PREF_GLYPH_NOTIF_CONVERSATIONS, emptySet()).orEmpty()
            .mapNotNull { DetectedConversation.fromJson(it) }
        val inMemory = synchronized(detectedLock) { detectedCache?.values?.toList().orEmpty() }
        return (persisted + inMemory)
            // Merge entries stored before title normalization ("Group (3 messages)").
            .map { it.copy(title = normalizeTitle(it.title)) }
            .filter { it.title.isNotEmpty() }
            .groupBy { "${it.packageName}\u0001${it.title}" }
            .mapNotNull { (_, entries) -> entries.maxByOrNull { it.lastSeen } }
            .filter { packageName == null || it.packageName == packageName }
            .sortedByDescending { it.lastSeen }
    }
}
