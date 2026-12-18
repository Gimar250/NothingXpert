package com.nothingxpert

import android.content.SharedPreferences
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Picker for the conversations (groups/contacts) that trigger a glyph rule.
 * The first row selects "all notifications of this app".
 */
class GlyphConversationPickerDialog : DialogFragment() {

    companion object {
        private const val TAG = "GlyphConvPicker"
        private const val ARG_PACKAGE = "arg_package"
        private const val ARG_MODE = "arg_mode"
        private const val ARG_SELECTED = "arg_selected"

        private var onResult: ((filterMode: String, conversations: List<String>) -> Unit)? = null

        fun show(
            fm: FragmentManager,
            packageName: String,
            filterMode: String,
            selected: List<String>,
            onResult: (filterMode: String, conversations: List<String>) -> Unit
        ) {
            this.onResult = onResult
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

    private lateinit var adapter: ConversationAdapter
    private lateinit var prefs: SharedPreferences
    private lateinit var packageName: String
    private var allMode = true

    override fun onCreateDialog(savedInstanceState: Bundle?): android.app.Dialog {
        val context = requireContext()
        packageName = arguments?.getString(ARG_PACKAGE) ?: return super.onCreateDialog(savedInstanceState)
        allMode = (arguments?.getString(ARG_MODE) ?: GlyphRule.FilterMode.ALL) == GlyphRule.FilterMode.ALL
        val selected = arguments?.getStringArrayList(ARG_SELECTED)?.toSet() ?: emptySet()

        prefs = AppPrefs.get(context)
        val conversations = GlyphNotificationUtils.loadDetectedConversations(
            prefs,
            packageName.takeUnless { it == GlyphRule.WILDCARD_PACKAGE }
        )

        val view = LayoutInflater.from(context).inflate(R.layout.dialog_glyph_conversation_picker, null)
        val recycler = view.findViewById<RecyclerView>(R.id.recycler_conversations)
        val empty = view.findViewById<TextView>(R.id.empty_conversations)

        adapter = ConversationAdapter(
            items = conversations,
            allMode = allMode,
            selected = selected,
            appLabel = appLabel(packageName)
        ) { mode, _ ->
            allMode = mode == GlyphRule.FilterMode.ALL
        }
        recycler.layoutManager = LinearLayoutManager(context)
        recycler.adapter = adapter

        empty.visibility = if (conversations.isEmpty()) View.VISIBLE else View.GONE

        return MaterialAlertDialogBuilder(context)
            .setTitle(R.string.glyph_notif_conversations_title)
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (allMode) {
                    onResult?.invoke(GlyphRule.FilterMode.ALL, emptyList())
                } else {
                    onResult?.invoke(GlyphRule.FilterMode.SELECTED, adapter.getSelectedTitles())
                }
                onResult = null
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                onResult = null
            }
            .create()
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

    override fun onDestroyView() {
        super.onDestroyView()
        onResult = null
    }

    // --- Adapter ---

    private class ConversationAdapter(
        private val items: List<DetectedConversation>,
        allMode: Boolean,
        selected: Set<String>,
        private val appLabel: String?,
        private val onModeChanged: (String, Set<String>) -> Unit
    ) : RecyclerView.Adapter<ConversationAdapter.ViewHolder>() {

        private var allChecked = allMode
        private val checked = selected.toMutableSet()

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
                holder.title.text = holder.itemView.context.getString(R.string.glyph_notif_all_notifications)
                holder.subtitle.text = appLabel.orEmpty()
                holder.subtitle.visibility = if (appLabel != null) View.VISIBLE else View.GONE
                holder.check.isChecked = allChecked
                holder.itemView.setOnClickListener {
                    allChecked = true
                    checked.clear()
                    onModeChanged(GlyphRule.FilterMode.ALL, emptySet())
                    notifyDataSetChanged()
                }
                return
            }

            val conversation = items[position - 1]
            holder.icon.setImageResource(R.drawable.ic_settings_apps)
            holder.title.text = conversation.title
            holder.subtitle.text = if (conversation.isGroup) {
                holder.itemView.context.getString(R.string.glyph_notif_group_tag)
            } else {
                holder.itemView.context.getString(R.string.glyph_notif_contact_tag)
            }
            holder.check.isChecked = checked.contains(conversation.title)
            holder.itemView.setOnClickListener {
                allChecked = false
                val title = conversation.title
                if (!checked.remove(title)) checked.add(title)
                onModeChanged(GlyphRule.FilterMode.SELECTED, checked.toSet())
                notifyDataSetChanged()
            }
        }

        fun getSelectedTitles(): List<String> = checked.toList()

        override fun getItemCount() = items.size + 1
    }
}
