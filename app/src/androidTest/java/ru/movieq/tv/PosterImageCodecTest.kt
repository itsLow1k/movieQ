package ru.movieq.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test
import ru.movieq.tv.data.poster.PosterImageCodec

class PosterImageCodecTest {
    @Test fun detailedArtworkBecomesASmallProportionalWebpThumbnail() {
        val bitmap = Bitmap.createBitmap(1000, 1500, Bitmap.Config.ARGB_8888)
        val random = Random(42)
        val pixels = IntArray(1000 * 1500) { random.nextInt() or (0xff shl 24) }
        bitmap.setPixels(pixels, 0, 1000, 0, 0, 1000, 1500)
        val source = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }.toByteArray()
        bitmap.recycle()
        val compact = PosterImageCodec.compact(source)
        val decoded = BitmapFactory.decodeByteArray(compact, 0, compact.size)!!
        try {
            assertTrue(compact.size <= PosterImageCodec.MAX_BYTES)
            assertTrue("Thumbnail should be much smaller than the original", compact.size < source.size / 10)
            assertEquals(208, decoded.width)
            assertEquals(312, decoded.height)
            assertEquals(2.0 / 3, decoded.width.toDouble() / decoded.height, .01)
            assertEquals("RIFF", compact.copyOfRange(0, 4).toString(Charsets.US_ASCII))
        } finally { decoded.recycle() }
    }

    @Test fun smallImagesAreNotUpscaledAndInvalidInputIsRejected() {
        val bitmap = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
        val source = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        bitmap.recycle()
        val compact = PosterImageCodec.compact(source)
        val decoded = PosterImageCodec.decode(compact)
        assertEquals(40, decoded.width); assertEquals(60, decoded.height)
        decoded.recycle()
        try { PosterImageCodec.compact(byteArrayOf(1, 2)); fail("Invalid image accepted") }
        catch (_: java.io.IOException) { }
    }
}
