package com.thereish.tincan

import android.util.Log
import fi.iki.elonen.NanoHTTPD
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Tiny HTTP server for the live stream.
 *
 *  GET /live.aac  endless chunked `audio/aac` (ADTS) response, no Content-Length.
 *  GET /live.m3u8 live HLS playlist of 1 s packed-AAC segments (see [HlsSegmenter]), and
 *  GET /segN.aac  its segments. Used with the Default Media Receiver, which plays it close to live.
 *  GET /art.jpg   current album art of the source app (JPEG, at most 400 px), or 404.
 *                 Callers add ?v=<hash> so each picture gets its own URL; the query is ignored.
 *  GET /status    JSON snapshot for debugging (built by [statusJson]).
 *
 * Each listener gets its own [ClientStream] with a bounded drop-oldest queue; [broadcast] fans
 * frames out to all of them without blocking the encoder.
 */
class StreamServer(
    port: Int,
    private val statusJson: () -> String,
    private val artJpeg: () -> ByteArray? = { null },
) : NanoHTTPD(port) {

    private val clients = CopyOnWriteArraySet<ClientStream>()
    private val nextId = AtomicInteger(1)
    private val bytesFromClosedClients = AtomicLong()

    val clientCount: Int get() = clients.size
    val totalBytesServed: Long
        get() = bytesFromClosedClients.get() + clients.sumOf { it.bytesSent.get() }

    fun clientsSnapshot(): List<ClientStream> = clients.toList()

    val hls = HlsSegmenter()
    val hlsSegmentsServed = AtomicLong()

    /** Called from the encoder thread with one complete ADTS frame. */
    fun broadcast(frame: ByteArray) {
        for (c in clients) c.offer(frame)
        hls.add(frame)
    }

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri.substringBefore('?')
        Log.d(TAG, "${session.method} $path from ${session.remoteIpAddress}")
        return when (path) {
            "/live.aac" -> liveResponse(session)
            "/live.m3u8" -> playlistResponse()
            "/art.jpg" -> artResponse()
            "/status" -> newFixedLengthResponse(Response.Status.OK, "application/json", statusJson())
                .withCommonHeaders()
            "/" -> newFixedLengthResponse(
                Response.Status.OK, "text/plain",
                "Tin Can\n\n/live.aac  live AAC (ADTS) stream\n/live.m3u8 live HLS (packed AAC)\n/art.jpg   album art\n/status    JSON status\n",
            )
            else -> HlsSegmenter.parseSegmentName(path.removePrefix("/"))?.let(::segmentResponse)
                ?: newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found\n")
        }
    }

    private fun playlistResponse(): Response {
        val text = hls.playlist()
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "No segments yet\n")
                .withCommonHeaders()
        return newFixedLengthResponse(Response.Status.OK, "application/vnd.apple.mpegurl", text).withCommonHeaders()
    }

    private fun segmentResponse(sequence: Long): Response {
        val bytes = hls.segment(sequence)
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Gone\n").withCommonHeaders()
        hlsSegmentsServed.incrementAndGet()
        return newFixedLengthResponse(Response.Status.OK, "audio/aac", bytes.inputStream(), bytes.size.toLong())
            .withCommonHeaders()
    }

    private fun liveResponse(session: IHTTPSession): Response {
        val client = addClient(session.remoteIpAddress ?: "?")
        Log.i(TAG, "client #${client.id} (${client.remote}) joined, ua=${session.headers["user-agent"]}")
        return newChunkedResponse(Response.Status.OK, "audio/aac", client).withCommonHeaders()
    }

    /**
     * A new listener starts at the LIVE EDGE: its queue starts empty and only receives frames
     * broadcast after it joined, so there is no backlog to replay. The receiver relies on this
     * when it reconnects on play (instant resume without old audio).
     */
    internal fun addClient(remote: String): ClientStream {
        val client = ClientStream(
            id = nextId.getAndIncrement(),
            remote = remote,
            capacityFrames = CLIENT_QUEUE_FRAMES,
        ) { closed ->
            if (clients.remove(closed)) {
                bytesFromClosedClients.addAndGet(closed.bytesSent.get())
                Log.i(TAG, "client #${closed.id} (${closed.remote}) left: " +
                    "${closed.bytesSent.get()} bytes, ${closed.framesDropped.get()} frames dropped")
            }
        }
        clients.add(client)
        return client
    }

    private fun artResponse(): Response {
        val jpeg = artJpeg()
            ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "No art\n").withCommonHeaders()
        return newFixedLengthResponse(Response.Status.OK, "image/jpeg", jpeg.inputStream(), jpeg.size.toLong())
            .withCommonHeaders()
    }

    private fun Response.withCommonHeaders(): Response = apply {
        addHeader("Cache-Control", "no-cache, no-store")
        addHeader("Access-Control-Allow-Origin", "*")
    }

    override fun stop() {
        super.stop()
        clients.toList().forEach { it.close() }
    }

    companion object {
        private const val TAG = "TinCan.Server"
        /** ~5.3 s of audio at 48 kHz (1024 samples per AAC frame). */
        const val CLIENT_QUEUE_FRAMES = 250
    }
}
