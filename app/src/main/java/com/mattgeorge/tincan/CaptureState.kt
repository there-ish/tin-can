package com.mattgeorge.tincan

import android.os.Handler
import android.os.Looper
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.log10

/**
 * Process-wide shared state between CaptureService (writer), MainActivity (polls it for the
 * status text) and CastController (reacts to capture start). Deliberately simple: volatile
 * fields and atomics, no coroutines dependency.
 */
object CaptureState {

    data class Session(
        val appLabel: String,
        val packageName: String,
        val uid: Int,
        val port: Int,
        val startedAtMs: Long = System.currentTimeMillis(),
    )

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArraySet<(Session?) -> Unit>()

    @Volatile var session: Session? = null
        private set
    @Volatile var server: StreamServer? = null
    @Volatile var lastError: String? = null
    @Volatile var castStatus: String = "not connected"
    /** Cast receiver volume 0..1, or null with no connected session. */
    @Volatile var castVolume: Double? = null
    @Volatile var castMuted: Boolean = false

    /** Peak of the most recent PCM block, 0..1. */
    @Volatile var peak: Float = 0f
    @Volatile var lastAudibleAtMs: Long = 0L
    val aacFrames = AtomicLong()
    val silenceBlocksInjected = AtomicLong()

    val isRunning: Boolean get() = session != null

    /** True if a block above roughly -60 dBFS arrived in the last 1.5 s. */
    val audioDetected: Boolean
        get() = System.currentTimeMillis() - lastAudibleAtMs < 1_500

    val peakDbfs: Double
        get() = if (peak <= 0f) Double.NEGATIVE_INFINITY else 20 * log10(peak.toDouble())

    fun setSession(s: Session?) {
        session = s
        if (s != null) {
            peak = 0f
            lastAudibleAtMs = 0L
            aacFrames.set(0)
            silenceBlocksInjected.set(0)
            lastError = null
        }
        main.post { listeners.forEach { it(s) } }
    }

    /** Listener is called on the main thread whenever capture starts (non-null) or stops (null). */
    fun addListener(l: (Session?) -> Unit) { listeners.add(l) }
    fun removeListener(l: (Session?) -> Unit) { listeners.remove(l) }

    const val AUDIBLE_THRESHOLD = 0.001f // ~ -60 dBFS
}
