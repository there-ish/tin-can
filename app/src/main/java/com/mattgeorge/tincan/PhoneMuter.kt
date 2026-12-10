package com.mattgeorge.tincan

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit

/**
 * "Mute phone while casting": while capture is running and a Cast session is connected, sets the
 * phone's STREAM_MUSIC volume to 0 and restores the previous level when casting stops. Playback
 * capture taps the audio before the phone's volume is applied, so the Cast stream is unaffected.
 *
 * The saved level is persisted, so if Tin Can dies mid-cast, [restoreAfterCrash] (called from
 * [TinCanApp] when the process next starts) puts it back.
 *
 * While muted, the mute is ENFORCED: any rise in STREAM_MUSIC (a volume key that reached the phone
 * instead of the Cast device, the volume slider, another app) is put back to 0 straight away.
 * Stage 4 only muted once at connect time, so turning the phone up afterwards let the source app
 * play out loud on the phone. To hear the phone, switch the setting off.
 *
 * Restoring only happens if the phone is still at 0 (which, while enforced, it always is).
 *
 * Created/released by CaptureService; main thread only. Logs under TinCan.Main.
 */
class PhoneMuter(private val context: Context) {

    private val audio = context.getSystemService(AudioManager::class.java)
    private val prefs = AppSettings.prefs(context)
    private var muted = false

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AppSettings.KEY_MUTE_PHONE) sync()
    }
    private val castListener: () -> Unit = { sync() }
    private var sourceWasPlaying = SourceSessionWatcher.current.playing
    private val sourceListener: (SourceSessionWatcher.NowPlaying) -> Unit = { np ->
        // While the source is paused our media session is paused too, so a volume key may have
        // raised the phone volume instead of the Cast volume. Mute again when the music resumes.
        if (np.playing && !sourceWasPlaying) reapply("source resumed")
        sourceWasPlaying = np.playing
    }

    /** STREAM_MUSIC changed (sticky system broadcast; also fires for our own set to 0). */
    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.getIntExtra(EXTRA_STREAM_TYPE, -1) != AudioManager.STREAM_MUSIC) return
            val value = intent.getIntExtra(EXTRA_STREAM_VALUE, -1)
            if (muted && value > 0) {
                reapply("phone volume raised to $value (was ${intent.getIntExtra(EXTRA_PREV_STREAM_VALUE, -1)})")
            }
        }
    }
    private var receiverRegistered = false

    fun start() {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        CastController.addVolumeListener(castListener)
        SourceSessionWatcher.addListener(sourceListener)
        sync()
    }

    fun release() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        CastController.removeVolumeListener(castListener)
        SourceSessionWatcher.removeListener(sourceListener)
        unmute("capture stopped")
        unwatchVolume()
    }

    /** Mute again if something (e.g. a volume key while the source was paused) raised it. */
    private fun reapply(reason: String) {
        if (!muted) return
        val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (now != 0) {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            Log.i(TAG, "phone media volume re-muted ($reason): $now -> ${state()}")
        }
    }

    private fun sync() {
        val wanted = AppSettings.mutePhoneWhileCasting(context) && CastController.isConnected
        if (wanted && !muted) mute() else if (!wanted && muted) {
            unmute(if (CastController.isConnected) "setting switched off" else "cast ended")
        }
    }

    private fun mute() {
        val before = state()
        val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        // A level left over from a crash is the real "before" volume; don't overwrite it with 0.
        if (savedVolume(prefs) < 0) prefs.edit(commit = true) { putInt(KEY_SAVED_VOLUME, current) }
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        muted = true
        watchVolume()
        Log.i(
            TAG,
            "phone media volume muted: before $before, after ${state()}, saved ${savedVolume(prefs)}; " +
                "remote volume session active=${BackgroundVolumeKeys.sessionActive}",
        )
    }

    private fun unmute(reason: String) {
        if (!muted) return
        muted = false
        unwatchVolume()
        restore(context, reason)
    }

    private fun watchVolume() {
        if (receiverRegistered) return
        ContextCompat.registerReceiver(
            context, volumeReceiver, IntentFilter(ACTION_VOLUME_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        receiverRegistered = true
    }

    private fun unwatchVolume() {
        if (!receiverRegistered) return
        context.unregisterReceiver(volumeReceiver)
        receiverRegistered = false
    }

    /** STREAM_MUSIC level/max and stream mute flag, for the logs. */
    private fun state(): String {
        val v = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val m = if (audio.isStreamMute(AudioManager.STREAM_MUSIC)) " (stream muted)" else ""
        return "$v/$max$m"
    }

    companion object {
        private const val TAG = "TinCan.Main"
        private const val KEY_SAVED_VOLUME = "muted_saved_music_volume"
        // AudioManager.VOLUME_CHANGED_ACTION and its extras: hidden in the SDK, but long-standing.
        private const val ACTION_VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
        private const val EXTRA_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
        private const val EXTRA_STREAM_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
        private const val EXTRA_PREV_STREAM_VALUE = "android.media.EXTRA_PREV_VOLUME_STREAM_VALUE"

        private fun savedVolume(prefs: SharedPreferences) = prefs.getInt(KEY_SAVED_VOLUME, -1)

        /** Process start: if a previous run died while muted, put the phone volume back. */
        fun restoreAfterCrash(context: Context) {
            if (savedVolume(AppSettings.prefs(context)) >= 0) restore(context, "left muted by a previous run")
        }

        private fun restore(context: Context, reason: String) {
            val prefs = AppSettings.prefs(context)
            val saved = savedVolume(prefs)
            if (saved < 0) return
            val audio = context.getSystemService(AudioManager::class.java)
            val now = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (now == 0) {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, saved, 0)
                Log.i(TAG, "phone media volume restored to $saved ($reason)")
            } else {
                Log.i(TAG, "phone media volume left at $now, user changed it ($reason; saved was $saved)")
            }
            prefs.edit(commit = true) { remove(KEY_SAVED_VOLUME) }
        }
    }
}
