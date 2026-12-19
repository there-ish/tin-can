package com.thereish.tincan

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.CastStatusCodes
import com.google.android.gms.cast.HlsSegmentFormat
import com.google.android.gms.cast.MediaError
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * App-wide Cast glue. Lists the Cast devices MediaRouter discovers ([devices]) and starts a session
 * on the chosen one ([castTo]) by selecting its route, which the Cast SDK turns into a CastSession;
 * [endSession] stops it. When a Cast session starts (or resumes) while capture is running, or when
 * capture starts while a session is connected, it loads the stream on the receiver: with Tin Can's
 * own receiver the plain http://<phone-ip>:8080/live.aac (LIVE audio/aac), which that receiver
 * keeps close to live itself; with Google's Default Media Receiver the live HLS playlist
 * /live.m3u8, which it plays a few seconds behind instead of ~20 s (falling back to /live.aac if
 * HLS fails). It also measures the receiver's delay ([delaySeconds]). Every step, including MediaRouter discovery (routes
 * added/removed/selected), is logged under the tag "TinCan.Cast":
 *
 *   adb logcat -s TinCan.Cast
 */
@SuppressLint("StaticFieldLeak") // holds only the application context / the CastContext singleton
object CastController {
    private const val TAG = "TinCan.Cast"

    private lateinit var appContext: Context
    private var castContext: CastContext? = null
    private var initStarted = false
    private var mediaCallbackClient: RemoteMediaClient? = null
    /** The session whose receiver volume we watch (status panel + logs). */
    private var volumeSession: CastSession? = null
    private var lastLoggedVolume = ""

    private var mediaRouter: MediaRouter? = null
    private var routeSelector: MediaRouteSelector? = null
    /** True between [startDiscovery] and [stopDiscovery], i.e. while the UI is visible. */
    private var discoveryWanted = false
    private var activeScan = false

    /** Idempotent. Call from the main thread with any context. */
    fun init(context: Context) {
        appContext = context.applicationContext
        if (castContext != null || initStarted) return
        initStarted = true
        log("init: receiver app id = ${BuildConfig.CAST_RECEIVER_APP_ID}")
        CastContext.getSharedInstance(appContext, Executors.newSingleThreadExecutor())
            .addOnSuccessListener { cc ->
                castContext = cc
                cc.sessionManager.addSessionManagerListener(sessionListener, CastSession::class.java)
                CaptureState.addListener { session -> if (session != null) loadIfReady("capture started") }
                log("CastContext ready")
                val selector = cc.mergedSelector
                if (selector != null) {
                    routeSelector = selector
                    mediaRouter = MediaRouter.getInstance(appContext)
                    logRoute("route selector: $selector")
                    applyDiscovery()
                    selectPendingIfFound()
                } else {
                    logError("CastContext has no route selector; device discovery unavailable")
                }
                cc.sessionManager.currentCastSession?.let {
                    if (it.isConnected) {
                        watchVolume(it)
                        ReceiverLink.attach(appContext, it)
                        loadIfReady("existing session")
                    }
                }
            }
            .addOnFailureListener { e ->
                initStarted = false
                logError("CastContext init failed (Google Play services missing/outdated?): ${e.message}", e)
            }
    }

    /** Ask MediaRouter to discover Cast devices. Call from Activity.onStart (main thread). */
    fun startDiscovery() {
        discoveryWanted = true
        applyDiscovery()
    }

    /** Stop asking for discovery. Call from Activity.onStop (main thread). */
    fun stopDiscovery() {
        discoveryWanted = false
        activeScan = false
        applyDiscovery()
    }

    /**
     * Kick an active scan, e.g. right after ACCESS_LOCAL_NETWORK is granted, so devices that were
     * blocked show up without restarting the app. Lasts until [stopDiscovery]. Main thread.
     */
    fun rescan() {
        logRoute("rescan requested (active scan)")
        activeScan = true
        applyDiscovery()
    }

    /** Cast devices MediaRouter can currently see (not the phone itself or Bluetooth). Main thread. */
    fun discoveredDeviceCount(): Int {
        val router = mediaRouter ?: return 0
        val selector = routeSelector ?: return 0
        return router.routes.count { isCastRoute(it, selector) }
    }

