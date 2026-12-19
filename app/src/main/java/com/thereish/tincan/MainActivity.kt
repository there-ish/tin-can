package com.thereish.tincan

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.drawable.Drawable
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Main screen: the chosen app and Cast device at the top (tap either to change), one big
 * Start and Cast button that becomes Stop, the now-playing card, and small status details at the
 * bottom. Settings top right.
 *
 * Start and Cast: audio-recording permission if missing, the screen-capture consent (single-use,
 * so every start asks), then capture + a Cast session on the chosen device. Once both are up, it
 * sends play to the chosen app if it has a media session, or opens the app if it has none.
 *
 * Status is refreshed by polling [CaptureState] twice a second.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var startButton: Button
    private lateinit var shareHint: TextView
    private lateinit var failText: TextView
    private lateinit var cancelButton: Button
    private lateinit var status: TextView
    private lateinit var setupCard: TextView
    private lateinit var appRow: View
    private lateinit var appIcon: ImageView
    private lateinit var appName: TextView
    private lateinit var appSub: TextView
    private lateinit var deviceIcon: ImageView
    private lateinit var deviceName: TextView
    private lateinit var deviceSub: TextView
    private lateinit var nowPlayingCard: View
    private lateinit var npArt: ImageView
    private lateinit var npTitle: TextView
    private lateinit var npArtist: TextView
    private lateinit var npPlayPause: ImageButton
    /** Art currently shown, so the bitmap is only set when it changes. */
    private var shownArt: AlbumArt? = null
    private var shownArtSet = false
    private val nowPlayingListener: (SourceSessionWatcher.NowPlaying) -> Unit = { renderNowPlaying() }
    private lateinit var volumePopup: CastVolumePopup
    private lateinit var devicePicker: CastDevicePicker

    /** The chosen app (null: none chosen, or uninstalled), and its icon. */
    private var app: LaunchableApp? = null
    private var appIconDrawable: Drawable? = null

    /** Last seen grant state, to rescan for Cast devices when it flips to granted. */
    private var localNetworkWasGranted = false

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 500)
        }
    }

    private val micLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
            Log.i(TAG, "RECORD_AUDIO ${if (ok) "granted" else "denied"}")
            if (ok) startAndCast() else toast(getString(R.string.mic_needed))
        }

    /** Each launch yields a fresh, single-use consent token that goes straight to the service. */
    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val p = pending
            val data = result.data
            if (p == null || result.resultCode != Activity.RESULT_OK || data == null) {
                Log.i(TAG, "start and cast: screen capture not allowed")
                pending = null
                toast(getString(R.string.capture_denied))
                render()
                return@registerForActivityResult
            }
            Log.i(TAG, "start and cast: capture ${p.app.label}, cast to ${p.device.name}")
            CaptureState.lastError = null
            CaptureService.start(this, result.resultCode, data, p.app)
            CastController.castTo(p.device)
            pending = p.copy(phase = Phase.CONNECTING, sinceMs = SystemClock.elapsedRealtime())
            render()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        startButton = findViewById(R.id.startButton)
        shareHint = findViewById(R.id.shareHint)
        failText = findViewById(R.id.failText)
        cancelButton = findViewById(R.id.cancelButton)
        cancelButton.setOnClickListener { stopAll() }
        status = findViewById(R.id.statusText)
        setupCard = findViewById(R.id.setupCard)
        appRow = findViewById(R.id.appRow)
        appIcon = findViewById(R.id.appIcon)
        appName = findViewById(R.id.appName)
        appSub = findViewById(R.id.appSub)
        deviceIcon = findViewById(R.id.deviceIcon)
        deviceName = findViewById(R.id.deviceName)
        deviceSub = findViewById(R.id.deviceSub)
        nowPlayingCard = findViewById(R.id.nowPlayingCard)
        npArt = findViewById(R.id.npArt)
        npTitle = findViewById(R.id.npTitle)
        npArtist = findViewById(R.id.npArtist)
        npPlayPause = findViewById(R.id.npPlayPause)
        findViewById<View>(R.id.npPrevious).setOnClickListener { SourceSessionWatcher.previous() }
        npPlayPause.setOnClickListener { SourceSessionWatcher.togglePlayPause() }
        findViewById<View>(R.id.npNext).setOnClickListener { SourceSessionWatcher.next() }

        appRow.setOnClickListener {
            if (CaptureState.isRunning || pending != null) {
                toast(getString(R.string.app_change_while_running))
            } else {
                startActivity(Intent(this, AppPickerActivity::class.java))
            }
        }
        devicePicker = CastDevicePicker(this) { device ->
            Log.i(TAG, "Cast device chosen: ${device.name} [${device.routeId}]")
            // Already casting: move to the new device now (the stream reloads on the new session).
            // After a failed connection: try the newly chosen device straight away.
            val p = pending
            if (CaptureState.isRunning && p?.phase == Phase.FAILED) retryConnect(p.copy(device = device))
            else if (CaptureState.isRunning && p == null) CastController.castTo(device)
            render()
        }
        findViewById<View>(R.id.deviceRow).setOnClickListener { devicePicker.show() }
        startButton.setOnClickListener {
            val p = pending
            when {
                p?.phase == Phase.FAILED && CaptureState.isRunning -> retryConnect(p)
                p?.phase == Phase.FAILED -> { pending = null; startAndCast() }
                CaptureState.isRunning || p?.phase == Phase.CONNECTING -> stopAll()
                else -> startAndCast()
            }
        }
        setupCard.setOnClickListener {
            startActivity(SetupActivity.intent(this, SetupActivity.firstMissingStep(this)))
        }
        findViewById<View>(R.id.settingsButton).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        volumePopup = CastVolumePopup(this, root)
        localNetworkWasGranted = Permissions.localNetworkOn(this)

        CastController.init(this)
        if (savedInstanceState == null && !AppSettings.setupDone(this)) {
            // Everything already allowed (e.g. an update from an earlier stage): nothing to set up.
            if (SetupActivity.firstMissingStep(this) == null) AppSettings.setSetupDone(this)
            else startActivity(SetupActivity.intent(this))
        }
    }

    override fun onStart() {
        super.onStart()
        loadChosenApp()
        CastController.startDiscovery()
        handler.post(ticker)
        SourceSessionWatcher.addListener(nowPlayingListener)
    }

    /**
     * While casting, the volume keys step the Cast device's volume by 5% and show our popup
     * instead of the system volume bar. Otherwise they behave normally.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val step = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> 1
            KeyEvent.KEYCODE_VOLUME_DOWN -> -1
            else -> 0
        }
        if (step != 0 && CastController.isConnected) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                CastController.adjustVolume(step, "volume key (in app)")
                volumePopup.show()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        continueAfterRaise()
        // Back from setup or a system screen, maybe with notification access granted.
        SourceSessionWatcher.refresh()
    }

    override fun onStop() {
        volumePopup.dismiss()
        devicePicker.dismiss()
        handler.removeCallbacks(ticker)
        SourceSessionWatcher.removeListener(nowPlayingListener)
        CastController.stopDiscovery()
        super.onStop()
    }

    /** Read the chosen app from the settings (the picker writes it) and follow its media session. */
    private fun loadChosenApp() {
        val pkg = AppSettings.selectedApp(this)
        if (pkg != app?.packageName || app == null) {
            app = pkg?.let { LaunchableApp.forPackage(packageManager, it) }
            appIconDrawable = app?.let {
                try {
                    packageManager.getApplicationIcon(it.packageName)
                } catch (e: Exception) {
                    null
                }
            }
            if (pkg != null && app == null) Log.w(TAG, "chosen app $pkg is no longer installed")
        }
        SourceSessionWatcher.follow(CaptureState.session?.packageName ?: app?.packageName)
    }

    // ---- Start and Cast ----

    /**
     * RAISING: the chosen app was just put on top of Recents and Tin Can is coming back to the
     * front; [onResume] then shows the consent dialog. ASKING: the dialog is up. CONNECTING:
     * capture started, waiting for the Cast session and the receiver to accept the stream
     * ([attempt] 1, then one automatic retry). FAILED: both attempts failed; capture keeps running
     * for a while so Try again doesn't need the consent dialog again.
     */
    private enum class Phase { RAISING, ASKING, CONNECTING, FAILED }

    /** A Start and Cast in progress. Process-wide so it survives the activity being recreated. */
    private data class PendingStart(
        val app: LaunchableApp,
        val device: AppSettings.CastDevice,
        val phase: Phase,
        val sinceMs: Long = SystemClock.elapsedRealtime(),
        val attempt: Int = 1,
        /** elapsedRealtime when this attempt's Cast session connected (0 = not yet). */
        val connectedAtMs: Long = 0L,
    )

    private fun startAndCast() {
        val a = app
        if (a == null) {
            startActivity(Intent(this, AppPickerActivity::class.java))
            return
        }
        val device = AppSettings.castDevice(this)
        if (device == null) {
            devicePicker.show()
            return
        }
        if (!Permissions.recordAudioOn(this)) {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        if (raiseInRecents(a)) {
            pending = PendingStart(a, device, Phase.RAISING)
        } else {
            pending = PendingStart(a, device, Phase.ASKING)
            projectionLauncher.launch(captureConsentIntent())
        }
        render()
    }

    /**
     * Android 14+'s "A single app" picker lists recent tasks newest first, with the caller's own
     * (Tin Can's) tasks moved to the end, and no API can pre-select a task (API 37's
     * MediaProjectionConfig only chooses the source type; its requester hint is a label on the
     * large-screen picker). So make the chosen app the newest task: start it and Tin Can again in
     * one startActivities call (allowed because Tin Can is in the foreground), which leaves the
     * chosen app first in the carousel. [onResume] then continues with the consent dialog.
     * Returns false if there's nothing to do (Android 13 and older, or no launch intent).
     */
    private fun raiseInRecents(a: LaunchableApp): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val launch = packageManager.getLaunchIntentForPackage(a.packageName) ?: return false
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val back = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return try {
            startActivities(arrayOf(launch, back))
            Log.i(TAG, "start and cast: raised ${a.label} in Recents for the app picker")
            true
        } catch (e: Exception) {
            Log.w(TAG, "start and cast: couldn't raise ${a.label} (${e.message}); asking directly")
            false
        }
    }

    /** Back on top after [raiseInRecents]: show the consent dialog. */
    private fun continueAfterRaise() {
        val p = pending ?: return
        if (p.phase != Phase.RAISING) return
        if (SystemClock.elapsedRealtime() - p.sinceMs > RAISE_TIMEOUT_MS) {
            // Came back much later (the user stayed in the other app): don't pop up the dialog now.
            Log.w(TAG, "start and cast: back from ${p.app.label} too late; cancelled")
            pending = null
            render()
            return
        }
        pending = p.copy(phase = Phase.ASKING, sinceMs = SystemClock.elapsedRealtime())
        projectionLauncher.launch(captureConsentIntent())
        render()
    }

    /**
     * The screen-capture consent dialog. Sharing the ENTIRE screen turns on Android 15+'s screen
     * share protections: other apps' notifications show "Content hidden" and can't be expanded or
     * replied to inline while Tin Can runs. Sharing a single app doesn't, and playback capture
     * still works because Tin Can only records the chosen app's audio (by uid) anyway.
     *  - Android 17+: offer "a single app" first (pre-selected) and ask for its audio. Entire
     *    screen stays available as a fallback.
     *  - Android 14-16: let the user choose (the dialog has "A single app"); the hint under the
     *    Start and Cast button says to pick it.
     *  - Android 10-13: no choice; always the whole screen (no screen share protections there).
     */
    private fun captureConsentIntent(): Intent {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        return when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN -> {
                Log.i(TAG, "capture consent: single app pre-selected (entire screen still offered)")
                mpm.createScreenCaptureIntent(
                    MediaProjectionConfig.Builder()
                        .setSourceEnabled(MediaProjectionConfig.PROJECTION_SOURCE_APP, true)
                        .setSourceEnabled(MediaProjectionConfig.PROJECTION_SOURCE_DISPLAY, true)
                        .setInitiallySelectedSource(MediaProjectionConfig.PROJECTION_SOURCE_APP)
                        .setAudioRequested(true)
                        .build(),
                )
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                Log.i(TAG, "capture consent: user's choice (single app or entire screen)")
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
            }
            else -> mpm.createScreenCaptureIntent()
        }
    }

    /** Called from the ticker: once capture runs and the chosen device is connected, start the app. */
    private fun checkPendingStart() {
        val p = pending ?: return
        if (p.phase == Phase.RAISING && SystemClock.elapsedRealtime() - p.sinceMs > RAISE_TIMEOUT_MS) {
            // Tin Can never came back on top (e.g. the user stayed in the other app): start over.
            Log.w(TAG, "start and cast: didn't return from ${p.app.label}; cancelled")
            pending = null
            return
        }
        if (p.phase == Phase.FAILED) {
            if (!CaptureState.isRunning) {
                pending = null // stopped elsewhere (notification, or the source app went away)
            } else if (CastController.isConnectedTo(p.device) && CastController.lastLoadOkAtMs > p.sinceMs) {
                // A slow connection got there after all.
                Log.i(TAG, "start and cast: ${p.device.name} connected late; casting")
                pending = null
                startSourceApp(p.app)
            } else if (SystemClock.elapsedRealtime() - p.sinceMs > FAILED_HOLD_MS) {
                Log.i(TAG, "start and cast: no retry after a failed connection; stopping capture")
                stopAll()
            }
            return
        }
        if (p.phase != Phase.CONNECTING) return
        val error = CaptureState.lastError
        val now = SystemClock.elapsedRealtime()
        val connected = CaptureState.isRunning && CastController.isConnectedTo(p.device)
        if (connected && p.connectedAtMs == 0L) {
            pending = p.copy(connectedAtMs = now)
            return
        }
        val failure = when {
            CastController.lastStartFailedAtMs > p.sinceMs -> "the session didn't start"
            CastController.lastLoadFailedAtMs > p.sinceMs -> "the speaker couldn't play the stream"
            !connected && now - p.sinceMs > CONNECT_ATTEMPT_MS -> "no connection after ${CONNECT_ATTEMPT_MS / 1000} s"
            connected && now - p.connectedAtMs > LOAD_TIMEOUT_MS -> "no answer to LOAD after ${LOAD_TIMEOUT_MS / 1000} s"
            else -> null
        }
        when {
            !CaptureState.isRunning && error != null -> {
                Log.w(TAG, "start and cast: capture failed: $error")
                pending = null
                CastController.cancelPendingCast()
                toast(error)
            }
            connected && CastController.lastLoadOkAtMs > p.sinceMs -> {
                Log.i(TAG, "start and cast: ${p.device.name} is playing the stream (attempt ${p.attempt})")
                pending = null
                startSourceApp(p.app)
            }
            failure != null && p.attempt == 1 -> {
                Log.w(TAG, "start and cast: ${p.device.name}: $failure; retrying once")
                pending = p.copy(attempt = 2, sinceMs = now, connectedAtMs = 0L)
                CastController.retryCast(p.device)
            }
            failure != null -> {
                Log.w(TAG, "start and cast: ${p.device.name}: $failure again; giving up")
                pending = p.copy(phase = Phase.FAILED, sinceMs = now)
                CastController.cancelPendingCast()
            }
        }
    }

    /** Try again after a failed connection, with capture still running (no consent dialog). */
    private fun retryConnect(p: PendingStart) {
        Log.i(TAG, "start and cast: trying ${p.device.name} again")
        pending = p.copy(phase = Phase.CONNECTING, attempt = 1, sinceMs = SystemClock.elapsedRealtime(), connectedAtMs = 0L)
        CastController.retryCast(p.device)
        render()
    }

    /** Play in the source app if it has a media session; otherwise open it so the user can start it. */
    private fun startSourceApp(a: LaunchableApp) {
        val np = SourceSessionWatcher.current
        if (np.packageName == a.packageName && np.hasSession) {
            Log.i(TAG, "start and cast: casting; sending play to ${a.label}")
            SourceSessionWatcher.play()
            return
        }
        Log.i(TAG, "start and cast: casting; ${a.label} has no media session, opening it")
        val launch = packageManager.getLaunchIntentForPackage(a.packageName)
        if (launch == null) {
            toast(getString(R.string.app_missing, a.label))
            return
        }
        try {
            startActivity(launch)
            toast(getString(R.string.opening_source, a.label))
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.app_missing, a.label))
        }
    }

    private fun stopAll() {
        Log.i(TAG, "stop: capture and Cast session")
        pending = null
        CastController.cancelPendingCast()
        if (CaptureState.isRunning) CaptureService.stop(this)
        CastController.endSession()
        render()
    }

    // ---- rendering ----

    private fun render() {
        checkPendingStart()
        val running = CaptureState.isRunning
        val p = pending
        val device = AppSettings.castDevice(this)

        // Big button
        when {
            p?.phase == Phase.CONNECTING -> {
                startButton.text = getString(
                    if (p.attempt == 1) R.string.connecting_to else R.string.retrying_to, p.device.name,
                )
                startButton.setBackgroundResource(R.drawable.bg_big_button_stop)
                startButton.isEnabled = true
            }
            p?.phase == Phase.FAILED -> {
                startButton.setText(R.string.try_again)
                startButton.setBackgroundResource(R.drawable.bg_big_button)
                startButton.isEnabled = true
            }
            p?.phase == Phase.ASKING || p?.phase == Phase.RAISING -> {
                startButton.setText(R.string.starting)
                startButton.setBackgroundResource(R.drawable.bg_big_button)
                startButton.isEnabled = false
            }
            running -> {
                startButton.setText(R.string.stop)
                startButton.setBackgroundResource(R.drawable.bg_big_button_stop)
                startButton.isEnabled = true
            }
            else -> {
                startButton.setText(R.string.start_and_cast)
                startButton.setBackgroundResource(R.drawable.bg_big_button)
                startButton.isEnabled = true
            }
        }
        startButton.alpha = if (startButton.isEnabled) 1f else 0.6f
        val failed = p?.phase == Phase.FAILED
        failText.visibility = if (failed) View.VISIBLE else View.GONE
        cancelButton.visibility = if (failed) View.VISIBLE else View.GONE
        if (failed) failText.text = getString(R.string.cast_failed, p!!.device.name)
        // Before the consent dialog (Android 14+, where it offers a single app): one line on what
        // to pick there. Hidden while casting.
        val showHint = app != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            ((!running && p == null) || p?.phase == Phase.RAISING || p?.phase == Phase.ASKING)
        shareHint.visibility = if (showHint) View.VISIBLE else View.GONE
        if (showHint) {
            shareHint.text = getString(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN) R.string.share_hint_app_preselected
                else R.string.share_hint_choose_app,
                app?.label,
            )
        }

        // App row
        val a = app
        appName.text = a?.label ?: getString(R.string.choose_app)
        if (appIconDrawable != null) appIcon.setImageDrawable(appIconDrawable) else appIcon.setImageResource(R.drawable.ic_apps)
        val np = SourceSessionWatcher.current
        appSub.text = when {
            a == null || !SourceSessionWatcher.hasAccess || np.packageName != a.packageName -> ""
            np.hasSession && np.playing -> getString(R.string.app_playing)
            else -> getString(R.string.app_not_playing)
        }
        appSub.visibility = if (appSub.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        appRow.alpha = if (running || p != null) 0.6f else 1f

        // Device row
        deviceName.text = device?.name ?: getString(R.string.choose_device)
        val connectedHere = device != null && CastController.isConnectedTo(device)
        deviceIcon.setImageResource(if (connectedHere) R.drawable.ic_cast_connected else R.drawable.ic_cast)
        deviceSub.text = when {
            device == null -> ""
            p?.phase == Phase.CONNECTING -> getString(R.string.device_connecting)
            p?.phase == Phase.FAILED -> getString(R.string.device_failed)
            connectedHere -> getString(R.string.device_connected)
            CastController.isConnected ->
                getString(R.string.device_other_connected, CastController.connectedDeviceName ?: "?")
            CastController.devices().any { it.routeId == device.routeId || it.name == device.name } ->
                getString(R.string.device_available)
            else -> getString(R.string.device_not_seen)
        }
        deviceSub.visibility = if (deviceSub.text.isNullOrEmpty()) View.GONE else View.VISIBLE

        // Setup note (only once setup was gone through and something was skipped)
        val missing = if (AppSettings.setupDone(this)) SetupActivity.firstMissingStep(this) else null
        setupCard.visibility = if (missing != null) View.VISIBLE else View.GONE
        if (missing != null) {
            setupCard.text = getString(
                R.string.setup_incomplete,
                getString(
                    when (missing) {
                        SetupActivity.STEP_NOTIFICATIONS -> R.string.setup_missing_notifications
                        SetupActivity.STEP_ACCESS -> R.string.setup_missing_access
                        else -> R.string.setup_missing_network
                    },
                ),
            )
        }

        val localNet = Permissions.localNetworkOn(this)
        if (localNet && !localNetworkWasGranted) {
            // Granted just now (setup or Settings): devices blocked so far need a fresh scan.
            Log.i(TAG, "ACCESS_LOCAL_NETWORK granted; rescanning for Cast devices")
            CastController.rescan()
        }
        localNetworkWasGranted = localNet

        renderNowPlaying()
        renderStatus(localNet)
    }

    /** The small status details at the bottom (as before stage 6, in smaller type). */
    private fun renderStatus(localNet: Boolean) {
        val s = CaptureState.session
        val running = s != null
        val ip = NetUtils.wifiIpv4(this)
        val server = CaptureState.server
        val db = CaptureState.peakDbfs
        val level = if (db.isInfinite()) "  -inf dBFS" else String.format(Locale.US, "%6.1f dBFS", db)
        val bars = ((db + 60) / 6).toInt().coerceIn(0, 10)
        val meter = "#".repeat(bars) + ".".repeat(10 - bars)

        status.text = buildString {
            appendLine("State:    " + if (running) "CAPTURING ${s.appLabel}" else "idle")
            appendLine("Phone IP: ${ip ?: "no Wi-Fi"}")
            val path = if (CastController.streamMode == CastController.StreamMode.HLS) "live.m3u8" else "live.aac"
            appendLine("Stream:   " + (ip?.let { "http://$it:${CaptureService.PORT}/$path" } ?: "-") +
                (CastController.streamMode?.let { " (${it.label})" } ?: ""))
            CastController.delaySeconds?.let {
                appendLine(String.format(Locale.US, "Delay:    %.1f s behind the phone", it))
            }
            appendLine("Clients:  ${server?.clientCount ?: 0}")
            appendLine("Served:   ${humanBytes(server?.totalBytesServed ?: 0)}")
            if (running) {
                appendLine("Encoded:  ${CaptureState.aacFrames.get()} AAC frames")
                appendLine("Silence:  ${CaptureState.silenceBlocksInjected.get()} filler blocks")
                appendLine("Level:    $level [$meter] " + if (CaptureState.audioDetected) "AUDIO" else "silent")
            }
            appendLine(
                "Local network: " + when {
                    !Permissions.localNetworkNeeded -> "granted (no permission needed before Android 17)"
                    localNet -> "granted"
                    else -> "denied"
                },
            )
            val np = SourceSessionWatcher.current
            appendLine(
                "Source:   " + when {
                    !SourceSessionWatcher.hasAccess -> "no notification access"
                    !np.hasSession -> "no media session from ${np.packageName ?: "-"}"
                    else -> (if (np.playing) "PLAYING" else "paused") + " \"${np.title ?: "?"}\""
                },
            )
            np.art?.let {
                appendLine("Art:      ${it.bitmap.width}x${it.bitmap.height}, ${humanBytes(it.jpeg.size.toLong())}, " +
                    "data URL ${it.dataUrl?.let { u -> humanBytes(u.length.toLong()) } ?: "too big"}")
            }
            appendLine("Discovered devices: ${CastController.discoveredDeviceCount()}")
            appendLine("Cast:     ${CaptureState.castStatus}")
            appendLine(
                "Cast volume: " + (CaptureState.castVolume?.let { "${(it * 100).roundToInt()}%" } ?: "-") +
                    if (CaptureState.castMuted) " (muted)" else "",
            )
            appendLine(
                "Receiver: ${BuildConfig.CAST_RECEIVER_APP_ID}" +
                    when {
                        ReceiverLink.isActive -> " (Tin Can channel)"
                        CastController.isConnected -> " (basic: no Tin Can channel)"
                        else -> ""
                    },
            )
            ReceiverLink.receiverStats?.let { appendLine("Receiver player: $it") }
            CaptureState.lastError?.let { appendLine("Error:    $it") }
        }
    }

    /** Now-playing card: the source app's track, art and controls. */
    private fun renderNowPlaying() {
        val np = SourceSessionWatcher.current
        if (!SourceSessionWatcher.hasAccess) {
            nowPlayingCard.visibility = View.GONE
            return
        }
        nowPlayingCard.visibility = View.VISIBLE
        val appLabel = app?.takeIf { it.packageName == np.packageName }?.label
            ?: CaptureState.session?.takeIf { it.packageName == np.packageName }?.appLabel
        when {
            np.packageName == null -> {
                npTitle.text = getString(R.string.np_no_app)
                npArtist.text = ""
            }
            !np.hasSession -> {
                npTitle.text = getString(R.string.np_no_session, appLabel ?: np.packageName)
                npArtist.text = ""
            }
            else -> {
                npTitle.text = np.title ?: getString(R.string.np_unknown_title)
                npArtist.text = listOfNotNull(np.artist, appLabel).joinToString(" · ")
            }
        }
        val controls = np.hasSession
        for (id in intArrayOf(R.id.npPrevious, R.id.npPlayPause, R.id.npNext)) {
            findViewById<View>(id).apply {
                isEnabled = controls
                alpha = if (controls) 1f else 0.4f
            }
        }
        npPlayPause.setImageResource(if (np.playing) R.drawable.ic_np_pause else R.drawable.ic_np_play)
        npPlayPause.contentDescription = getString(if (np.playing) R.string.np_pause else R.string.np_play)
        if (!shownArtSet || np.art !== shownArt) {
            shownArt = np.art
            shownArtSet = true
            val art = np.art
            if (art != null) {
                npArt.setImageBitmap(art.bitmap)
                npArt.scaleType = ImageView.ScaleType.CENTER_CROP
            } else {
                npArt.setImageResource(R.drawable.ic_np_music)
                npArt.scaleType = ImageView.ScaleType.CENTER
            }
        }
    }

    private fun humanBytes(b: Long): String = when {
        b >= 1_048_576 -> String.format(Locale.US, "%.1f MB", b / 1_048_576.0)
        b >= 1024 -> String.format(Locale.US, "%.1f KB", b / 1024.0)
        else -> "$b B"
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private companion object {
        const val TAG = "TinCan.Main"
        /** One connection attempt: session connected within this (device off, wrong Wi-Fi)... */
        const val CONNECT_ATTEMPT_MS = 10_000L
        /** ...and the receiver accepted the stream within this after connecting. */
        const val LOAD_TIMEOUT_MS = 10_000L
        /** After a failed connection, keep capture this long for Try again, then stop. */
        const val FAILED_HOLD_MS = 120_000L
        /** Give up waiting to come back on top after raising the chosen app in Recents. */
        const val RAISE_TIMEOUT_MS = 10_000L
        private var pending: PendingStart? = null
    }
}
