package com.mattgeorge.tincan

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.content.edit
import androidx.media.VolumeProviderCompat
import kotlin.math.roundToInt

/**
 * Experimental "Background volume keys" (off by default, switch in the app). While it's on and a
 * Cast session is connected, runs a REMOTE MediaSessionCompat whose VolumeProviderCompat drives
 * the Cast device, so the system may send the hardware volume keys here even with Tin Can in the
 * background or the screen locked.
 *
 * Android sends volume keys to the most recently "started playing" session, and the source app
 * (e.g. Jango) takes that spot whenever it starts playing or changes track. We can't watch other
 * apps' sessions without notification access, so we re-assert (PAUSED -> PLAYING, which moves us
 * back to the top) when captured audio resumes after silence, and every [REASSERT_MS].
 *
 * Created/released by CaptureService; main thread only. Logs under TinCan.Cast.
 */
class BackgroundVolumeKeys(private val context: Context) {

    private val prefs = prefs(context)
    private val main = Handler(Looper.getMainLooper())
    private var session: MediaSessionCompat? = null
    private var provider: VolumeProviderCompat? = null
    private var lastAssertMs = 0L
    private var audioWas = false

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_ENABLED) sync()
    }
    private val volumeListener: () -> Unit = { sync() }

    private val ticker = object : Runnable {
        override fun run() {
            val audio = CaptureState.audioDetected
            when {
                audio && !audioWas -> reassert("source audio resumed")
                SystemClock.elapsedRealtime() - lastAssertMs >= REASSERT_MS -> reassert("periodic")
            }
            audioWas = audio
            main.postDelayed(this, 1_000)
        }
    }

    fun start() {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        CastController.addVolumeListener(volumeListener)
        sync()
    }

    fun release() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        CastController.removeVolumeListener(volumeListener)
        deactivate("capture stopped")
    }

    private fun sync() {
        val wanted = isEnabled(context) && CastController.isConnected
        when {
            wanted && session == null -> activate()
            !wanted && session != null -> deactivate(if (CastController.isConnected) "switched off" else "cast ended")
            else -> provider?.let { p ->
                val v = currentSteps()
                if (p.currentVolume != v) p.currentVolume = v
            }
        }
    }

    private fun activate() {
        val p = object : VolumeProviderCompat(VOLUME_CONTROL_ABSOLUTE, CastController.VOLUME_STEPS, currentSteps()) {
            override fun onAdjustVolume(direction: Int) {
                // ADJUST_RAISE = 1, ADJUST_LOWER = -1; ignore mute/toggle codes.
                if (direction == 1 || direction == -1) CastController.adjustVolume(direction, "media session")
            }

            override fun onSetVolumeTo(volume: Int) {
                CastController.setVolume(volume / CastController.VOLUME_STEPS.toDouble(), "media session")
            }
        }
        session = MediaSessionCompat(context, "TinCanCastVolume").apply {
            setPlaybackToRemote(p)
            setPlaybackState(state(PlaybackStateCompat.STATE_PLAYING))
            isActive = true
        }
        provider = p
        lastAssertMs = SystemClock.elapsedRealtime()
        audioWas = CaptureState.audioDetected
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, 1_000)
        Log.i(TAG, "background volume keys: remote session ACTIVE (volume ${currentSteps()}/${CastController.VOLUME_STEPS})")
    }

    private fun reassert(reason: String) {
        val s = session ?: return
        s.setPlaybackState(state(PlaybackStateCompat.STATE_PAUSED))
        s.setPlaybackState(state(PlaybackStateCompat.STATE_PLAYING))
        lastAssertMs = SystemClock.elapsedRealtime()
        Log.d(TAG, "background volume keys: re-asserted ($reason)")
    }

    private fun deactivate(reason: String) {
        main.removeCallbacks(ticker)
        val s = session ?: return
        s.isActive = false
        s.release()
        session = null
        provider = null
        Log.i(TAG, "background volume keys: remote session released ($reason)")
    }

    private fun currentSteps(): Int =
        ((CaptureState.castVolume ?: 0.0) * CastController.VOLUME_STEPS).roundToInt()
            .coerceIn(0, CastController.VOLUME_STEPS)

    private fun state(s: Int) = PlaybackStateCompat.Builder()
        .setState(s, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1f)
        .build()

    companion object {
        private const val TAG = "TinCan.Cast"
        private const val KEY_ENABLED = "background_volume_keys"
        private const val REASSERT_MS = 10_000L

        private fun prefs(context: Context): SharedPreferences =
            context.getSharedPreferences("settings", Context.MODE_PRIVATE)

        fun isEnabled(context: Context) = prefs(context).getBoolean(KEY_ENABLED, false)

        fun setEnabled(context: Context, enabled: Boolean) =
            prefs(context).edit { putBoolean(KEY_ENABLED, enabled) }
    }
}
