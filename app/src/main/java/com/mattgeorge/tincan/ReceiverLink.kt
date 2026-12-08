package com.mattgeorge.tincan

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import com.google.android.gms.cast.Cast
import com.google.android.gms.cast.CastDevice
import com.google.android.gms.cast.framework.CastSession
import java.util.Locale

/**
 * Phone side of Tin Can's custom receiver channel ([ReceiverMessages.NAMESPACE]).
 *
 * Sends the source app's track (metadata) and play state to the receiver, so it can show the
 * now-playing screen, update the Cast media info (Google Home / Nest Hub) and pause / resume at
 * the live edge instantly. Receives "command" messages (Google Home, Nest Hub, Cast notification,
 * the receiver's touch buttons) and forwards them to the source app.
 *
 * With the Default Media Receiver (or any receiver without our namespace) this stays idle and
 * casting works as before, without the extras.
 *
 * Main thread only. Logs under TinCan.Cast.
 */
@SuppressLint("StaticFieldLeak") // application context only
object ReceiverLink {
    private const val TAG = "TinCan.Cast"
    private const val NS = ReceiverMessages.NAMESPACE

    private lateinit var appContext: Context
    private var session: CastSession? = null
    private var lastMetadata: String? = null
    private var lastPlaying: Boolean? = null

    /** Last debug stats from the receiver, for the status panel. */
    @Volatile var receiverStats: String? = null
        private set

    /** True while the connected receiver speaks Tin Can's channel. */
    val isActive: Boolean get() = session != null

    private val sourceListener: (SourceSessionWatcher.NowPlaying) -> Unit = { sync(force = false) }
    private val captureListener: (CaptureState.Session?) -> Unit = { sync(force = true) }

    private val messageCallback = Cast.MessageReceivedCallback { _: CastDevice, namespace: String, message: String ->
        if (namespace == NS) onMessage(message)
    }

    fun attach(context: Context, castSession: CastSession) {
        appContext = context.applicationContext
        if (session === castSession) {
            sync(force = true)
            return
        }
        detach()
        val app = castSession.applicationMetadata
        if (app?.isNamespaceSupported(NS) != true) {
            Log.i(TAG, "receiver ${app?.applicationId ?: "?"} has no Tin Can channel: basic mode (no track info or remote controls)")
            return
        }
        try {
            castSession.setMessageReceivedCallbacks(NS, messageCallback)
        } catch (e: Exception) {
            Log.e(TAG, "can't listen on $NS: ${e.message}", e)
            return
        }
        session = castSession
        SourceSessionWatcher.addListener(sourceListener)
        CaptureState.addListener(captureListener)
        Log.i(TAG, "Tin Can receiver channel ready (${app.applicationId})")
        sync(force = true)
    }

    fun detach() {
        val s = session ?: return
        try {
            s.removeMessageReceivedCallbacks(NS)
        } catch (_: Exception) {
        }
        SourceSessionWatcher.removeListener(sourceListener)
        CaptureState.removeListener(captureListener)
        session = null
        lastMetadata = null
        lastPlaying = null
        receiverStats = null
        Log.i(TAG, "Tin Can receiver channel closed")
    }

    /** Push metadata and state if they changed (or always, with [force]). */
    fun sync(force: Boolean) {
        if (session == null) return
        val np = SourceSessionWatcher.current
        if (!np.hasSession) return // nothing known about the source: let the receiver act on its own
        val metadata = ReceiverMessages.encode(
            ReceiverMessages.Metadata(
                title = np.title,
                artist = np.artist,
                album = np.album,
                artDataUrl = np.art?.dataUrl,
                artUrl = artUrl(appContext, np),
            ),
        )
        if (force || metadata != lastMetadata) {
            lastMetadata = metadata
            send(metadata, "metadata \"${np.title}\"")
        }
        if (force || np.playing != lastPlaying) {
            lastPlaying = np.playing
            send(ReceiverMessages.encode(ReceiverMessages.State(np.playing)), "state playing=${np.playing}")
        }
    }

    /** http://<phone-ip>:<port>/art.jpg?v=<hash>, while capture (and so the server) is running. */
    fun artUrl(context: Context, np: SourceSessionWatcher.NowPlaying): String? {
        val art = np.art ?: return null
        val port = CaptureState.session?.port ?: return null
        return NetUtils.wifiIpv4(context)?.let { "http://$it:$port/art.jpg?v=${art.hash}" }
    }

    private fun send(json: String, what: String) {
        val s = session ?: return
        try {
            s.sendMessage(NS, json).setResultCallback { status ->
                if (!status.isSuccess) Log.w(TAG, "send $what FAILED: ${status.statusCode} ${status.statusMessage}")
            }
            Log.d(TAG, "-> receiver: $what (${json.length} chars)")
        } catch (e: Exception) {
            Log.w(TAG, "send $what failed: ${e.message}")
        }
    }

    private fun onMessage(json: String) {
        when (val m = ReceiverMessages.decode(json)) {
            is ReceiverMessages.Command -> {
                Log.i(TAG, "<- receiver: command ${m.action.wire}")
                when (m.action) {
                    ReceiverMessages.Action.PLAY -> SourceSessionWatcher.play()
                    ReceiverMessages.Action.PAUSE -> SourceSessionWatcher.pause()
                    ReceiverMessages.Action.NEXT -> SourceSessionWatcher.next()
                    ReceiverMessages.Action.PREVIOUS -> SourceSessionWatcher.previous()
                }
            }
            is ReceiverMessages.Stats -> {
                receiverStats = buildString {
                    append(m.playerState ?: "?")
                    m.bufferSec?.let { append(String.format(Locale.US, ", %.1f s buffered", it)) }
                    m.rate?.takeIf { it != 1.0 }?.let { append(String.format(Locale.US, ", catching up at %.2fx", it)) }
                }
                Log.d(TAG, "<- receiver: stats $receiverStats")
            }
            null -> Log.w(TAG, "<- receiver: unknown message ${json.take(200)}")
            else -> Log.w(TAG, "<- receiver: unexpected ${m::class.simpleName}")
        }
    }
}
