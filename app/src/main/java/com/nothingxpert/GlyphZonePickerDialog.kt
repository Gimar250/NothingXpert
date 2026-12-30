package com.nothingxpert

import android.content.DialogInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nothingxpert.ui.GlyphZoneView

/**
 * Dialog that shows an interactive glyph zone picker.
 * Users tap zones on a phone silhouette to select/deselect them.
 */
class GlyphZonePickerDialog : DialogFragment() {

    companion object {
        private const val TAG = "GlyphZonePickerDialog"
        private const val ARG_DEVICE_TYPE = "device_type"
        private const val ARG_SELECTED_ZONES = "selected_zones"
        private const val STATE_SELECTED_ZONES = "state_selected_zones"

        const val RESULT_KEY = "glyph_zone_picker_result"
        const val RESULT_ZONES = "zones"

        fun show(
            fm: FragmentManager,
            deviceType: GlyphZoneView.DeviceType,
            preSelectedZones: Set<String> = emptySet()
        ) {
            val dialog = GlyphZonePickerDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_DEVICE_TYPE, deviceType.name)
                    putStringArrayList(ARG_SELECTED_ZONES, ArrayList(preSelectedZones))
                }
            }
            dialog.show(fm, TAG)
        }
    }

    private lateinit var glyphZoneView: GlyphZoneView
    private lateinit var selectedZonesLabel: TextView
    private var currentDeviceType: GlyphZoneView.DeviceType = GlyphZoneView.DeviceType.PHONE_2
    private val previewHandler = Handler(Looper.getMainLooper())
    private var pendingPreviewRunnable: Runnable? = null
    private var keepPreviewOnDismiss = false

    override fun onCreateDialog(savedInstanceState: Bundle?): android.app.Dialog {
        val context = requireContext()
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_glyph_zone_picker, null)
        FontHelper.applyToView(context, view)

        glyphZoneView = view.findViewById(R.id.glyph_zone_view)
        selectedZonesLabel = view.findViewById(R.id.selected_zones_label)

        // Set device type
        val deviceTypeName = arguments?.getString(ARG_DEVICE_TYPE) ?: GlyphZoneView.DeviceType.PHONE_2.name
        val deviceType = GlyphZoneView.DeviceType.valueOf(deviceTypeName)
        currentDeviceType = deviceType
        glyphZoneView.deviceType = deviceType

        // Pre-select zones
        val preSelectedRaw = savedInstanceState?.getStringArrayList(STATE_SELECTED_ZONES)?.toSet()
            ?: arguments?.getStringArrayList(ARG_SELECTED_ZONES)?.toSet() ?: emptySet()
        val preSelected = normalizeLegacyZones(preSelectedRaw, deviceType)
        // Zones are built on layout, so post the selection
        glyphZoneView.post {
            glyphZoneView.setSelectedZoneIds(preSelected)
            updateLabel(preSelected)
            GlyphNotificationService.setPickerPreviewZones(preSelected)
        }

        glyphZoneView.onZoneSelectionChanged = { zones ->
            updateLabel(zones)
            pendingPreviewRunnable?.let { previewHandler.removeCallbacks(it) }
            val runnable = Runnable {
                GlyphNotificationService.setPickerPreviewZones(zones)
            }
            pendingPreviewRunnable = runnable
            previewHandler.postDelayed(runnable, 80L)
        }

        return MaterialAlertDialogBuilder(context)
            .setTitle(R.string.glyph_notif_select_zones)
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // Drop the picker preview before handing the selection back: the editor
                // sets its own preview from the callback and must not be cleared after it.
                keepPreviewOnDismiss = true
                pendingPreviewRunnable?.let { previewHandler.removeCallbacks(it) }
                pendingPreviewRunnable = null
                GlyphNotificationService.clearPickerPreview()
                parentFragmentManager.setFragmentResult(
                    RESULT_KEY,
                    Bundle().apply {
                        putStringArrayList(RESULT_ZONES, ArrayList(glyphZoneView.getSelectedZoneIds()))
                    }
                )
            }
            .setNegativeButton(android.R.string.cancel) { _, _ ->
                GlyphNotificationService.clearPickerPreview()
            }
            .create()
    }

    private fun updateLabel(zones: Set<String>) {
        if (zones.isEmpty()) {
            selectedZonesLabel.text = getString(R.string.glyph_notif_no_zones_selected)
        } else {
            selectedZonesLabel.text = zones
                .sortedBy { zoneSortKey(it) }
                .joinToString(" · ") { zoneDisplayName(it) }
        }
    }

    private fun normalizeLegacyZones(
        zones: Set<String>,
        deviceType: GlyphZoneView.DeviceType
    ): Set<String> {
        if (deviceType != GlyphZoneView.DeviceType.PHONE_2) return zones

        val normalized = zones.toMutableSet()
        if (normalized.remove("STRIP")) {
            normalized.add("STRIP_LEFT")
            normalized.add("STRIP_RIGHT")
        }
        if (normalized.remove("CURVE")) {
            // Legacy CURVE covered channels C2-C6, where C2 is STRIP_LEFT.
            normalized.add("STRIP_LEFT")
            normalized.add("CURVE_LEFT")
            normalized.add("CURVE_BOTTOM_LEFT")
            normalized.add("CURVE_BOTTOM_RIGHT")
            normalized.add("CURVE_RIGHT")
        }
        return normalized
    }

    private fun zoneSortKey(zone: String): Int =
        GlyphZoneNames.sortKey(zone, currentDeviceType == GlyphZoneView.DeviceType.PHONE_1)

    private fun zoneDisplayName(zone: String): String =
        GlyphZoneNames.displayName(zone, currentDeviceType == GlyphZoneView.DeviceType.PHONE_1)

    override fun onDestroyView() {
        pendingPreviewRunnable?.let { previewHandler.removeCallbacks(it) }
        pendingPreviewRunnable = null
        if (!keepPreviewOnDismiss) GlyphNotificationService.clearPickerPreview()
        super.onDestroyView()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::glyphZoneView.isInitialized) {
            outState.putStringArrayList(
                STATE_SELECTED_ZONES,
                ArrayList(glyphZoneView.getSelectedZoneIds())
            )
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        if (!keepPreviewOnDismiss) GlyphNotificationService.clearPickerPreview()
        super.onDismiss(dialog)
    }
}
