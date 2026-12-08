package com.mattgeorge.tincan

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

/**
 * Symfonium-style Cast volume popup: device name, a slider and NN%, near the top of the screen.
 * Hides itself [HIDE_MS] after the last key press or slider touch. Not focusable, so the volume
 * keys keep going to the activity while it shows. Main thread only.
 */
class CastVolumePopup(private val activity: Activity, private val anchor: View) {

    private val main = Handler(Looper.getMainLooper())
    private val content = LayoutInflater.from(activity).inflate(R.layout.popup_cast_volume, null)
    private val device = content.findViewById<TextView>(R.id.volumeDevice)
    private val slider = content.findViewById<SeekBar>(R.id.volumeSlider)
    private val percent = content.findViewById<TextView>(R.id.volumePercent)
    private val window = PopupWindow(
        content, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false,
    ).apply {
        elevation = 8 * activity.resources.displayMetrics.density
        isTouchable = true
        isOutsideTouchable = false
    }
    private val hide = Runnable { dismiss() }
    private val volumeListener: () -> Unit = {
        if (!CastController.isConnected) dismiss() else refresh()
    }

    init {
        slider.max = CastController.VOLUME_STEPS
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                CastController.setVolume(progress / CastController.VOLUME_STEPS.toDouble(), "popup slider")
                scheduleHide()
            }
            override fun onStartTrackingTouch(bar: SeekBar) = main.removeCallbacks(hide)
            override fun onStopTrackingTouch(bar: SeekBar) = scheduleHide()
        })
    }

    fun show() {
        refresh()
        if (!window.isShowing && anchor.isAttachedToWindow) {
            val top = ViewCompat.getRootWindowInsets(anchor)
                ?.getInsets(WindowInsetsCompat.Type.systemBars())?.top ?: 0
            val margin = (16 * activity.resources.displayMetrics.density).toInt()
            window.showAtLocation(anchor, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, top + margin)
            CastController.addVolumeListener(volumeListener)
        }
        scheduleHide()
    }

    fun dismiss() {
        main.removeCallbacks(hide)
        CastController.removeVolumeListener(volumeListener)
        if (window.isShowing) window.dismiss()
    }

    private fun refresh() {
        device.text = CastController.connectedDeviceName ?: ""
        val v = CaptureState.castVolume ?: 0.0
        slider.progress = (v * CastController.VOLUME_STEPS).roundToInt()
        percent.text = activity.getString(R.string.cast_volume_percent, (v * 100).roundToInt())
    }

    private fun scheduleHide() {
        main.removeCallbacks(hide)
        main.postDelayed(hide, HIDE_MS)
    }

    private companion object {
        const val HIDE_MS = 2_000L
    }
}
