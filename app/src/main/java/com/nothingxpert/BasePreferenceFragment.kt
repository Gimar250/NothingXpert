package com.nothingxpert

import android.content.Context
import android.os.Bundle
import android.view.View
import androidx.preference.PreferenceFragmentCompat
import androidx.recyclerview.widget.RecyclerView

abstract class BasePreferenceFragment : PreferenceFragmentCompat() {

    override fun onAttach(context: Context) {
        super.onAttach(LocaleHelper.setLocale(context))
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Preference rows are bound lazily by the fragment's RecyclerView, after the
        // activity's one-time font pass: apply the locale-aware Nothing font per row.
        (view as? RecyclerView)?.addOnChildAttachStateChangeListener(
            object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(child: View) {
                    FontHelper.applyToView(requireContext(), child)
                }

                override fun onChildViewDetachedFromWindow(child: View) = Unit
            }
        )
    }
}
