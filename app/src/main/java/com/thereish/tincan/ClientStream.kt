package com.thereish.tincan

import java.io.InputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * One HTTP listener's view of the live stream. The encoder thread calls [offer] with complete
 * ADTS frames; NanoHTTPD's per-connection thread drains it through [read] into a chunked
 * response.
 *
 * The queue is bounded. When a client is slow, [offer] discards the OLDEST queued frame to make
 * room, so the encoder never blocks and a lagging client skips ahead instead of falling further
 * behind. Pure JVM (no Android/NanoHTTPD types) so it is unit-testable.
 */
class ClientStream(
    val id: Int,
    val remote: String,
    capacityFrames: Int,
    private val onClose: (ClientStream) -> Unit = {},
) : InputStream() {

    private val queue = ArrayBlockingQueue<ByteArray>(capacityFrames)
    @Volatile private var closed = false
    private var current: ByteArray? = null
    private var pos = 0

    val connectedAtMs: Long = System.currentTimeMillis()
    val bytesSent = AtomicLong()
    val framesDropped = AtomicLong()
    /** Frames put into this client's stream (offered minus dropped): its live edge, in frames. */
    val framesInStream = AtomicLong()
    val queuedFrames: Int get() = queue.size
    val isClosed: Boolean get() = closed

    /** Enqueue a frame, dropping the oldest ones if the queue is full. Never blocks. */
    fun offer(frame: ByteArray) {
        if (closed) return
        while (!queue.offer(frame)) {
            if (queue.poll() != null) {
                framesDropped.incrementAndGet()
                framesInStream.decrementAndGet()
            }
        }
        framesInStream.incrementAndGet()
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
    }

    /**
     * Blocks until at least one byte is available, then returns as many queued bytes as fit
     * without waiting again. Returns -1 once closed (ends the HTTP response).
     */
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        // Wait for data.
        while (current == null || pos >= current!!.size) {
            if (closed) return -1
            val next = try {
                queue.poll(POLL_MS, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return -1
            }
            if (next != null) {
                current = next
                pos = 0
            }
        }
        // Copy what is already here: the rest of the current frame, then any queued frames.
        var written = 0
        while (written < len) {
            val cur = current
            if (cur == null || pos >= cur.size) {
                current = queue.poll() ?: break
                pos = 0
                continue
            }
            val n = minOf(len - written, cur.size - pos)
            System.arraycopy(cur, pos, b, off + written, n)
            pos += n
            written += n
        }
        bytesSent.addAndGet(written.toLong())
        return written
    }

    override fun available(): Int = current?.let { it.size - pos } ?: 0

    override fun close() {
        if (closed) return
        closed = true
        queue.clear()
        onClose(this)
    }

    private companion object {
        const val POLL_MS = 250L
    }
}
