package com.thereish.tincan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClientStreamTest {

    private fun frame(tag: Int, size: Int = 4) = ByteArray(size) { tag.toByte() }

    @Test
    fun `full queue drops the oldest frames, not the newest`() {
        val c = ClientStream(1, "test", capacityFrames = 3)
        for (i in 1..5) c.offer(frame(i))
        assertEquals(2, c.framesDropped.get())
        assertEquals(3, c.framesInStream.get())
        assertEquals(3, c.queuedFrames)

        val buf = ByteArray(100)
        val n = c.read(buf, 0, buf.size)
        assertEquals(12, n)
        assertArrayEquals(frame(3) + frame(4) + frame(5), buf.copyOf(n))
        assertEquals(12L, c.bytesSent.get())
    }

    @Test
    fun `small reads split a frame and resume where they left off`() {
        val c = ClientStream(1, "test", capacityFrames = 4)
        c.offer(byteArrayOf(1, 2, 3, 4, 5))
        c.offer(byteArrayOf(6, 7))
        val buf = ByteArray(3)
        assertEquals(3, c.read(buf, 0, 3)); assertArrayEquals(byteArrayOf(1, 2, 3), buf)
        assertEquals(3, c.read(buf, 0, 3)); assertArrayEquals(byteArrayOf(4, 5, 6), buf)
        assertEquals(1, c.read(buf, 0, 3)); assertEquals(7, buf[0].toInt())
    }

    @Test
    fun `read returns -1 after close and close notifies once`() {
        var closes = 0
        val c = ClientStream(1, "test", capacityFrames = 2) { closes++ }
        c.offer(frame(1))
        c.close()
        c.close()
        assertEquals(1, closes)
        assertEquals(-1, c.read(ByteArray(8), 0, 8))
        assertTrue(c.isClosed)
    }

    @Test
    fun `offer after close is ignored`() {
        val c = ClientStream(1, "test", capacityFrames = 2)
        c.close()
        c.offer(frame(1))
        assertEquals(0, c.queuedFrames)
    }

    @Test
    fun `blocked reader wakes when a frame arrives`() {
        val c = ClientStream(1, "test", capacityFrames = 2)
        val producer = Thread { Thread.sleep(100); c.offer(frame(9, 3)) }
        producer.start()
        val buf = ByteArray(10)
        val n = c.read(buf, 0, buf.size)
        producer.join()
        assertEquals(3, n)
        assertEquals(9, buf[0].toInt())
    }

    @Test
    fun `blocked reader is released by close`() {
        val c = ClientStream(1, "test", capacityFrames = 2)
        val closer = Thread { Thread.sleep(100); c.close() }
        closer.start()
        assertEquals(-1, c.read(ByteArray(10), 0, 10))
        closer.join()
    }
}
