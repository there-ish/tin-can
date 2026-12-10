package com.mattgeorge.tincan

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.media.VolumeProviderCompat
import kotlin.math.roundToInt

/**
 * "Background volume keys" (on by default, switch in Settings). While it's on and a Cast session
 * is connected, runs a REMOTE MediaSessionCompat whose VolumeProviderCompat drives the Cast
 * device, so the system sends the hardware volume keys here even with Tin Can in the background
 * or the screen locked.
 *
 * The session MIRRORS the source app (via [SourceSessionWatcher]): same title, artist, album art
 * and play state, so the lock screen and a Bluetooth headset show the real track. Its transport
 * callbacks (play, pause, next, previous, incl. headset buttons) are forwarded to the source app.
 *
 * Android sends volume keys to the most recent session that "started playing", and the source app
 * takes that spot whenever it starts playing or changes track. So whenever the source's state or
 * metadata changes while it plays, we re-assert straight away (PAUSED -> PLAYING moves us back to
 * the top). We also re-assert when captured audio resumes after silence.
 *
 * Without notification access we can't see the source, so we fall back to the stage 3 behaviour:
 * a generic "Tin Can" session that always says PLAYING and re-asserts every [LEGACY_REASSERT_MS].
 *
 * Created/released by CaptureService; main thread only. Logs under TinCan.Cast.
 */
class BackgroundVolumeKeys(private val context: Context) {

    private val prefs = AppSettings.prefs(context)
    private val main = Handler(Looper.getMainLooper())
    private var session: MediaSessionCompat? = null
    private var provider: VolumeProviderCompat? = null
    private var lastAssertMs = 0L
    private var audioWas = false

