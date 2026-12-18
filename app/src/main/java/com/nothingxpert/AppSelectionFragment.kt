package com.nothingxpert

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.materialswitch.MaterialSwitch

/**
 * App list with a switch per app, backed by a StringSet preference.
 * Subclasses only name the preference and the strings.
 */
abstract class AppSelectionFragment : Fragment() {

    /** Preferences key holding the selected package names. */
    protected abstract val prefKey: String
    protected abstract val titleRes: Int
    protected abstract val summaryRes: Int
    protected abstract val filterOnRes: Int
    protected abstract val filterOffRes: Int

    override fun onAttach(context: Context) {
        super.onAttach(LocaleHelper.setLocale(context))
    }

    private lateinit var recyclerView: RecyclerView
    private lateinit var progressBar: ProgressBar
    private lateinit var prefs: SharedPreferences
    private lateinit var adapter: AppSelectionAdapter
    private var fullList: List<AppInfo> = emptyList()
    private var sortDescending = false
    private var showSelectedOnly = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            prefs = AppPrefs.get(requireContext())
        } catch (e: Exception) {
            prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(requireContext())
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? = inflater.inflate(R.layout.fragment_app_list, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        recyclerView = view.findViewById(R.id.recycler_view)
        progressBar = view.findViewById(R.id.progress_bar)

        view.findViewById<TextView>(R.id.app_lock_title).setText(titleRes)
        view.findViewById<TextView>(R.id.app_lock_summary).setText(summaryRes)

        recyclerView.layoutManager = LinearLayoutManager(context)
        loadApps()
    }

    private fun loadApps() {
        progressBar.visibility = View.VISIBLE
        recyclerView.visibility = View.GONE

        // Capture what the worker needs: the fragment may be detached when it finishes.
        val appContext = requireContext().applicationContext
        val selfPackage = appContext.packageName
        val mainHandler = Handler(Looper.getMainLooper())
        Thread {
            val pm = appContext.packageManager
            val intent = android.content.Intent(android.content.Intent.ACTION_MAIN, null)
            intent.addCategory(android.content.Intent.CATEGORY_LAUNCHER)

            val apps = pm.queryIntentActivities(intent, 0)

            val appList = apps.mapNotNull { resolveInfo ->
                val packageName = resolveInfo.activityInfo.packageName
                if (packageName == selfPackage) return@mapNotNull null // hide self

                AppInfo(
                    label = resolveInfo.loadLabel(pm).toString(),
                    packageName = packageName,
                    icon = resolveInfo.loadIcon(pm)
                )
            }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }

            mainHandler.post {
                if (!isAdded) return@post
                val selectedSet = prefs.getStringSet(prefKey, emptySet()) ?: emptySet()
                fullList = appList
                adapter = AppSelectionAdapter(appList, selectedSet.toMutableSet()) { pkg, isSelected ->
                    val currentSet = prefs.getStringSet(prefKey, emptySet())?.toMutableSet() ?: mutableSetOf()
                    if (isSelected) currentSet.add(pkg) else currentSet.remove(pkg)
                    prefs.edit().putStringSet(prefKey, currentSet).commit()
                    PrefsUtil.ensurePrefsAccessible(requireContext())
                }
                recyclerView.adapter = adapter
                progressBar.visibility = View.GONE
                recyclerView.visibility = View.VISIBLE
                applyFilters()
            }
        }.start()
    }

    fun toggleSort() {
        sortDescending = !sortDescending
        applyFilters()
    }

    fun toggleFilter() {
        showSelectedOnly = !showSelectedOnly
        val toastMsg = getString(if (showSelectedOnly) filterOnRes else filterOffRes)
        android.widget.Toast.makeText(requireContext(), toastMsg, android.widget.Toast.LENGTH_SHORT).show()
        applyFilters()
    }

    private fun applyFilters() {
        if (!::adapter.isInitialized) return
        val selectedSet = prefs.getStringSet(prefKey, emptySet()) ?: emptySet()
        var list = fullList
        if (showSelectedOnly) {
            list = list.filter { selectedSet.contains(it.packageName) }
        }
        list = if (sortDescending) {
            list.sortedByDescending { it.label.lowercase() }
        } else {
            list.sortedBy { it.label.lowercase() }
        }
        adapter.updateData(list, selectedSet)
        view?.findViewById<TextView>(R.id.empty_state)?.visibility =
            if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    data class AppInfo(val label: String, val packageName: String, val icon: android.graphics.drawable.Drawable)

    class AppSelectionAdapter(
        private var apps: List<AppInfo>,
        private val selectedPackages: MutableSet<String>,
        private val onToggle: (String, Boolean) -> Unit
    ) : RecyclerView.Adapter<AppSelectionAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.app_icon)
            val label: TextView = view.findViewById(R.id.app_label)
            val packagename: TextView = view.findViewById(R.id.app_package)
            val switch: MaterialSwitch = view.findViewById(R.id.app_switch)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_app_lock, parent, false)
            FontHelper.applyToView(parent.context, view)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val app = apps[position]
            holder.label.text = app.label
            holder.packagename.text = app.packageName
            holder.icon.setImageDrawable(app.icon)

            // Remove listener to avoid triggering during recycle
            holder.switch.setOnCheckedChangeListener(null)
            holder.switch.isChecked = selectedPackages.contains(app.packageName)

            holder.switch.setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) selectedPackages.add(app.packageName) else selectedPackages.remove(app.packageName)
                onToggle(app.packageName, isChecked)
            }
            // Also toggle on row click
            holder.itemView.setOnClickListener {
                holder.switch.isChecked = !holder.switch.isChecked
            }
        }

        override fun getItemCount() = apps.size

        fun updateData(newList: List<AppInfo>, selectedSet: Set<String>) {
            apps = newList
            selectedPackages.clear()
            selectedPackages.addAll(selectedSet)
            notifyDataSetChanged()
        }
    }
}
