package com.nothingxpert

import android.Manifest
import android.content.SharedPreferences
import android.text.Editable
import android.text.TextWatcher
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText

/**
 * Picker for the conversations that trigger a glyph rule.
 * Cross-app contact filters list device contacts; app rules list the conversations
 * detected for that app. The first row selects "all notifications of this app".
 */
class GlyphConversationPickerDialog : DialogFragment() {

    companion object {
        private const val TAG = "GlyphContactPicker"
        private const val ARG_PACKAGE = "arg_package"
        private const val ARG_MODE = "arg_mode"
        private const val ARG_SELECTED = "arg_selected"
        private const val STATE_MODE = "state_mode"
        private const val STATE_SELECTED = "state_selected"

        const val RESULT_KEY = "glyph_conversation_picker_result"
        const val RESULT_MODE = "mode"
        const val RESULT_TITLES = "titles"

        fun hasContactsPermission(context: android.content.Context): Boolean =
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
                PackageManager.PERMISSION_GRANTED

        fun show(
            fm: FragmentManager,
            packageName: String,
            filterMode: String,
            selected: List<String>
        ) {
            val dialog = GlyphConversationPickerDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_PACKAGE, packageName)
                    putString(ARG_MODE, filterMode)
                    putStringArrayList(ARG_SELECTED, ArrayList(selected))
                }
            }
            dialog.show(fm, TAG)
        }
    }

    private lateinit var adapter: PickerAdapter
    private var allMode = true

    override fun onCreateDialog(savedInstanceState: Bundle?): android.app.Dialog {
        val context = requireContext()
        val packageName = arguments?.getString(ARG_PACKAGE).orEmpty()
        allMode = savedInstanceState?.getString(STATE_MODE)
            ?.let { it == GlyphRule.FilterMode.ALL }
            ?: ((arguments?.getString(ARG_MODE) ?: GlyphRule.FilterMode.ALL) == GlyphRule.FilterMode.ALL)
        val selected = savedInstanceState?.getStringArrayList(STATE_SELECTED)?.toSet()
            ?: arguments?.getStringArrayList(ARG_SELECTED)?.toSet() ?: emptySet()

        val isContactMode = packageName == GlyphRule.WILDCARD_PACKAGE
        val contactsPermission = hasContactsPermission(context)
        val items = if (isContactMode) emptyList() else loadConversations(packageName)

        val view = LayoutInflater.from(context).inflate(R.layout.dialog_glyph_conversation_picker, null)
        FontHelper.applyToView(context, view)
        val recycler = view.findViewById<RecyclerView>(R.id.recycler_conversations)
        val empty = view.findViewById<TextView>(R.id.empty_conversations)
        val search = view.findViewById<TextInputEditText>(R.id.search_input)
        search.hint = getString(
            if (isContactMode) R.string.glyph_notif_search_contacts_hint
            else R.string.glyph_notif_search_conversations_hint
        )
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                adapter.filter(s?.toString().orEmpty())
            }
        })

        adapter = PickerAdapter(
            initialItems = items,
            allMode = allMode,
            selected = selected,
            allTitle = getString(
                if (isContactMode) R.string.glyph_notif_all_notifications_short
                else R.string.glyph_notif_all_notifications
            ),
            appLabel = appLabel(packageName)
        ) { mode ->
            allMode = mode == GlyphRule.FilterMode.ALL
        }
        recycler.layoutManager = LinearLayoutManager(context)
        recycler.adapter = adapter

        empty.text = when {
            !isContactMode -> getString(R.string.glyph_notif_no_conversations)
            !contactsPermission -> getString(R.string.glyph_notif_contacts_permission_needed)
            else -> getString(R.string.glyph_notif_no_contacts)
        }
        empty.visibility = if (items.isEmpty() && !(isContactMode && contactsPermission)) View.VISIBLE else View.GONE

        if (isContactMode && contactsPermission) {
            // The contacts provider query can take seconds: keep it off the main thread.
            val appContext = context.applicationContext
            val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
            Thread {
                val rows = loadContacts(appContext)
                mainHandler.post {
                    if (!isAdded) return@post
                    adapter.setItems(rows)
                    empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
                }
            }.start()
        }

        return MaterialAlertDialogBuilder(context)
            .setTitle(
                if (isContactMode) R.string.glyph_notif_contacts_title
                else R.string.glyph_notif_conversations_title
            )
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                parentFragmentManager.setFragmentResult(
                    RESULT_KEY,
                    Bundle().apply {
                        putString(
                            RESULT_MODE,
                            if (allMode) GlyphRule.FilterMode.ALL else GlyphRule.FilterMode.SELECTED
                        )
                        putStringArrayList(
                            RESULT_TITLES,
                            ArrayList(if (allMode) emptyList() else adapter.getSelectedTitles())
                        )
                    }
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
    }

    private data class PickerRow(val name: String, val photoUri: String?)

    private fun loadConversations(packageName: String): List<PickerRow> =
        GlyphNotificationUtils.loadDetectedConversations(AppPrefs.get(requireContext()), packageName)
            .map { PickerRow(it.title, null) }

    private fun loadContacts(context: android.content.Context): List<PickerRow> {
        val rows = LinkedHashMap<String, String?>()
        try {
            val cursor = context.contentResolver.query(
                ContactsContract.Contacts.CONTENT_URI,
                arrayOf(
                    ContactsContract.Contacts.DISPLAY_NAME_PRIMARY,
                    ContactsContract.Contacts.PHOTO_THUMBNAIL_URI
                ),
                null,
                null,
                "${ContactsContract.Contacts.DISPLAY_NAME_PRIMARY} COLLATE NOCASE ASC"
            )
            cursor?.use {
                while (it.moveToNext()) {
                    val name = it.getString(0)?.trim().orEmpty()
                    if (name.isEmpty()) continue
                    rows.putIfAbsent(name, it.getString(1))
                }
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to load contacts: ${e.message}")
        }
        return rows.map { (name, photo) -> PickerRow(name, photo) }
    }

    private fun appLabel(packageName: String): String? {
        if (packageName == GlyphRule.WILDCARD_PACKAGE) return null
        return try {
            val pm = requireContext().packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
        } catch (e: Exception) {
            null
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::adapter.isInitialized) return
        // Keep what was ticked in the dialog across rotation.
        outState.putString(
            STATE_MODE,
            if (adapter.isAllMode()) GlyphRule.FilterMode.ALL else GlyphRule.FilterMode.SELECTED
        )
        outState.putStringArrayList(STATE_SELECTED, ArrayList(adapter.getSelectedTitles()))
    }

    // --- Adapter ---

    private class PickerAdapter(
        initialItems: List<PickerRow>,
        allMode: Boolean,
        selected: Set<String>,
        private val allTitle: String,
        private val appLabel: String?,
        private val onModeChanged: (String) -> Unit
    ) : RecyclerView.Adapter<PickerAdapter.ViewHolder>() {

        private var allItems = initialItems
        private var items = initialItems
        private var filterQuery = ""
        private var allChecked = allMode
        private val checked = selected.toMutableSet()

        fun filter(query: String) {
            filterQuery = query.trim()
            items = if (filterQuery.isEmpty()) allItems
            else allItems.filter { it.name.contains(filterQuery, ignoreCase = true) }
            notifyDataSetChanged()
        }

        fun setItems(newItems: List<PickerRow>) {
            allItems = newItems
            filter(filterQuery)
        }

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.conv_icon)
            val title: TextView = view.findViewById(R.id.conv_title)
            val subtitle: TextView = view.findViewById(R.id.conv_subtitle)
            val check: CheckBox = view.findViewById(R.id.conv_check)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_glyph_conversation, parent, false)
            FontHelper.applyToView(parent.context, view)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            if (position == 0) {
                holder.icon.setImageResource(R.drawable.ic_settings_apps)
                holder.title.text = allTitle
                holder.subtitle.text = appLabel.orEmpty()
                holder.subtitle.visibility = if (appLabel != null) View.VISIBLE else View.GONE
                holder.check.isChecked = allChecked
                holder.itemView.setOnClickListener {
                    allChecked = true
                    checked.clear()
                    onModeChanged(GlyphRule.FilterMode.ALL)
                    notifyDataSetChanged()
                }
                return
            }

            val contact = items[position - 1]
            if (!contact.photoUri.isNullOrEmpty()) {
                try {
                    holder.icon.setImageURI(Uri.parse(contact.photoUri))
                } catch (_: Exception) {
                    holder.icon.setImageResource(R.drawable.ic_settings_apps)
                }
            } else {
                holder.icon.setImageResource(R.drawable.ic_settings_apps)
            }
            holder.title.text = contact.name
            holder.subtitle.visibility = View.GONE
            holder.check.isChecked = checked.contains(contact.name)
            holder.itemView.setOnClickListener {
                allChecked = false
                if (!checked.remove(contact.name)) checked.add(contact.name)
                onModeChanged(GlyphRule.FilterMode.SELECTED)
                notifyDataSetChanged()
            }
        }

        fun getSelectedTitles(): List<String> = checked.toList()

        fun isAllMode(): Boolean = allChecked

        override fun getItemCount() = items.size + 1
    }
}
