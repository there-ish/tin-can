package com.mattgeorge.tincan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** The server is never started here: addClient/broadcast don't need a socket. */
class StreamServerTest {

    private fun frame(tag: Int) = ByteArray(4) { tag.toByte() }

    @Test
    fun `a new client starts at the live edge with no backlog`() {
        val server = StreamServer(0, { "{}" })
        val early = server.addClient("early")
        for (i in 1..10) server.broadcast(frame(i)) // audio from before the receiver reconnects

        val late = server.addClient("late")
        assertEquals(0, late.queuedFrames)

        server.broadcast(frame(11))
        val buf = ByteArray(64)
        val n = late.read(buf, 0, buf.size)
        assertArrayEquals(frame(11), buf.copyOf(n))

        assertEquals(11, early.queuedFrames) // the old connection still has its backlog
        assertEquals(2, server.clientCount)
    }

    @Test
    fun `closing a client removes it`() {
        val server = StreamServer(0, { "{}" })
        val c = server.addClient("x")
        c.close()
        assertEquals(0, server.clientCount)
    }
}
