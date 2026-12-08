package com.mattgeorge.tincan

import android.util.Log
import fi.iki.elonen.NanoHTTPD
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Tiny HTTP server for the live stream.
 *
 *  GET /live.aac  endless chunked `audio/aac` (ADTS) response, no Content-Length.
 *  GET /status    JSON snapshot for debugging (built by [statusJson]).
 *
 * Each listener gets its own [ClientStream] with a bounded drop-oldest queue; [broadcast] fans
 * frames out to all of them without blocking the encoder.
 */
class StreamServer(
    port: Int,
    private val statusJson: () -> String,
) : NanoHTTPD(port) {

    private val clients = CopyOnWriteArraySet<ClientStream>()
    private val nextId = AtomicInteger(1)
    private val bytesFromClosedClients = AtomicLong()

    val clientCount: Int get() = clients.size
    val totalBytesServed: Long
        get() = bytesFromClosedClients.get() + clients.sumOf { it.bytesSent.get() }

    fun clientsSnapshot(): List<ClientStream> = clients.toList()

    /** Called from the encoder thread with one complete ADTS frame. */
    fun broadcast(frame: ByteArray) {
        for (c in clients) c.offer(frame)
    }

    override fun serve(session: IHTTPSession): Response {
        val path = session.uri.substringBefore('?')
        Log.d(TAG, "${session.method} $path from ${session.remoteIpAddress}")
        return when (path) {
            "/live.aac" -> liveResponse(session)
            "/status" -> newFixedLengthResponse(Response.Status.OK, "application/json", statusJson())
                .withCommonHeaders()
            "/" -> newFixedLengthResponse(
                Response.Status.OK, "text/plain",
                "Tin Can\n\n/live.aac  live AAC (ADTS) stream\n/status    JSON status\n",
            )
            else -> newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found\n")
        }
    }

    private fun liveResponse(session: IHTTPSession): Response {
        val client = ClientStream(
            id = nextId.getAndIncrement(),
            remote = session.remoteIpAddress ?: "?",
            capacityFrames = CLIENT_QUEUE_FRAMES,
        ) { closed ->
            if (clients.remove(closed)) {
                bytesFromClosedClients.addAndGet(closed.bytesSent.get())
                Log.i(TAG, "client #${closed.id} (${closed.remote}) left: " +
                    "${closed.bytesSent.get()} bytes, ${closed.framesDropped.get()} frames dropped")
            }
        }
        clients.add(client)
        Log.i(TAG, "client #${client.id} (${client.remote}) joined, ua=${session.headers["user-agent"]}")
        return newChunkedResponse(Response.Status.OK, "audio/aac", client).withCommonHeaders()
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