    /** What the session currently shows, to only push real changes. */
    private var shownMetadata: List<Any?>? = null
    private var shownPlaying: Boolean? = null
    private var reassertPending = false

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AppSettings.KEY_BACKGROUND_VOLUME_KEYS) sync()
    }
    private val volumeListener: () -> Unit = { sync() }
    private val sourceListener: (SourceSessionWatcher.NowPlaying) -> Unit = { mirror(it, "source changed") }

    private val ticker = object : Runnable {
        override fun run() {
            val np = SourceSessionWatcher.current
            val audio = CaptureState.audioDetected
            val since = SystemClock.elapsedRealtime() - lastAssertMs
            when {
                audio && !audioWas && (np.playing || !np.hasSession) -> reassert("source audio resumed")
                !np.hasSession && since >= LEGACY_REASSERT_MS -> reassert("periodic (no source session)")
                np.hasSession && np.playing && FALLBACK_REASSERT_MS > 0 && since >= FALLBACK_REASSERT_MS ->
                    reassert("fallback timer")
            }
            audioWas = audio
            main.postDelayed(this, 1_000)
        }
    }

    private val transport = object : MediaSessionCompat.Callback() {
        override fun onPlay() = forward("play") { SourceSessionWatcher.play() }
        override fun onPause() = forward("pause") { SourceSessionWatcher.pause() }
        override fun onStop() = forward("stop") { SourceSessionWatcher.pause() }
        override fun onSkipToNext() = forward("next") { SourceSessionWatcher.next() }
        override fun onSkipToPrevious() = forward("previous") { SourceSessionWatcher.previous() }
    }

    private fun forward(name: String, action: () -> Unit) {
        Log.i(TAG, "media session: $name -> source app")
        action()
    }

    fun start() {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        CastController.addVolumeListener(volumeListener)
        SourceSessionWatcher.addListener(sourceListener)
        sync()
    }

    fun release() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        CastController.removeVolumeListener(volumeListener)
        SourceSessionWatcher.removeListener(sourceListener)
        deactivate("capture stopped")
    }

    private fun sync() {
        val wanted = AppSettings.backgroundVolumeKeys(context) && CastController.isConnected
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
                if (direction == 1 || direction == -1) {
                    CastController.adjustVolume(direction, "media session")
                    VolumeToast.onKeyVolumeChange(context) // key press only: not onSetVolumeTo
                }
            }

            override fun onSetVolumeTo(volume: Int) {
                CastController.setVolume(volume / CastController.VOLUME_STEPS.toDouble(), "media session")
            }
        }
        session = MediaSessionCompat(context, "TinCanCastVolume").apply {
            setCallback(transport, main)
            setPlaybackToRemote(p)
            isActive = true
        }
        provider = p
        sessionActive = true
        shownMetadata = null
        shownPlaying = null
        audioWas = CaptureState.audioDetected
        mirror(SourceSessionWatcher.current, "activated")
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, 1_000)
        Log.i(TAG, "background volume keys: remote session ACTIVE (volume ${currentSteps()}/${CastController.VOLUME_STEPS})")
    }

    /** Copy the source's metadata and play state; re-assert if it's playing. */
    private fun mirror(np: SourceSessionWatcher.NowPlaying, reason: String) {
        val s = session ?: return
        val label = CaptureState.session?.appLabel
        val metadataKey = listOf(np.title, np.artist, np.album, np.art, if (np.hasSession) null else label)
        if (metadataKey != shownMetadata) {
            shownMetadata = metadataKey
            s.setMetadata(metadata(np, label))
        }
        val playing = np.playing || !np.hasSession // no source info: always "playing" (stage 3 behaviour)
        if (!playing) {
            if (shownPlaying != false) {
                s.setPlaybackState(state(PlaybackStateCompat.STATE_PAUSED, np.hasSession))
                shownPlaying = false
                Log.d(TAG, "background volume keys: mirrored PAUSED")
            }
            return
        }
        // Any change while playing may have handed the volume keys back to the source: take them
        // back on the next main-loop turn (coalesces bursts, e.g. metadata then art).
        if (!reassertPending) {
            reassertPending = true
            main.post {
                reassertPending = false
                reassert(reason)
            }
        }
    }

    private fun reassert(reason: String) {
        val s = session ?: return
        val hasSource = SourceSessionWatcher.current.hasSession
        if (hasSource && !SourceSessionWatcher.current.playing) return
        s.setPlaybackState(state(PlaybackStateCompat.STATE_PAUSED, hasSource))
        s.setPlaybackState(state(PlaybackStateCompat.STATE_PLAYING, hasSource))
        shownPlaying = true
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
        sessionActive = false
        VolumeToast.cancel()
        Log.i(TAG, "background volume keys: remote session released ($reason)")
    }

    private fun currentSteps(): Int =
        ((CaptureState.castVolume ?: 0.0) * CastController.VOLUME_STEPS).roundToInt()
            .coerceIn(0, CastController.VOLUME_STEPS)

    private fun metadata(np: SourceSessionWatcher.NowPlaying, label: String?): MediaMetadataCompat {
        val b = MediaMetadataCompat.Builder()
        if (np.hasSession && np.title != null) {
            b.putString(MediaMetadataCompat.METADATA_KEY_TITLE, np.title)
            b.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, np.title)
            np.artist?.let {
                b.putString(MediaMetadataCompat.METADATA_KEY_ARTIST, it)
                b.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, it)
            }
            np.album?.let { b.putString(MediaMetadataCompat.METADATA_KEY_ALBUM, it) }
            np.art?.let { b.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, it.bitmap) }
        } else {
            val title = if (label != null) "Tin Can – $label" else "Tin Can"
            b.putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            b.putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
        }
        return b.build()
    }

    private fun state(s: Int, withTransport: Boolean) = PlaybackStateCompat.Builder()
        .setState(s, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1f)
        .setActions(if (withTransport) TRANSPORT_ACTIONS else 0L)
        .build()

    companion object {
        private const val TAG = "TinCan.Cast"
        /** True while the remote session owns the volume keys (logged by PhoneMuter). Main thread. */
        var sessionActive = false
            private set
        /** Without notification access we can't see the source's changes: retake on a timer. */
        private const val LEGACY_REASSERT_MS = 10_000L
        /**
         * Safety net while following the source. Off (0): re-asserting on every source change
         * should be enough. Set to 30_000 if testing shows the source keeps winning the keys.
         */
        private const val FALLBACK_REASSERT_MS = 0L
        private const val TRANSPORT_ACTIONS =
            PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
    }
}
