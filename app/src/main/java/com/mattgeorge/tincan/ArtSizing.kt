package com.mattgeorge.tincan

import java.util.Base64
import java.util.zip.CRC32

/**
 * Album art sizing rules, kept free of Android types so they can be unit tested.
 *
 *  - The art served at /art.jpg is at most [MAX_DIM] px on its longest side, JPEG [SERVED_QUALITY].
 *  - The copy sent to the receiver over the Cast message channel is a base64 data URL of at most
 *    [DATA_URL_MAX_CHARS] characters (Cast messages are capped at 64 KB). [fitDataUrl] walks
 *    [DATA_URL_STEPS] (lower quality first, then smaller sizes) until one fits.
 */
object ArtSizing {
    const val MAX_DIM = 400
    const val SERVED_QUALITY = 85
    const val DATA_URL_MAX_CHARS = 48 * 1024
    const val DATA_URL_PREFIX = "data:image/jpeg;base64,"

    /** (longest side in px, JPEG quality), tried in order. */
    val DATA_URL_STEPS: List<Pair<Int, Int>> = listOf(
        400 to 80, 400 to 65, 400 to 50, 320 to 50, 256 to 45, 200 to 40, 160 to 35, 120 to 30,
    )

    /** Size that fits in [maxDim] x [maxDim], keeping the aspect ratio. Never upscales. */
    fun scaledSize(width: Int, height: Int, maxDim: Int = MAX_DIM): Pair<Int, Int> {
        require(width > 0 && height > 0 && maxDim > 0)
        val longest = maxOf(width, height)
        if (longest <= maxDim) return width to height
        val scale = maxDim.toDouble() / longest
        return maxOf(1, Math.round(width * scale).toInt()) to maxOf(1, Math.round(height * scale).toInt())
    }

    /** Length of the data URL for [jpegBytes] bytes of JPEG. */
    fun dataUrlLength(jpegBytes: Int): Int = DATA_URL_PREFIX.length + 4 * ((jpegBytes + 2) / 3)

    fun toDataUrl(jpeg: ByteArray): String = DATA_URL_PREFIX + Base64.getEncoder().encodeToString(jpeg)

    /**
     * The first step whose JPEG fits as a data URL under [maxChars], or null if none does.
     * [encode] gets (longest side, quality) and returns JPEG bytes.
     */
    fun fitDataUrl(
        encode: (maxDim: Int, quality: Int) -> ByteArray,
        maxChars: Int = DATA_URL_MAX_CHARS,
        steps: List<Pair<Int, Int>> = DATA_URL_STEPS,
    ): String? {
        for ((dim, quality) in steps) {
            val jpeg = encode(dim, quality)
            if (dataUrlLength(jpeg.size) <= maxChars) return toDataUrl(jpeg)
        }
        return null
    }

    /** Short cache-busting tag for /art.jpg?v=... */
    fun hash(bytes: ByteArray): String =
        CRC32().apply { update(bytes) }.value.toString(16).padStart(8, '0')
}