    /** A Cast device as the device picker shows it. */
    data class Device(val routeId: String, val name: String, val description: String?)

    /** Cast devices MediaRouter can see now, by name. Main thread. */
    fun devices(): List<Device> {
        val router = mediaRouter ?: return emptyList()
        val selector = routeSelector ?: return emptyList()
        return router.routes.filter { isCastRoute(it, selector) }
            .map { Device(it.id, it.name, it.description?.takeIf(String::isNotBlank)) }
            .sortedBy { it.name.lowercase() }
    }

    /** Called on the main thread when the device list changes. */
    fun addDevicesListener(l: () -> Unit) { devicesListeners.add(l) }
    fun removeDevicesListener(l: () -> Unit) { devicesListeners.remove(l) }
    private val devicesListeners = CopyOnWriteArraySet<() -> Unit>()
    private fun notifyDevices() = devicesListeners.forEach { it() }

    /** True if the connected session is on [device] (route id, or the same name). Main thread. */
    fun isConnectedTo(device: AppSettings.CastDevice): Boolean {
        if (!isConnected) return false
        val selected = mediaRouter?.selectedRoute
        return selected?.id == device.routeId || connectedDeviceName == device.name
    }

    /** elapsedRealtime of the last failed session start (0 = none), so Start and Cast can give up early. */
    @Volatile var lastStartFailedAtMs = 0L
        private set

    /** elapsedRealtime of the last LOAD the receiver accepted / finally refused (0 = none). */
    @Volatile var lastLoadOkAtMs = 0L
        private set
    @Volatile var lastLoadFailedAtMs = 0L
        private set

    /** The stream the receiver was last asked to play (for the status details). */
    @Volatile var streamMode: StreamMode? = null
        private set

    enum class StreamMode(val label: String) { HLS("HLS, 1 s segments"), PLAIN("plain AAC stream") }

    /** HLS failed on this receiver during this capture (keyed by its start time): use the plain stream. */
    private var hlsFailedForCapture = 0L

    /** Waiting for this device to show up in discovery before selecting it. */
    private var pendingCast: AppSettings.CastDevice? = null

    /**
     * Start a Cast session on [device] (switching from another device if needed). If discovery
     * hasn't found it yet, select it as soon as it appears; [cancelPendingCast] gives up. Main thread.
     */
    fun castTo(device: AppSettings.CastDevice) {
        if (isConnectedTo(device)) {
            log("already connected to ${device.name}")
            loadIfReady("already connected")
            return
        }
        val route = findRoute(device)
        if (route != null) {
            pendingCast = null
            log("connecting to ${device.name}")
            route.select()
        } else {
            pendingCast = device
            log("looking for ${device.name}...")
            rescan()
        }
    }

    fun cancelPendingCast() {
        if (pendingCast == null) return
        pendingCast = null
        applyDiscovery()
    }

    /** End the Cast session and stop the receiver app. Main thread. */
    fun endSession() {
        pendingCast = null
        val sm = castContext?.sessionManager ?: return
        if (sm.currentCastSession != null) {
            log("ending Cast session")
            sm.endCurrentSession(true)
        }
    }

    /**
     * Second attempt after a connection that hung or failed: drop whatever session is half-open,
     * look for the device afresh (active scan) and connect again. Main thread.
     */
    fun retryCast(device: AppSettings.CastDevice) {
        log("retrying ${device.name}")
        pendingCast = null
        val sm = castContext?.sessionManager
        val current = sm?.currentCastSession
        if (current != null && !isConnectedTo(device)) {
            log("ending the half-open session first")
            sm.endCurrentSession(true)
        }
        if (isConnectedTo(device)) {
            loadIfReady("retry")
            return
        }
        rescan()
        main.postDelayed({ castTo(device) }, RETRY_GAP_MS)
    }

    private val main = Handler(Looper.getMainLooper())

    private fun findRoute(device: AppSettings.CastDevice): MediaRouter.RouteInfo? {
        val router = mediaRouter ?: return null
        val selector = routeSelector ?: return null
        val routes = router.routes.filter { isCastRoute(it, selector) }
        return routes.firstOrNull { it.id == device.routeId } ?: routes.firstOrNull { it.name == device.name }
    }

