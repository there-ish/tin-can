package com.mattgeorge.tincan

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream

/**
 * One track's album art, ready to use everywhere:
 *  - [bitmap]: at most 400 px (phone card, Tin Can's own media session),
 *  - [jpeg] / [hash]: served at /art.jpg?v=<hash> (Cast media metadata, Google Home, Nest Hub),
 *  - [dataUrl]: under ~48 KB for the receiver's own UI (null if even the smallest step didn't fit).
 */
class AlbumArt(
    val bitmap: Bitmap,
    val jpeg: ByteArray,
    val hash: String,
    val dataUrl: String?,
) {
    companion object {
        /** Scale and encode [source]. Slow-ish (tens of ms): call off the main thread. */
        fun from(source: Bitmap): AlbumArt {
            val soft = softwareCopy(source)
            val (w, h) = ArtSizing.scaledSize(soft.width, soft.height)
            val scaled = scale(soft, w, h)
            val jpeg = compress(scaled, ArtSizing.SERVED_QUALITY)
            val dataUrl = ArtSizing.fitDataUrl({ dim, quality ->
                val (dw, dh) = ArtSizing.scaledSize(scaled.width, scaled.height, dim)
                compress(scale(scaled, dw, dh), quality)
            })
            return AlbumArt(scaled, jpeg, ArtSizing.hash(jpeg), dataUrl)
        }

        /**
         * Cheap identity for a bitmap (size plus a 16 x 16 grid of pixels), so the same art sent
         * again with new metadata isn't re-encoded.
         */
        fun fingerprint(source: Bitmap): Long {
            val b = softwareCopy(source)
            var h = 1125899906842597L
            h = 31 * h + b.width
            h = 31 * h + b.height
            for (y in 0 until 16) for (x in 0 until 16) {
                h = 31 * h + b.getPixel(x * (b.width - 1) / 15, y * (b.height - 1) / 15)
            }
            return h
        }

        /** Hardware bitmaps can't be read or drawn into a software canvas. */
        private fun softwareCopy(b: Bitmap): Bitmap =
            if (b.config == Bitmap.Config.HARDWARE || b.config == null) b.copy(Bitmap.Config.ARGB_8888, false) else b

        private fun scale(b: Bitmap, w: Int, h: Int): Bitmap =
            if (b.width == w && b.height == h) b else Bitmap.createScaledBitmap(b, w, h, true)

        private fun compress(b: Bitmap, quality: Int): ByteArray =
            ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }
}
