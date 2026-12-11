package com.mattgeorge.tincan

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Follows the media session of the selected source app (e.g. Jango): its track, album art and
 * play state, and gives access to its transport controls. Needs notification access
 * ([TinCanNotificationListener]); without it everything here stays empty.
 *
 * The source's session can come and go (app closed, player recreated): we listen for changes to
 * the active session list and re-pick the controller each time.
 *
 * Main thread only, except [current], which is safe to read from any thread. Logs under TinCan.Source.
 */
@SuppressLint("StaticFieldLeak") // application context only
object SourceSessionWatcher {
    private const val TAG = "TinCan.Source"

    /** What the source app is doing. Immutable; a new one is published on every change. */
    data class NowPlaying(
        /** The package we follow, or null when no app is selected. */
        val packageName: String? = null,
        /** The source app has an active media session we can see. */
        val hasSession: Boolean = false,
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val playing: Boolean = false,
        val art: AlbumArt? = null,
    )

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val artExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "TinCan-art") }
    private val listeners = CopyOnWriteArraySet<(NowPlaying) -> Unit>()

    private var msm: MediaSessionManager? = null
    private var registered = false
    private var target: String? = null
    private var controller: MediaController? = null

    private var artFingerprint: Long? = null
    private var art: AlbumArt? = null
    private var artSeq = 0

    @Volatile var current = NowPlaying()
        private set

    /** Notification access is granted (as of the last [refresh]). */
    var hasAccess = false
        private set

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        msm = app.getSystemService(MediaSessionManager::class.java)
        refresh()
    }

    /** Listener is called on the main thread with every change. */
    fun addListener(l: (NowPlaying) -> Unit) { listeners.add(l) }
    fun removeListener(l: (NowPlaying) -> Unit) { listeners.remove(l) }

    /** Follow [packageName]'s session (null: follow nothing). */
    fun follow(packageName: String?) {
        if (packageName == target) return
        Log.i(TAG, "following $packageName")
        target = packageName
        artFingerprint = null
        art = null
        rescan()
    }

    /** Re-check notification access and the active sessions (e.g. back from the settings screen). */
    fun refresh() {
        if (!::app.isInitialized) return
        hasAccess = TinCanNotificationListener.isGranted(app)
        val m = msm ?: return
        if (hasAccess && !registered) {
            try {
                m.addOnActiveSessionsChangedListener(sessionsListener, TinCanNotificationListener.component(app), main)
                registered = true
                Log.i(TAG, "watching active media sessions")
            } catch (e: SecurityException) {
                Log.w(TAG, "can't watch media sessions yet: ${e.message}")
            }
        } else if (!hasAccess && registered) {
            m.removeOnActiveSessionsChangedListener(sessionsListener)
            registered = false
            Log.i(TAG, "notification access lost")
        }
        rescan()
    }

    /**
     * Packages with an active media session right now, playing ones first (the app picker's
     * "Playing now"). Empty without notification access. Main thread.
     */
    fun activePackages(): List<String> {
        val m = msm ?: return emptyList()
        if (!hasAccess) return emptyList()
        val sessions = try {
            m.getActiveSessions(TinCanNotificationListener.component(app))
        } catch (e: SecurityException) {
            return emptyList()
        }
        return sessions
            .sortedByDescending { isPlaying(it.playbackState) } // stable: keeps the system's order otherwise
            .map { it.packageName }
            .filter { it != app.packageName }
            .distinct()
    }

    /** The package is playing right now (as far as its media session says). Main thread. */
    fun isPackagePlaying(packageName: String): Boolean {
        val m = msm ?: return false
        if (!hasAccess) return false
        return try {
            m.getActiveSessions(TinCanNotificationListener.component(app))
                .any { it.packageName == packageName && isPlaying(it.playbackState) }
        } catch (e: SecurityException) {
            false
        }
    }

    // ---- transport controls (no-ops when the source has no session) ----

    fun play() = transport("play") { it.play() }
    fun pause() = transport("pause") { it.pause() }
    fun next() = transport("next") { it.skipToNext() }
    fun previous() = transport("previous") { it.skipToPrevious() }
    fun togglePlayPause() = if (current.playing) pause() else play()

    private fun transport(name: String, action: (MediaController.TransportControls) -> Unit) {
        val c = controller
        if (c == null) {
            Log.w(TAG, "$name: no source session to control")
            return
        }
        Log.i(TAG, "$name -> ${c.packageName}")
        action(c.transportControls)
    }

    // ---- session tracking ----

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        pick(list.orEmpty())
    }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onSessionDestroyed() {
            Log.i(TAG, "source session destroyed")
            rescan()
        }
    }

    private fun rescan() {
        val m = msm
        val sessions = if (hasAccess && m != null) {
            try {
                m.getActiveSessions(TinCanNotificationListener.component(app))
            } catch (e: SecurityException) {
                Log.w(TAG, "getActiveSessions refused: ${e.message}")
                emptyList()
            }
        } else {
            emptyList()
        }
        pick(sessions)
    }

    /** Choose the target app's session (its playing one if it has several). */
    private fun pick(sessions: List<MediaController>) {
        val pkg = target
        val candidates = if (pkg == null) emptyList() else sessions.filter { it.packageName == pkg }
        val match = candidates.firstOrNull { isPlaying(it.playbackState) } ?: candidates.firstOrNull()
        if (match?.sessionToken != controller?.sessionToken) {
            controller?.unregisterCallback(controllerCallback)
            controller = match
            match?.registerCallback(controllerCallback, main)
            Log.i(TAG, if (match != null) "source session FOUND for ${match.packageName}" else "no source session for $pkg")
        }
        publish()
    }

    private fun publish() {
        val c = controller
        val md = c?.metadata
        updateArt(md)
        val next = NowPlaying(
            packageName = target,
            hasSession = c != null,
            title = md?.text(MediaMetadata.METADATA_KEY_TITLE) ?: md?.text(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
            artist = md?.text(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md?.text(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: md?.text(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE),
            album = md?.text(MediaMetadata.METADATA_KEY_ALBUM),
            playing = isPlaying(c?.playbackState),
            art = art,
        )
        if (next == current) return
        val old = current
        current = next
        if (old.title != next.title || old.artist != next.artist || old.playing != next.playing) {
            Log.i(TAG, "now playing: \"${next.title}\" by ${next.artist} [${if (next.playing) "PLAYING" else "PAUSED"}]")
        }
        listeners.forEach { it(next) }
    }

    /** Re-encode the art only when the picture really changed; publish again when it's ready. */
    private fun updateArt(md: MediaMetadata?) {
        val bitmap = md?.bitmap()
        if (bitmap == null) {
            if (md != null && md.text(MediaMetadata.METADATA_KEY_TITLE) != current.title) {
                // New track without art: don't keep showing the previous track's picture.
                artFingerprint = null
                art = null
                artSeq++
            }
            return
        }
        val fp = try {
            AlbumArt.fingerprint(bitmap)
        } catch (e: Exception) {
            Log.w(TAG, "can't read album art: ${e.message}")
            return
        }
        if (fp == artFingerprint) return
        artFingerprint = fp
        val seq = ++artSeq
        artExecutor.execute {
            val result = try {
                AlbumArt.from(bitmap)
            } catch (e: Exception) {
                Log.w(TAG, "album art encode failed: ${e.message}")
                null
            }
            main.post {
                if (seq != artSeq) return@post // a newer picture arrived meanwhile
                art = result
                result?.let {
                    Log.i(TAG, "album art ${it.bitmap.width}x${it.bitmap.height}: jpeg ${it.jpeg.size} B, " +
                        "data URL ${it.dataUrl?.length ?: "too big"} chars, v=${it.hash}")
                }
                publish()
            }
        }
    }

    private fun MediaMetadata.text(key: String): String? =
        getText(key)?.toString()?.takeIf { it.isNotBlank() }

    private fun MediaMetadata.bitmap(): Bitmap? =
        getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?: getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)

    /** Buffering, skipping etc. count as playing so a track change doesn't pause the receiver. */
    private fun isPlaying(state: PlaybackState?): Boolean = when (state?.state) {
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_FAST_FORWARDING,
        PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_SKIPPING_TO_NEXT,
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> true
        else -> false
    }
}
