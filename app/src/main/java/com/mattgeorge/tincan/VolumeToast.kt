package com.mattgeorge.tincan

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import kotlin.math.roundToInt

/**
 * Feedback for volume keys pressed while Tin Can is in the background. With the plain (not
 * MediaStyle) notification Android no longer shows its volume bar for our remote session, so we
 * show a short text Toast instead: "<device> · NN%".
 *
 * Only [BackgroundVolumeKeys] calls this, and only from a key press (onAdjustVolume), so changes
 * from Google Home, a Nest Hub or the notification buttons never show one. In the foreground the
 * in-app popup ([CastVolumePopup]) handles it, so we stay quiet.
 *
 * The previous Toast is cancelled before a new one shows, and a burst of presses is coalesced to
 * at most one Toast every [MIN_INTERVAL_MS] carrying the latest value. The coalescing matters:
 * Android rate-limits Toasts from background apps (about 3 per 20 s), and every show counts.
 *
 * Main thread only. Logs under TinCan.Cast.
 */
object VolumeToast {

    private const val TAG = "TinCan.Cast"
    private const val MIN_INTERVAL_MS = 700L

    private val main = Handler(Looper.getMainLooper())
    private var toast: Toast? = null
    private var lastShownMs = 0L
    private var appContext: Context? = null
    private val showLatest = Runnable { appContext?.let(::showNow) }

    /** A volume key changed the Cast volume. Shows (or schedules) a Toast if we're in the background. */
    fun onKeyVolumeChange(context: Context) {
        if (TinCanApp.inForeground) return
        appContext = context.applicationContext
        if (main.hasCallbacks(showLatest)) return // already scheduled; it reads the latest value
        val wait = lastShownMs + MIN_INTERVAL_MS - SystemClock.elapsedRealtime()
        if (wait <= 0) showNow(context.applicationContext) else main.postDelayed(showLatest, wait)
    }

    /** Hide any Toast still showing (cast ended, capture stopped). */
    fun cancel() {
        main.removeCallbacks(showLatest)
        toast?.cancel()
        toast = null
    }

    private fun showNow(context: Context) {
        if (TinCanApp.inForeground) return
        val volume = CaptureState.castVolume ?: return
        val device = CastController.connectedDeviceName ?: return
        val text = context.getString(R.string.volume_toast, device, (volume * 100).roundToInt())
        toast?.cancel()
        toast = Toast.makeText(context, text, Toast.LENGTH_SHORT).also { it.show() }
        lastShownMs = SystemClock.elapsedRealtime()
        Log.d(TAG, "volume toast: $text")
    }
}
