package com.thereish.tincan

/**
 * Smooths the receiver-delay samples [CastController] takes every couple of seconds: the median
 * of the last [window] plausible samples. Samples outside [MIN_S]..[MAX_S] (a position from a
 * different timeline, or a stale status) are ignored. Pure JVM, thread-safe.
 */
class DelayTracker(private val window: Int = 5) {
    private val samples = ArrayDeque<Double>()

    /** Adds a sample (seconds) and returns it. */
    @Synchronized
    fun add(seconds: Double): Double {
        if (seconds.isFinite() && seconds in MIN_S..MAX_S) {
            samples.addLast(seconds)
            while (samples.size > window) samples.removeFirst()
        }
        return seconds
    }

    @get:Synchronized
    val smoothed: Double?
        get() {
            if (samples.isEmpty()) return null
            val sorted = samples.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
        }

    @Synchronized
    fun reset() = samples.clear()

    companion object {
        const val MIN_S = -1.0
        const val MAX_S = 120.0
    }
}