    private fun selectPendingIfFound() {
        val device = pendingCast ?: return
        val route = findRoute(device) ?: return
        pendingCast = null
        log("found ${device.name}; connecting")
        route.select()
    }

    private fun isCastRoute(route: MediaRouter.RouteInfo, selector: MediaRouteSelector) =
        !route.isDefault && !route.isBluetooth && route.isEnabled && route.matchesSelector(selector)

    private fun applyDiscovery() {
        val router = mediaRouter ?: return
        val selector = routeSelector ?: return
        router.removeCallback(routeCallback)
        // A pending castTo keeps discovery going even with no Tin Can screen visible.
        if (discoveryWanted || pendingCast != null) {
            var flags = MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY
            if (activeScan) flags = flags or MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN
            router.addCallback(selector, routeCallback, flags)
            logRoute("discovery on (activeScan=$activeScan); ${discoveredDeviceCount()} device(s) known")
        } else {
            logRoute("discovery off")
        }
    }

    private val routeCallback = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) {
            logRoute("route ADDED: ${routeName(route)} (now ${discoveredDeviceCount()} device(s))")
            notifyDevices()
            selectPendingIfFound()
        }
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) {
            logRoute("route REMOVED: ${routeName(route)} (now ${discoveredDeviceCount()} device(s))")
            notifyDevices()
        }
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) {
            notifyDevices()
            selectPendingIfFound()
        }
        override fun onRouteSelected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) =
            logRoute("route SELECTED: ${routeName(route)} (reason=$reason)")
        override fun onRouteUnselected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) =
            logRoute("route UNSELECTED: ${routeName(route)} (reason=$reason)")
    }

    private fun routeName(route: MediaRouter.RouteInfo) = "\"${route.name}\" [${route.id}]"

    private val sessionListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarting(session: CastSession) = log("session starting on ${deviceName(session)}")
        override fun onSessionStarted(session: CastSession, sessionId: String) {
            log("session started on ${deviceName(session)} (id=$sessionId)")
            watchVolume(session)
            ReceiverLink.attach(appContext, session)
            loadIfReady("session started")
        }
        override fun onSessionStartFailed(session: CastSession, error: Int) {
            lastStartFailedAtMs = SystemClock.elapsedRealtime()
            logError("session start FAILED: ${statusName(error)}")
            notifyVolumeListeners() // lets a waiting Start and Cast notice
        }
        override fun onSessionEnding(session: CastSession) = log("session ending")
        override fun onSessionEnded(session: CastSession, error: Int) {
            log("session ended (${statusName(error)})")
            ReceiverLink.detach()
            detachMediaCallback()
            unwatchVolume()
            streamMode = null
            CaptureState.castStatus = "not connected"
        }
        override fun onSessionResuming(session: CastSession, sessionId: String) = log("session resuming")
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            log("session resumed on ${deviceName(session)} (wasSuspended=$wasSuspended)")
            watchVolume(session)
            ReceiverLink.attach(appContext, session)
            loadIfReady("session resumed")
        }
        override fun onSessionResumeFailed(session: CastSession, error: Int) =
            logError("session resume FAILED: ${statusName(error)}")
        override fun onSessionSuspended(session: CastSession, reason: Int) = log("session suspended (reason=$reason)")
    }

    private fun loadIfReady(trigger: String) {
        val castSession = castContext?.sessionManager?.currentCastSession
        if (castSession == null || !castSession.isConnected) {
            log("$trigger: no connected Cast session yet; tap the Cast button")
            return
        }
        val capture = CaptureState.session
        if (capture == null) {
            log("$trigger: Cast connected; start capture to send the stream")
            return
        }
        if (hlsFailedForCapture != 0L && hlsFailedForCapture != capture.startedAtMs) hlsFailedForCapture = 0L
        val mode = if (BuildConfig.CAST_RECEIVER_APP_ID == DEFAULT_MEDIA_RECEIVER && hlsFailedForCapture == 0L) {
            StreamMode.HLS
        } else {
            StreamMode.PLAIN
        }
        val plainUrl = NetUtils.streamUrl(appContext, capture.port)
        val url = if (mode == StreamMode.HLS) plainUrl?.replace("/live.aac", "/live.m3u8") else plainUrl
        if (url == null) {
            logError("$trigger: phone has no Wi-Fi IPv4 address; cannot build stream URL")
            return
        }
        val client = castSession.remoteMediaClient
        if (client == null) {
            logError("$trigger: remoteMediaClient is null (receiver doesn't support the media namespace?)")
            return
        }
        attachMediaCallback(client)

        // The current track, if we can see the source app (the Default Media Receiver shows this
        // as-is; Tin Can's receiver keeps it up to date through ReceiverLink).
        val np = SourceSessionWatcher.current
        val title = np.title?.takeIf { np.hasSession } ?: "Tin Can – ${capture.appLabel}"
        val metadata = MediaMetadata(MediaMetadata.MEDIA_TYPE_MUSIC_TRACK).apply {
            putString(MediaMetadata.KEY_TITLE, title)
            if (np.hasSession) {
                np.artist?.let { putString(MediaMetadata.KEY_ARTIST, it) }
                np.album?.let { putString(MediaMetadata.KEY_ALBUM_TITLE, it) }
                ReceiverLink.artUrl(appContext, np)?.let { addImage(WebImage(Uri.parse(it))) }
            }
        }
        val contentType = if (mode == StreamMode.HLS) "application/x-mpegurl" else "audio/aac"
        val mediaInfo = MediaInfo.Builder(url)
            .setContentUrl(url)
            .setContentType(contentType)
            .setStreamType(MediaInfo.STREAM_TYPE_LIVE)
            .setMetadata(metadata)
            .setCustomData(JSONObject().put("appLabel", capture.appLabel))
            .apply { if (mode == StreamMode.HLS) setHlsSegmentFormat(HlsSegmentFormat.AAC) }
            .build()
        val request = MediaLoadRequestData.Builder()
            .setMediaInfo(mediaInfo)
            .setAutoplay(true)
            .build()

        log("LOAD ($trigger) -> ${deviceName(castSession)}: url=$url type=$contentType LIVE title=\"$title\"")
        streamMode = mode
        loadedAtMs = SystemClock.elapsedRealtime()
        delay.reset()
        client.load(request).setResultCallback { result ->
            val status = result.status
            if (status.isSuccess) {
                log("LOAD OK: ${statusName(status.statusCode)}")
                lastLoadOkAtMs = SystemClock.elapsedRealtime()
                ReceiverLink.sync(force = true)
                startDelayMonitor()
            } else {
                logError(
                    "LOAD FAILED: ${statusName(status.statusCode)} " +
                        "message=${status.statusMessage} customData=${result.customData}",
                )
                if (!fallBackFromHls("LOAD failed")) {
                    lastLoadFailedAtMs = SystemClock.elapsedRealtime()
                    notifyVolumeListeners() // lets a waiting Start and Cast notice
                }
            }
        }
    }

    /**
     * If the receiver was given HLS and it failed, load the plain stream instead (once per capture).
     * Returns true if it did.
     */
    private fun fallBackFromHls(why: String): Boolean {
        val capture = CaptureState.session ?: return false
        if (streamMode != StreamMode.HLS) return false
        logError("HLS didn't work on this receiver ($why); falling back to the plain stream")
        hlsFailedForCapture = capture.startedAtMs
        main.post { loadIfReady("HLS fallback") }
        return true
    }

    // ---- receiver delay ----

    /** elapsedRealtime of the last LOAD sent. */
    private var loadedAtMs = 0L

    /** How far behind the phone the receiver plays, measured from its reported position. */
    private val delay = DelayTracker()

    /** The receiver's delay in seconds (smoothed), or null if not measured yet. */
    val delaySeconds: Double? get() = delay.smoothed

    private val delayTick = object : Runnable {
        override fun run() {
            val client = mediaCallbackClient ?: return
            measureDelay(client)
            main.postDelayed(this, DELAY_SAMPLE_MS)
        }
    }

    private fun startDelayMonitor() {
        main.removeCallbacks(delayTick)
        main.postDelayed(delayTick, DELAY_SAMPLE_MS)
    }

    /**
     * Delay = the newest audio the phone has put into the receiver's stream minus the receiver's
     * position in that stream. HLS: segments carry ID3 timestamps from the segmenter's start, so
     * the position is in the same media time as [HlsSegmenter.producedSeconds]. Plain stream:
     * the position counts from the client's first byte, and [ClientStream.framesInStream] counts
     * what has gone into that client's stream (the newest client is the receiver's).
     */
    private fun measureDelay(client: RemoteMediaClient) {
        val status = client.mediaStatus ?: return
        if (status.playerState != MediaStatus.PLAYER_STATE_PLAYING) return
        val server = CaptureState.server ?: return
        val position = client.approximateStreamPosition / 1000.0
        val edge = when (streamMode) {
            StreamMode.HLS -> server.hls.producedSeconds
            StreamMode.PLAIN -> server.clientsSnapshot().maxByOrNull { it.id }
                ?.framesInStream?.get()?.times(FRAME_SECONDS) ?: return
            null -> return
        }
        val range = status.liveSeekableRange
        val sample = delay.add(edge - position)
        val now = SystemClock.elapsedRealtime()
        if (now - lastDelayLogMs >= DELAY_LOG_MS) {
            lastDelayLogMs = now
            log(String.format(java.util.Locale.US,
                "delay %.1f s (smoothed %.1f s) [%s] edge=%.2f position=%.2f seekable=%s..%s since LOAD %d s",
                sample, delay.smoothed ?: sample, streamMode?.label, edge, position,
                range?.startTime?.let { it / 1000.0 }, range?.endTime?.let { it / 1000.0 },
                (now - loadedAtMs) / 1000))
        }
    }

    private var lastDelayLogMs = 0L

    private val mediaCallback = object : RemoteMediaClient.Callback() {
        private var last = ""
        override fun onStatusUpdated() {
            val s = mediaCallbackClient?.mediaStatus ?: return
            val line = "player=${playerState(s.playerState)} idleReason=${idleReason(s.idleReason)}"
            if (line != last) {
                last = line
                if (s.playerState == MediaStatus.PLAYER_STATE_IDLE && s.idleReason == MediaStatus.IDLE_REASON_ERROR) {
                    logError("receiver: $line")
                    if (!fallBackFromHls("receiver error")) {
                        lastLoadFailedAtMs = SystemClock.elapsedRealtime()
                        notifyVolumeListeners()
                    }
                } else {
                    log("receiver: $line")
                }
            }
        }

        override fun onMediaError(error: MediaError) {
            logError(
                "receiver MEDIA ERROR: type=${error.type} reason=${error.reason} " +
                    "detailedErrorCode=${error.detailedErrorCode}",
            )
        }
    }

    private fun attachMediaCallback(client: RemoteMediaClient) {
        if (mediaCallbackClient === client) return
        detachMediaCallback()
        client.registerCallback(mediaCallback)
        mediaCallbackClient = client
    }

    private fun detachMediaCallback() {
        mediaCallbackClient?.unregisterCallback(mediaCallback)
        mediaCallbackClient = null
        main.removeCallbacks(delayTick)
        delay.reset()
    }

    // ---- receiver volume ----

    private val castListener = object : Cast.Listener() {
        override fun onVolumeChanged() {
            volumeSession?.let { readVolume(it, "receiver") }
        }
    }

    private fun watchVolume(session: CastSession) {
        if (volumeSession !== session) {
            unwatchVolume()
            session.addCastListener(castListener)
            volumeSession = session
        }
        readVolume(session, "session")
    }

    private fun unwatchVolume() {
        volumeSession?.removeCastListener(castListener)
        volumeSession = null
        lastLoggedVolume = ""
        CaptureState.castVolume = null
        CaptureState.castMuted = false
        notifyVolumeListeners()
    }

    private fun readVolume(session: CastSession, source: String) {
        val (volume, muted) = try {
            session.volume to session.isMute
        } catch (e: IllegalStateException) {
            return // not connected yet
        }
        CaptureState.castVolume = volume
        CaptureState.castMuted = muted
        val line = "${(volume * 100).roundToInt()}%" + if (muted) " (muted)" else ""
        if (line != lastLoggedVolume) {
            lastLoggedVolume = line
            Log.i(TAG, "volume: $line [$source]")
        }
        notifyVolumeListeners()
    }

    /** True while a Cast session is connected. Main thread. */
    val isConnected: Boolean
        get() = volumeSession?.isConnected == true

    /** Friendly name of the connected Cast device, or null. Main thread. */
    val connectedDeviceName: String?
        get() = volumeSession?.takeIf { it.isConnected }?.let(::deviceName)

    /** Called on the main thread when a session connects/ends or the receiver volume changes. */
    fun addVolumeListener(l: () -> Unit) { volumeListeners.add(l) }
    fun removeVolumeListener(l: () -> Unit) { volumeListeners.remove(l) }

    private val volumeListeners = CopyOnWriteArraySet<() -> Unit>()
    private fun notifyVolumeListeners() = volumeListeners.forEach { it() }

    /** Last volume we asked for; quick key presses step from this, not from a stale receiver echo. */
    private var targetVolume = 0.0
    private var targetAtMs = 0L

    /** Step the receiver volume by [steps] × 5%, snapped to the 5% grid. Main thread. */
    fun adjustVolume(steps: Int, source: String) {
        val base = if (SystemClock.elapsedRealtime() - targetAtMs < 1_000) targetVolume
        else CaptureState.castVolume ?: return
        setVolume((base * VOLUME_STEPS).roundToInt().plus(steps) / VOLUME_STEPS.toDouble(), source)
    }

    /** Set the receiver volume (0..1). Main thread. */
    fun setVolume(volume: Double, source: String) {
        val session = volumeSession?.takeIf { it.isConnected } ?: return
        val v = volume.coerceIn(0.0, 1.0)
        targetVolume = v
        targetAtMs = SystemClock.elapsedRealtime()
        Log.i(TAG, "set volume -> ${(v * 100).roundToInt()}% [$source]")
        try {
            session.volume = v
        } catch (e: Exception) {
            logError("setVolume failed: ${e.message}", e)
            readVolume(session, "after failed set")
            return
        }
        // Show the new value straight away; the receiver's onVolumeChanged confirms it.
        CaptureState.castVolume = v
        notifyVolumeListeners()
    }

    /** 20 steps of 5%. */
    const val VOLUME_STEPS = 20

    const val DEFAULT_MEDIA_RECEIVER = "CC1AD845"
    private const val FRAME_SECONDS = 1024.0 / 48_000
    private const val DELAY_SAMPLE_MS = 2_000L
    private const val DELAY_LOG_MS = 10_000L
    private const val RETRY_GAP_MS = 600L

    private fun deviceName(s: CastSession): String = s.castDevice?.friendlyName ?: "?"

    private fun statusName(code: Int): String = "${CastStatusCodes.getStatusCodeString(code)} ($code)"

    private fun playerState(state: Int) = when (state) {
        MediaStatus.PLAYER_STATE_IDLE -> "IDLE"
        MediaStatus.PLAYER_STATE_PLAYING -> "PLAYING"
        MediaStatus.PLAYER_STATE_PAUSED -> "PAUSED"
        MediaStatus.PLAYER_STATE_BUFFERING -> "BUFFERING"
        MediaStatus.PLAYER_STATE_LOADING -> "LOADING"
        else -> "UNKNOWN($state)"
    }

    private fun idleReason(reason: Int) = when (reason) {
        MediaStatus.IDLE_REASON_NONE -> "NONE"
        MediaStatus.IDLE_REASON_FINISHED -> "FINISHED"
        MediaStatus.IDLE_REASON_CANCELED -> "CANCELED"
        MediaStatus.IDLE_REASON_INTERRUPTED -> "INTERRUPTED"
        MediaStatus.IDLE_REASON_ERROR -> "ERROR"
        else -> "UNKNOWN($reason)"
    }

    private fun log(msg: String) {
        Log.i(TAG, msg)
        CaptureState.castStatus = msg
    }

    /** Discovery chatter goes to logcat only, so it doesn't overwrite the Cast status line. */
    private fun logRoute(msg: String) {
        Log.i(TAG, msg)
    }

    private fun logError(msg: String, e: Throwable? = null) {
        Log.e(TAG, msg, e)
        CaptureState.castStatus = "ERROR: $msg"
    }
}
