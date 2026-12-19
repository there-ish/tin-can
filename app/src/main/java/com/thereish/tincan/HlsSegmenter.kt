package com.thereish.tincan

import java.util.Locale

/**
 * Live HLS for the Default Media Receiver: packs the ADTS frames from the encoder into short
 * "packed audio" segments (raw ADTS with an ID3 timestamp, RFC 8216 section 3.4) and serves a
 * sliding playlist of the newest ones.
 *
 * Why: given the endless /live.aac stream, Google's Default Media Receiver treats it as a file
 * and waits for a large buffer (~20 s) before playing, then stays that far behind. With live
 * HLS it starts about three segments from the live edge, so 1 s segments give a few seconds.
 *
 * Segment n holds frames [n * framesPerSegment, (n + 1) * framesPerSegment) counted from the
 * first frame added; its ID3 timestamp is that start time, so the receiver's position is the
 * stream's media time and [producedSeconds] minus that position is the receiver's delay.
 * Pure JVM (no Android types) so it is unit-testable. Thread-safe.
 */
class HlsSegmenter(
    val framesPerSegment: Int = FRAMES_PER_SEGMENT,
    private val windowSegments: Int = WINDOW_SEGMENTS,
    private val samplesPerFrame: Int = 1024,
    private val sampleRate: Int = 48_000,
) {
    private val lock = Any()
    private val segments = ArrayDeque<Pair<Long, ByteArray>>() // complete: (sequence, bytes)
    private var current = java.io.ByteArrayOutputStream()
    private var currentFrames = 0
    private var nextSequence = 0L
    private var framesTotal = 0L

    val segmentSeconds: Double get() = framesPerSegment.toDouble() * samplesPerFrame / sampleRate

    /** Seconds of audio added so far (the live edge, in the receiver's media time). */
    val producedSeconds: Double get() = synchronized(lock) { framesTotal.toDouble() * samplesPerFrame / sampleRate }

    /** Called from the encoder thread with one complete ADTS frame. */
    fun add(frame: ByteArray) = synchronized(lock) {
        if (currentFrames == 0) current.write(id3Timestamp(startSecondsOf(nextSequence)))
        current.write(frame)
        currentFrames++
        framesTotal++
        if (currentFrames == framesPerSegment) {
            segments.addLast(nextSequence to current.toByteArray())
            nextSequence++
            current = java.io.ByteArrayOutputStream()
            currentFrames = 0
            // Keep a few segments past the playlist window: a receiver may still be fetching them.
            while (segments.size > windowSegments + KEEP_EXTRA) segments.removeFirst()
        }
    }

    /** The playlist, or null until the first segment is complete. */
    fun playlist(): String? = synchronized(lock) {
        if (segments.isEmpty()) return null
        val listed = segments.toList().takeLast(windowSegments)
        val dur = String.format(Locale.US, "%.5f", segmentSeconds)
        buildString {
            append("#EXTM3U\n#EXT-X-VERSION:3\n")
            append("#EXT-X-TARGETDURATION:").append(Math.round(segmentSeconds).coerceAtLeast(1)).append('\n')
            append("#EXT-X-MEDIA-SEQUENCE:").append(listed.first().first).append('\n')
            for ((seq, _) in listed) append("#EXTINF:").append(dur).append(",\n").append(segmentName(seq)).append('\n')
        }
    }

    /** A complete segment's bytes, or null if it isn't (or is no longer) available. */
    fun segment(sequence: Long): ByteArray? = synchronized(lock) {
        segments.firstOrNull { it.first == sequence }?.second
    }

    private fun startSecondsOf(sequence: Long) = sequence.toDouble() * segmentSeconds

    companion object {
        /** 47 AAC frames of 1024 samples at 48 kHz = 1.003 s. */
        const val FRAMES_PER_SEGMENT = 47
        const val WINDOW_SEGMENTS = 6
        private const val KEEP_EXTRA = 4

        fun segmentName(sequence: Long) = "seg$sequence.aac"

        /** "seg12.aac" -> 12, or null. */
        fun parseSegmentName(name: String): Long? =
            name.removePrefix("seg").removeSuffix(".aac").takeIf { name.startsWith("seg") && name.endsWith(".aac") }
                ?.toLongOrNull()

        /**
         * ID3v2.4 tag with the PRIV frame HLS uses for packed audio:
         * owner "com.apple.streaming.transportStreamTimestamp", then a 33-bit 90 kHz timestamp
         * as 8 big-endian bytes.
         */
        fun id3Timestamp(seconds: Double): ByteArray {
            val ts = Math.round(seconds * 90_000.0) and ((1L shl 33) - 1)
            val owner = "com.apple.streaming.transportStreamTimestamp".toByteArray(Charsets.ISO_8859_1)
            val body = owner + byteArrayOf(0) + ByteArray(8) { i -> (ts ushr (56 - 8 * i)).toByte() }
            val frame = "PRIV".toByteArray(Charsets.ISO_8859_1) + syncsafe(body.size) + byteArrayOf(0, 0) + body
            return byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 4, 0, 0) +
                syncsafe(frame.size) + frame
        }

        private fun syncsafe(n: Int) = byteArrayOf(
            ((n shr 21) and 0x7F).toByte(), ((n shr 14) and 0x7F).toByte(),
            ((n shr 7) and 0x7F).toByte(), (n and 0x7F).toByte(),
        )
    }
}
