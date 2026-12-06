package com.mattgeorge.tincan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class AdtsTest {

    private fun hex(bytes: ByteArray) = bytes.joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

    @Test
    fun `48k stereo AAC-LC header matches hand-computed bytes`() {
        // payload 100 -> frame_length 107 (0x6B)
        val h = Adts.header(payloadLength = 100, sampleRate = 48_000, channelConfig = 2)
        assertEquals("FF F1 4C 80 0D 7F FC", hex(h))
    }

    @Test
    fun `header is always seven bytes`() {
        assertEquals(7, Adts.header(0).size)
        assertEquals(7, Adts.header(Adts.MAX_FRAME_LENGTH - 7).size)
    }

    @Test
    fun `fields round-trip through a bit-level parse`() {
        for (payload in listOf(0, 1, 255, 256, 371, 768, 2048, 8000)) {
            for ((rate, channels) in listOf(48_000 to 2, 44_100 to 2, 48_000 to 1, 22_050 to 6)) {
                val h = Adts.header(payload, rate, channels)
                val p = parse(h)
                assertEquals("sync", 0xFFF, p.sync)
                assertEquals("mpeg id", 0, p.id)
                assertEquals("layer", 0, p.layer)
                assertEquals("protection_absent", 1, p.protectionAbsent)
                assertEquals("profile (AOT-1)", 1, p.profile)
                assertEquals("sf index", Adts.sampleRateIndex(rate), p.sfIndex)
                assertEquals("channels", channels, p.channelConfig)
                assertEquals("frame length", payload + 7, p.frameLength)
                assertEquals("buffer fullness", 0x7FF, p.bufferFullness)
                assertEquals("raw blocks", 0, p.rawBlocks)
            }
        }
    }

    @Test
    fun `largest frame fits in 13 bits`() {
        val p = parse(Adts.header(Adts.MAX_FRAME_LENGTH - 7))
        assertEquals(0x1FFF, p.frameLength)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `oversized frame is rejected`() {
        Adts.header(Adts.MAX_FRAME_LENGTH - 6)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `negative payload is rejected`() {
        Adts.header(-1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `unsupported sample rate is rejected`() {
        Adts.header(10, sampleRate = 47_999)
    }

    @Test
    fun `sample rate index table`() {
        assertEquals(3, Adts.sampleRateIndex(48_000))
        assertEquals(4, Adts.sampleRateIndex(44_100))
        assertEquals(0, Adts.sampleRateIndex(96_000))
        assertEquals(11, Adts.sampleRateIndex(8_000))
    }

    @Test
    fun `frame prepends header to payload`() {
        val payload = byteArrayOf(1, 2, 3)
        val f = Adts.frame(payload)
        assertEquals(10, f.size)
        assertArrayEquals(Adts.header(3), f.copyOfRange(0, 7))
        assertArrayEquals(payload, f.copyOfRange(7, 10))
    }

    private data class Parsed(
        val sync: Int, val id: Int, val layer: Int, val protectionAbsent: Int,
        val profile: Int, val sfIndex: Int, val channelConfig: Int,
        val frameLength: Int, val bufferFullness: Int, val rawBlocks: Int,
    )

    /** Independent bit reader so the test doesn't reuse the builder's shift logic. */
    private fun parse(h: ByteArray): Parsed {
        var bitPos = 0
        fun bits(n: Int): Int {
            var v = 0
            repeat(n) {
                val byte = h[bitPos / 8].toInt() and 0xFF
                val bit = (byte shr (7 - bitPos % 8)) and 1
                v = (v shl 1) or bit
                bitPos++
            }
            return v
        }
        val sync = bits(12); val id = bits(1); val layer = bits(2); val pa = bits(1)
        val profile = bits(2); val sf = bits(4); bits(1); val ch = bits(3)
        bits(4) // original, home, copyright id bit, copyright id start
        val len = bits(13); val fullness = bits(11); val raw = bits(2)
        assertEquals(56, bitPos)
        return Parsed(sync, id, layer, pa, profile, sf, ch, len, fullness, raw)
    }
}
