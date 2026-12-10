package com.mattgeorge.tincan

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.mediarouter.app.MediaRouteButton
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Single screen: pick an app, start/stop capture, Cast button, live status text.
 * Status is refreshed by polling [CaptureState] twice a second.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var spinner: Spinner
    private lateinit var toggle: Button
    private lateinit var status: TextView
    private lateinit var localNetworkPanel: View
    private lateinit var notificationAccessCard: View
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
    private var apps: List<LaunchableApp> = emptyList()

    /** The user said no to ACCESS_LOCAL_NETWORK (or the system auto-denied it). */
    private var localNetworkDenied = false
    /** Last seen grant state, to rescan for Cast devices when it flips to granted. */
    private var localNetworkWasGranted = false

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 500)
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            Log.i(TAG, "permissions: $results")
            if (results[Manifest.permission.RECORD_AUDIO] == false) {
                toast("RECORD_AUDIO is required to capture app audio")
            }
            if (needsLocalNetworkPermission && results[Manifest.permission.ACCESS_LOCAL_NETWORK] == false) {
                localNetworkDenied = true
            }
            render()
        }

    /** Each launch yields a fresh, single-use consent token that goes straight to the service. */
    private val projectionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val app = selectedApp()
            val data = result.data
            if (result.resultCode != Activity.RESULT_OK || data == null || app == null) {
                toast("Capture permission denied")
                return@registerForActivityResult
            }
            CaptureService.start(this, result.resultCode, data, app)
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

        spinner = findViewById(R.id.appSpinner)
        toggle = findViewById(R.id.toggleButton)
        status = findViewById(R.id.statusText)
        localNetworkPanel = findViewById(R.id.localNetworkPanel)
        findViewById<Button>(R.id.openSettingsButton).setOnClickListener { openAppSettings() }
        notificationAccessCard = findViewById(R.id.notificationAccessCard)
        nowPlayingCard = findViewById(R.id.nowPlayingCard)
        npArt = findViewById(R.id.npArt)
        npTitle = findViewById(R.id.npTitle)
        npArtist = findViewById(R.id.npArtist)
        npPlayPause = findViewById(R.id.npPlayPause)
        findViewById<View>(R.id.npPrevious).setOnClickListener { SourceSessionWatcher.previous() }
        npPlayPause.setOnClickListener { SourceSessionWatcher.togglePlayPause() }
        findViewById<View>(R.id.npNext).setOnClickListener { SourceSessionWatcher.next() }
        findViewById<Button>(R.id.notificationAccessButton).setOnClickListener { explainNotificationAccess() }
        findViewById<Button>(R.id.appInfoButton).setOnClickListener { openAppSettings() }
        localNetworkWasGranted = localNetworkGranted()

        apps = LaunchableApp.loadAll(packageManager, packageName)
        spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, apps)
        val prefs = getPreferences(MODE_PRIVATE)
        val savedIndex = apps.indexOfFirst { it.packageName == prefs.getString(PREF_APP, null) }
        if (savedIndex >= 0) spinner.setSelection(savedIndex)
        CaptureState.session?.let { SourceSessionWatcher.follow(it.packageName) }
            ?: SourceSessionWatcher.follow(selectedApp()?.packageName)
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.edit { putString(PREF_APP, apps[position].packageName) }
                if (!CaptureState.isRunning) SourceSessionWatcher.follow(apps[position].packageName)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        toggle.setOnClickListener {
            if (CaptureState.isRunning) CaptureService.stop(this) else requestCapture()
        }

        findViewById<View>(R.id.settingsButton).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        volumePopup = CastVolumePopup(this, root)

        CastController.init(this, findViewById<MediaRouteButton>(R.id.castButton))
        requestRuntimePermissions()
    }

    override fun onStart() {
        super.onStart()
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
        // Back from the notification access screen, maybe with access granted.
        SourceSessionWatcher.refresh()
    }

    override fun onStop() {
        volumePopup.dismiss()
        handler.removeCallbacks(ticker)
        SourceSessionWatcher.removeListener(nowPlayingListener)
        CastController.stopDiscovery()
        super.onStop()
    }

    private fun requestRuntimePermissions() {
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            if (needsLocalNetworkPermission) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) permissionLauncher.launch(wanted.toTypedArray())
    }

    /** Android 17+ gates LAN access (incl. mDNS Cast discovery) behind a runtime permission. */
    private val needsLocalNetworkPermission: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN

    private fun localNetworkGranted(): Boolean =
        !needsLocalNetworkPermission ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED

    private fun openAppSettings() {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
        )
    }

    /** Android's warning sounds alarming; say what Tin Can actually does before it appears. */
    private fun explainNotificationAccess() {
        AlertDialog.Builder(this)
            .setTitle(R.string.notif_access_title)
            .setMessage(R.string.notif_access_warning)
            .setPositiveButton(R.string.notif_access_continue) { _, _ -> openNotificationAccess() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Straight to Tin Can's switch where the system supports it, else the list of apps. */
    private fun openNotificationAccess() {
        val list = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            startActivity(list)
            return
        }
        val detail = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
            Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
            TinCanNotificationListener.component(this).flattenToString(),
        )
        try {
            startActivity(detail)
        } catch (_: ActivityNotFoundException) {
            startActivity(list)
        }
    }

    private fun requestCapture() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            requestRuntimePermissions()
            return
        }
        if (selectedApp() == null) {
            toast("Pick an app first")
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // Android 14+: ask for the whole display; the "single app" share option is about video
        // and isn't needed for playback capture.
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        projectionLauncher.launch(intent)
    }

    private fun selectedApp(): LaunchableApp? = apps.getOrNull(spinner.selectedItemPosition)

    private fun render() {
        val s = CaptureState.session
        val running = s != null
        toggle.text = getString(if (running) R.string.stop else R.string.start_capture)
        spinner.isEnabled = !running

        val localNet = localNetworkGranted()
        if (localNet && !localNetworkWasGranted) {
            // Granted just now (dialog or Settings): devices blocked so far need a fresh scan.
            Log.i(TAG, "ACCESS_LOCAL_NETWORK granted; rescanning for Cast devices")
            localNetworkDenied = false
            CastController.rescan()
        }
        localNetworkWasGranted = localNet
        localNetworkPanel.visibility = if (!localNet && localNetworkDenied) View.VISIBLE else View.GONE
        notificationAccessCard.visibility =
            if (TinCanNotificationListener.isGranted(this)) View.GONE else View.VISIBLE
        renderNowPlaying()

        val ip = NetUtils.wifiIpv4(this)
        val server = CaptureState.server
        val db = CaptureState.peakDbfs
        val level = if (db.isInfinite()) "  -inf dBFS" else String.format(Locale.US, "%6.1f dBFS", db)
        val bars = ((db + 60) / 6).toInt().coerceIn(0, 10)
        val meter = "#".repeat(bars) + ".".repeat(10 - bars)

        status.text = buildString {
            appendLine("State:    " + if (running) "CAPTURING ${s.appLabel}" else "idle")
            appendLine("Phone IP: ${ip ?: "no Wi-Fi"}")
            appendLine("Stream:   " + (ip?.let { "http://$it:${CaptureService.PORT}/live.aac" } ?: "-"))
            appendLine("Clients:  ${server?.clientCount ?: 0}")
            appendLine("Served:   ${humanBytes(server?.totalBytesServed ?: 0)}")
            if (running) {
                appendLine("Encoded:  ${CaptureState.aacFrames.get()} AAC frames")
                appendLine("Silence:  ${CaptureState.silenceBlocksInjected.get()} filler blocks")
                appendLine("Level:    $level [$meter] " + if (CaptureState.audioDetected) "AUDIO" else "silent")
            }
            appendLine(
                "Local network: " + when {
                    !needsLocalNetworkPermission -> "granted (no permission needed before Android 17)"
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
        val appLabel = apps.firstOrNull { it.packageName == np.packageName }?.label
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
        const val PREF_APP = "selected_package"
    }
}
