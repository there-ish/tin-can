package com.mattgeorge.tincan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Random
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

class ArtSizingTest {

    // ---- downscaling ----

    @Test
    fun `square art is scaled down to 400`() {
        assertEquals(400 to 400, ArtSizing.scaledSize(1200, 1200))
    }

    @Test
    fun `landscape and portrait keep their aspect ratio`() {
        assertEquals(400 to 225, ArtSizing.scaledSize(1920, 1080))
        assertEquals(300 to 400, ArtSizing.scaledSize(600, 800))
    }

    @Test
    fun `small art is never upscaled`() {
        assertEquals(120 to 90, ArtSizing.scaledSize(120, 90))
        assertEquals(400 to 400, ArtSizing.scaledSize(400, 400))
    }

    @Test
    fun `extreme aspect ratios keep at least one pixel`() {
        assertEquals(400 to 1, ArtSizing.scaledSize(10_000, 2))
    }

    @Test
    fun `custom limit is respected`() {
        assertEquals(200 to 100, ArtSizing.scaledSize(400, 200, maxDim = 200))
    }

    // ---- data URL size cap ----

    @Test
    fun `data URL length matches the real encoding`() {
        for (n in listOf(0, 1, 2, 3, 4, 1000, 36_000)) {
            val url = ArtSizing.toDataUrl(ByteArray(n))
            assertEquals("n=$n", url.length, ArtSizing.dataUrlLength(n))
            assertTrue(url.startsWith("data:image/jpeg;base64,"))
        }
    }

    @Test
    fun `first step that fits wins`() {
        val tried = mutableListOf<Pair<Int, Int>>()
        // Fake encoder: size grows with quality and area.
        val url = ArtSizing.fitDataUrl({ dim, q ->
            tried += dim to q
            ByteArray(dim * dim * q / 200)
        })
        assertNotNull(url)
        assertTrue(url!!.length <= ArtSizing.DATA_URL_MAX_CHARS)
        // 400x400 at 80/65/50 are 64000/52000/40000 bytes: too big. 320@50 = 25600 bytes fits.
        assertEquals(listOf(400 to 80, 400 to 65, 400 to 50, 320 to 50), tried)
    }

    @Test
    fun `small art fits on the first try`() {
        var calls = 0
        val url = ArtSizing.fitDataUrl({ _, _ -> calls++; ByteArray(5_000) })
        assertNotNull(url)
        assertEquals(1, calls)
    }

    @Test
    fun `nothing fits gives null`() {
        assertNull(ArtSizing.fitDataUrl({ _, _ -> ByteArray(100_000) }))
    }

    @Test
    fun `cap is inclusive and exact`() {
        val cap = ArtSizing.dataUrlLength(3000)
        assertNotNull(ArtSizing.fitDataUrl({ _, _ -> ByteArray(3000) }, maxChars = cap))
        assertNull(ArtSizing.fitDataUrl({ _, _ -> ByteArray(3001) }, maxChars = cap))
    }

    /** Worst case for JPEG: random noise at 400 px. Real encoder, real sizes. */
    @Test
    fun `noisy 400px art is shrunk until it fits under 48 KB`() {
        val rnd = Random(42)
        val noise = BufferedImage(400, 400, BufferedImage.TYPE_INT_RGB).apply {
            for (y in 0 until height) for (x in 0 until width) setRGB(x, y, rnd.nextInt(0xFFFFFF))
        }
        val first = jpeg(noise, 400, ArtSizing.DATA_URL_STEPS[0].second)
        assertTrue("noise should be too big at full size", ArtSizing.dataUrlLength(first.size) > ArtSizing.DATA_URL_MAX_CHARS)

        val url = ArtSizing.fitDataUrl({ dim, q -> jpeg(noise, dim, q) })
        assertNotNull(url)
        assertTrue(url!!.length <= ArtSizing.DATA_URL_MAX_CHARS)
        val decoded = ImageIO.read(Base64.getDecoder().decode(url.removePrefix(ArtSizing.DATA_URL_PREFIX)).inputStream())
        assertNotNull("data URL should hold a valid JPEG", decoded)
        assertTrue(decoded.width <= 400)
    }

    @Test
    fun `typical flat art keeps full size and good quality`() {
        val flat = BufferedImage(400, 400, BufferedImage.TYPE_INT_RGB).apply {
            val g = createGraphics()
            g.color = java.awt.Color(30, 60, 120); g.fillRect(0, 0, 400, 400)
            g.color = java.awt.Color(240, 200, 40); g.fillOval(80, 80, 240, 240)
            g.dispose()
        }
        var used: Pair<Int, Int>? = null
        val url = ArtSizing.fitDataUrl({ dim, q -> used = dim to q; jpeg(flat, dim, q) })
        assertNotNull(url)
        assertEquals(ArtSizing.DATA_URL_STEPS[0], used)
    }

    @Test
    fun `hash is stable and short`() {
        val a = ArtSizing.hash(byteArrayOf(1, 2, 3))
        assertEquals(a, ArtSizing.hash(byteArrayOf(1, 2, 3)))
        assertEquals(8, a.length)
        assertTrue(a != ArtSizing.hash(byteArrayOf(1, 2, 4)))
    }

    private fun jpeg(src: BufferedImage, maxDim: Int, quality: Int): ByteArray {
        val (w, h) = ArtSizing.scaledSize(src.width, src.height, maxDim)
        val img = if (w == src.width) src else BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).apply {
            val g = createGraphics(); g.drawImage(src, 0, 0, w, h, null); g.dispose()
        }
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val params = writer.defaultWriteParam.apply {
            compressionMode = ImageWriteParam.MODE_EXPLICIT
            compressionQuality = quality / 100f
        }
        val out = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(out).use { ios ->
            writer.output = ios
            writer.write(null, IIOImage(img, null, null), params)
        }
        writer.dispose()
        return out.toByteArray()
    }
}
