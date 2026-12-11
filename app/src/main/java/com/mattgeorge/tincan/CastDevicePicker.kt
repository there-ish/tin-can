package com.mattgeorge.tincan

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

/**
 * "Cast to" dialog: the Cast devices discovery has found, updated live as they come and go, with a
 * tick on the chosen one. Picking a device only remembers it; Start and Cast connects to it. If
 * Tin Can is already casting, [onPicked] switches to the new device straight away.
 * Main thread only.
 */
class CastDevicePicker(private val activity: Activity, private val onPicked: (AppSettings.CastDevice) -> Unit) {

    private var devices: List<CastController.Device> = emptyList()
    private var dialog: AlertDialog? = null
    private lateinit var empty: TextView

    private val adapter = object : BaseAdapter() {
        override fun getCount() = devices.size
        override fun getItem(position: Int) = devices[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(activity).inflate(R.layout.item_device, parent, false)
            val d = devices[position]
            val chosen = AppSettings.castDevice(activity)
            val isChosen = chosen?.routeId == d.routeId || (chosen != null && chosen.name == d.name)
            val connected = chosen != null && isChosen && CastController.isConnectedTo(chosen)
            v.findViewById<TextView>(R.id.deviceItemName).text = d.name
            v.findViewById<TextView>(R.id.deviceItemSub).apply {
                text = if (connected) activity.getString(R.string.device_connected) else d.description
                visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            v.findViewById<ImageView>(R.id.deviceItemIcon).setImageResource(
                if (connected) R.drawable.ic_cast_connected else R.drawable.ic_cast,
            )
            v.findViewById<View>(R.id.deviceItemCheck).visibility = if (isChosen) View.VISIBLE else View.INVISIBLE
            return v
        }
    }

    private val devicesListener: () -> Unit = { refresh() }

    fun show() {
        if (dialog?.isShowing == true) return
        val list = ListView(activity).apply {
            adapter = this@CastDevicePicker.adapter
            divider = null
            setOnItemClickListener { _, _, position, _ ->
                val d = devices[position]
                val device = AppSettings.CastDevice(d.routeId, d.name)
                AppSettings.setCastDevice(activity, device)
                dialog?.dismiss()
                onPicked(device)
            }
        }
        empty = TextView(activity).apply {
            val pad = (24 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val content = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(empty)
            addView(list)
        }
        CastController.addDevicesListener(devicesListener)
        CastController.rescan() // an active scan finds devices faster while the dialog is open
        dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.device_picker_title)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { CastController.removeDevicesListener(devicesListener) }
            .show()
        refresh()
    }

    fun dismiss() = dialog?.dismiss()

    private fun refresh() {
        devices = CastController.devices()
        adapter.notifyDataSetChanged()
        empty.visibility = if (devices.isEmpty()) View.VISIBLE else View.GONE
        empty.setText(
            if (Permissions.localNetworkOn(activity)) R.string.device_picker_searching else R.string.device_picker_no_network,
        )
    }
}
