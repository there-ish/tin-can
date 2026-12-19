package com.thereish.tincan

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsSegmenterTest {
    private fun frame(i: Int) = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), i.toByte())

    @Test fun noPlaylistUntilFirstSegmentIsComplete() {
        val h = HlsSegmenter(framesPerSegment = 3, windowSegments = 2)
        h.add(frame(0)); h.add(frame(1))
        assertNull(h.playlist())
        h.add(frame(2))
        assertNotNull(h.playlist())
    }

    @Test fun playlistSlidesWithMediaSequence() {
        val h = HlsSegmenter(framesPerSegment = 2, windowSegments = 3)
        repeat(2 * 5 + 1) { h.add(frame(it)) } // 5 complete segments + 1 frame
        val p = h.playlist()!!
        assertTrue(p, p.startsWith("#EXTM3U\n#EXT-X-VERSION:3\n"))
        assertTrue(p, p.contains("#EXT-X-TARGETDURATION:1\n"))
        assertTrue(p, p.contains("#EXT-X-MEDIA-SEQUENCE:2\n"))
        assertEquals(listOf("seg2.aac", "seg3.aac", "seg4.aac"), p.lines().filter { it.startsWith("seg") })
        assertTrue(p, p.contains("#EXTINF:0.04267,\n")) // 2 * 1024 / 48000
    }

    @Test fun segmentIsId3TimestampThenFrames() {
        val h = HlsSegmenter(framesPerSegment = 2, windowSegments = 3)
        repeat(4) { h.add(frame(it)) }
        val seg1 = h.segment(1)!!
        val id3 = HlsSegmenter.id3Timestamp(2 * 1024.0 / 48_000)
        assertArrayEquals(id3, seg1.copyOfRange(0, id3.size))
        assertArrayEquals(frame(2) + frame(3), seg1.copyOfRange(id3.size, seg1.size))
        assertNull(h.segment(2)) // not complete yet
    }

    @Test fun id3TagLayout() {
        val tag = HlsSegmenter.id3Timestamp(1.0) // 90000 ticks
        assertEquals("ID3", String(tag, 0, 3, Charsets.ISO_8859_1))
        assertEquals(4, tag[3].toInt())
        assertEquals(tag.size - 10, tag[9].toInt()) // syncsafe size (small)
        assertEquals("PRIV", String(tag, 10, 4, Charsets.ISO_8859_1))
        val ts = tag.copyOfRange(tag.size - 8, tag.size)
        val v = ts.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }
        assertEquals(90_000L, v)
    }

    @Test fun oldSegmentsAreDropped() {
        val h = HlsSegmenter(framesPerSegment = 1, windowSegments = 2)
        repeat(20) { h.add(frame(it)) }
        assertNull(h.segment(0))
        assertNotNull(h.segment(19))
    }

    @Test fun producedSecondsCountsAllFrames() {
        val h = HlsSegmenter(framesPerSegment = 47)
        repeat(94) { h.add(frame(it)) }
        assertEquals(94 * 1024.0 / 48_000, h.producedSeconds, 1e-9)
    }

    @Test fun parsesSegmentNames() {
        assertEquals(12L, HlsSegmenter.parseSegmentName("seg12.aac"))
        assertNull(HlsSegmenter.parseSegmentName("live.aac"))
        assertNull(HlsSegmenter.parseSegmentName("segx.aac"))
    }
}
