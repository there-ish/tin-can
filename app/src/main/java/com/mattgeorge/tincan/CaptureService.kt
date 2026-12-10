package com.mattgeorge.tincan

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * Foreground service (type mediaProjection) that owns the whole pipeline:
 * MediaProjection -> AudioRecord (playback capture of one uid) -> AacEncoder -> StreamServer.
 *
 * Android 14+ rule followed here: startForeground(..., MEDIA_PROJECTION) is called BEFORE
 * getMediaProjection(). The consent result Intent is a single-use token: it is consumed once
 * per start and never stored, so every start asks the user again.
 */
class CaptureService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var server: StreamServer? = null
    private var captureThread: Thread? = null
    @Volatile private var running = false
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var volumeKeys: BackgroundVolumeKeys? = null
    private var phoneMuter: PhoneMuter? = null
    private var notificationLabel = ""

    /** Cast connect/disconnect/volume: refresh the notification (debounced; Android rate-limits updates). */
    private val castVolumeListener: () -> Unit = {
        main.removeCallbacks(notificationRefresh)
        main.postDelayed(notificationRefresh, 300)
    }
    private val notificationRefresh = Runnable { if (running) updateNotification(notificationLabel) }
    /** Track changes: the notification shows the current track as text. */
    private var shownTrack: String? = null
    private val sourceListener: (SourceSessionWatcher.NowPlaying) -> Unit = {
        if (trackText(it) != shownTrack) castVolumeListener()
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "MediaProjection stopped (revoked by user/system)")
            main.post { stopCapture("projection stopped") }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> stopCapture("stop requested")
            ACTION_VOLUME_UP, ACTION_VOLUME_DOWN -> {
                CastController.adjustVolume(if (intent.action == ACTION_VOLUME_UP) 1 else -1, "notification")
                if (!running) stopSelf()
            }
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun handleStart(intent: Intent) {
        if (running) stopCapture("restarting", stopService = false)

        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val consent = IntentCompat.getParcelableExtra(intent, EXTRA_RESULT_DATA, Intent::class.java)
        val uid = intent.getIntExtra(EXTRA_UID, -1)
        val pkg = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
        val label = intent.getStringExtra(EXTRA_LABEL) ?: pkg

        // 1) Foreground FIRST (mandatory on Android 14+ before getMediaProjection()).
        try {
            ServiceCompat.startForeground(
                this, NOTIFICATION_ID, buildNotification(label),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION,
            )
        } catch (e: Exception) {
            fail("startForeground failed: ${e.message}", e)
            return
        }

        if (consent == null || uid < 0) {
            fail("missing consent token or app uid")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            fail("RECORD_AUDIO not granted")
            return
        }

        // 2) Exchange the single-use consent token for a MediaProjection.
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = try {
            mpm.getMediaProjection(resultCode, consent)
        } catch (e: Exception) {
            fail("getMediaProjection failed: ${e.message}", e)
            return
        }
        if (proj == null) {
            fail("getMediaProjection returned null (consent denied or token reused)")
            return
        }
        proj.registerCallback(projectionCallback, main)
        projection = proj

        // 3) AudioRecord limited to the chosen app.
        val record = try {
            buildAudioRecord(proj, uid)
        } catch (e: Exception) {
            fail("AudioRecord setup failed: ${e.message}", e)
            return
        }

        // 4) HTTP server, then encoder + capture thread.
        val srv = StreamServer(PORT, ::statusJson) { SourceSessionWatcher.current.art?.jpeg }
        try {
            srv.start(fi.iki.elonen.NanoHTTPD.SOCKET_READ_TIMEOUT, true)
        } catch (e: Exception) {
            record.release()
            fail("HTTP server failed on port $PORT: ${e.message}", e)
            return
        }
        server = srv
        CaptureState.server = srv

        val encoder = try {
            AacEncoder(SAMPLE_RATE, CHANNELS, BIT_RATE) { frame ->
                CaptureState.aacFrames.incrementAndGet()
                srv.broadcast(frame)
            }
        } catch (e: Exception) {
            record.release()
            fail("AAC encoder failed: ${e.message}", e)
            return
        }

        acquireLocks()
        running = true
        captureThread = Thread({ captureLoop(record, encoder) }, "TinCan-capture").also { it.start() }

        SourceSessionWatcher.follow(pkg)
        CaptureState.setSession(CaptureState.Session(label, pkg, uid, PORT))
        notificationLabel = label
        CastController.addVolumeListener(castVolumeListener)
        SourceSessionWatcher.addListener(sourceListener)
        volumeKeys = BackgroundVolumeKeys(this).also { it.start() }
        phoneMuter = PhoneMuter(this).also { it.start() }
        updateNotification(label)
        Log.i(TAG, "capturing $label ($pkg, uid=$uid) -> ${NetUtils.streamUrl(this, PORT)}")
    }

    @SuppressLint("MissingPermission") // checked in handleStart
    private fun buildAudioRecord(proj: MediaProjection, uid: Int): AudioRecord {
        val config = AudioPlaybackCaptureConfiguration.Builder(proj)
            .addMatchingUid(uid)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT,
        )
        val record = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuf * 4, BLOCK_BYTES * 8))
            .setAudioPlaybackCaptureConfig(config)
            .build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            error("AudioRecord not initialized")
        }
        return record
    }

    /**
     * Reads PCM without blocking. Whenever the captured app delivers nothing and we fall more
     * than [SILENCE_GAP_FRAMES] behind the wall clock, we encode a block of silence instead,
     * so listeners (the Chromecast) keep receiving a continuous stream while the app is paused.
     */
    private fun captureLoop(record: AudioRecord, encoder: AacEncoder) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = ByteArray(BLOCK_BYTES)
        val silence = ByteArray(BLOCK_BYTES)
        try {
            record.startRecording()
            var startNs = System.nanoTime()
            var framesFed = 0L
            while (running) {
                val n = record.read(buf, 0, buf.size, AudioRecord.READ_NON_BLOCKING)
                val wallFrames = (System.nanoTime() - startNs) * SAMPLE_RATE / 1_000_000_000L
                when {
                    n > 0 -> {
                        val usable = n - n % BYTES_PER_FRAME
                        encoder.encode(buf, 0, usable)
                        framesFed += usable / BYTES_PER_FRAME
                        updateLevel(buf, usable)
                        // Audio arrived in a burst far ahead of the clock: re-anchor the clock.
                        if (framesFed - wallFrames > SAMPLE_RATE * 2) {
                            startNs = System.nanoTime() - framesFed * 1_000_000_000L / SAMPLE_RATE
                        }
                    }
                    n == 0 -> {
                        if (wallFrames - framesFed > SILENCE_GAP_FRAMES) {
                            encoder.encode(silence, 0, silence.size)
                            framesFed += BLOCK_FRAMES
                            CaptureState.silenceBlocksInjected.incrementAndGet()
                            CaptureState.peak = 0f
                        } else {
                            Thread.sleep(5)
                        }
                    }
                    else -> {
                        CaptureState.lastError = "AudioRecord.read error $n"
                        Log.e(TAG, "AudioRecord.read returned $n")
                        break
                    }
                }
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            Log.e(TAG, "capture loop crashed", e)
            CaptureState.lastError = "capture loop: ${e.message}"
        } finally {
            try { record.stop() } catch (_: Exception) {}
            record.release()
            encoder.release()
            Log.i(TAG, "capture loop ended")
            if (running) main.post { stopCapture("capture loop ended") }
        }
    }

    private fun updateLevel(pcm: ByteArray, length: Int) {
        var peak = 0
        var i = 0
        while (i + 1 < length) {
            val s = (pcm[i].toInt() and 0xFF) or (pcm[i + 1].toInt() shl 8) // little-endian
            val a = if (s < 0) -s else s
            if (a > peak) peak = a
            i += 2
        }
        val p = peak / 32768f
        CaptureState.peak = p
        if (p >= CaptureState.AUDIBLE_THRESHOLD) CaptureState.lastAudibleAtMs = System.currentTimeMillis()
    }

    private fun stopCapture(reason: String, stopService: Boolean = true) {
        val wasRunning = running || projection != null || server != null
        running = false
        captureThread?.let {
            it.interrupt()
            it.join(2_000)
        }
        captureThread = null
        server?.stop()
        server = null
        CaptureState.server = null
        projection?.let {
            it.unregisterCallback(projectionCallback)
            it.stop()
        }
        projection = null
        CastController.removeVolumeListener(castVolumeListener)
        SourceSessionWatcher.removeListener(sourceListener)
        main.removeCallbacks(notificationRefresh)
        volumeKeys?.release()
        volumeKeys = null
        phoneMuter?.release()
        phoneMuter = null
        releaseLocks()
        if (wasRunning) Log.i(TAG, "capture stopped: $reason")
        if (CaptureState.session != null) CaptureState.setSession(null)
        if (stopService) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun fail(message: String, e: Throwable? = null) {
        Log.e(TAG, message, e)
        CaptureState.lastError = message
        stopCapture("error: $message")
    }

    override fun onDestroy() {
        stopCapture("service destroyed", stopService = false)
        super.onDestroy()
    }

    // ---- status JSON (GET /status) ----

    private fun statusJson(): String {
        val s = CaptureState.session
        val srv = server
        return JSONObject().apply {
            put("capturing", s != null)
            put("app", s?.appLabel ?: JSONObject.NULL)
            put("package", s?.packageName ?: JSONObject.NULL)
            put("uid", s?.uid ?: JSONObject.NULL)
            put("uptimeSec", s?.let { (System.currentTimeMillis() - it.startedAtMs) / 1000 } ?: 0)
            put("streamUrl", NetUtils.streamUrl(this@CaptureService, PORT) ?: JSONObject.NULL)
            put("format", "AAC-LC ADTS ${SAMPLE_RATE}Hz ${CHANNELS}ch ${BIT_RATE / 1000}kbps")
            put("aacFrames", CaptureState.aacFrames.get())
            put("silenceBlocksInjected", CaptureState.silenceBlocksInjected.get())
            put("peakDbfs", CaptureState.peakDbfs.let { if (it.isInfinite()) -120.0 else it })
            put("audioDetected", CaptureState.audioDetected)
            put("bytesServed", srv?.totalBytesServed ?: 0)
            put("clients", JSONArray().apply {
                srv?.clientsSnapshot()?.forEach { c ->
                    put(JSONObject().apply {
                        put("id", c.id)
                        put("remote", c.remote)
                        put("bytesSent", c.bytesSent.get())
                        put("framesDropped", c.framesDropped.get())
                        put("queuedFrames", c.queuedFrames)
                        put("connectedSec", (System.currentTimeMillis() - c.connectedAtMs) / 1000)
                    })
                }
            })
            val np = SourceSessionWatcher.current
            put("source", JSONObject().apply {
                put("notificationAccess", SourceSessionWatcher.hasAccess)
                put("hasSession", np.hasSession)
                put("playing", np.playing)
                put("title", np.title ?: JSONObject.NULL)
                put("artist", np.artist ?: JSONObject.NULL)
                put("album", np.album ?: JSONObject.NULL)
                put("artJpegBytes", np.art?.jpeg?.size ?: 0)
                put("artDataUrlChars", np.art?.dataUrl?.length ?: 0)
            })
            put("cast", CaptureState.castStatus)
            put("castReceiverAppId", BuildConfig.CAST_RECEIVER_APP_ID)
            put("lastError", CaptureState.lastError ?: JSONObject.NULL)
        }.toString(2)
    }

    // ---- notification ----

    /**
     * A plain notification (not MediaStyle), so the lock screen shows only the source app's player:
     * Cast device name, current track as text, Volume −/+ and Stop.
     */
    private fun buildNotification(label: String): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val device = CastController.connectedDeviceName
        val track = trackText(SourceSessionWatcher.current)
        shownTrack = track
        val title = if (device != null) getString(R.string.notif_title_casting, device)
        else getString(R.string.notif_title, label)
        val text = track ?: if (device != null) getString(R.string.notif_text_app, label)
        else getString(R.string.notif_text, NetUtils.streamUrl(this, PORT) ?: "no Wi-Fi")
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (CastController.isConnected) {
            CaptureState.castVolume?.let {
                builder.setSubText(getString(R.string.notif_cast_volume, (it * 100).roundToInt()))
            }
            builder.addAction(0, getString(R.string.volume_down), serviceIntent(ACTION_VOLUME_DOWN, 2))
            builder.addAction(0, getString(R.string.volume_up), serviceIntent(ACTION_VOLUME_UP, 3))
        }
        return builder
            .addAction(android.R.drawable.ic_media_pause, getString(R.string.stop), stopIntent)
            .build()
    }

    /** "Title – Artist", or null if the source app shows nothing (or we can't see it). */
    private fun trackText(np: SourceSessionWatcher.NowPlaying): String? {
        val title = np.title?.takeIf { np.hasSession && it.isNotBlank() } ?: return null
        return listOfNotNull(title, np.artist?.takeIf { it.isNotBlank() }).joinToString(" – ")
    }

    private fun serviceIntent(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        this, requestCode, Intent(this, CaptureService::class.java).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun updateNotification(label: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(label))
    }

    // ---- locks: keep Wi-Fi and CPU awake while streaming with the screen off ----

    private fun acquireLocks() {
        wifiLock = getSystemService(WifiManager::class.java)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "TinCan:wifi")
            ?.apply { setReferenceCounted(false); acquire() }
        wakeLock = getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TinCan:capture")
            ?.apply { setReferenceCounted(false); acquire(WAKE_LOCK_TIMEOUT_MS) }
    }

    private fun releaseLocks() {
        wifiLock?.takeIf { it.isHeld }?.release()
        wifiLock = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
    }

    companion object {
        private const val TAG = "TinCan.Capture"
        const val ACTION_START = "com.mattgeorge.tincan.action.START"
        const val ACTION_STOP = "com.mattgeorge.tincan.action.STOP"
        private const val ACTION_VOLUME_UP = "com.mattgeorge.tincan.action.VOLUME_UP"
        private const val ACTION_VOLUME_DOWN = "com.mattgeorge.tincan.action.VOLUME_DOWN"
        private const val EXTRA_RESULT_CODE = "resultCode"
        private const val EXTRA_RESULT_DATA = "resultData"
        private const val EXTRA_UID = "uid"
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_LABEL = "label"
        private const val CHANNEL_ID = "capture"
        private const val NOTIFICATION_ID = 1

        const val PORT = 8080
        const val SAMPLE_RATE = 48_000
        const val CHANNELS = 2
        const val BIT_RATE = 160_000
        private const val BYTES_PER_FRAME = CHANNELS * 2
        private const val BLOCK_FRAMES = 1024 // one AAC frame's worth
        private const val BLOCK_BYTES = BLOCK_FRAMES * BYTES_PER_FRAME
        private const val SILENCE_GAP_FRAMES = SAMPLE_RATE / 10 // 100 ms
        private const val WAKE_LOCK_TIMEOUT_MS = 6 * 60 * 60 * 1000L

        fun start(context: Context, resultCode: Int, consent: Intent, app: LaunchableApp) {
            val intent = Intent(context, CaptureService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, consent)
                .putExtra(EXTRA_UID, app.uid)
                .putExtra(EXTRA_PACKAGE, app.packageName)
                .putExtra(EXTRA_LABEL, app.label)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
        }
    }
}
