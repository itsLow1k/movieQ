package ru.movieq.tv.data.poster

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.min
import kotlin.math.roundToInt

/** Small, proportional thumbnails, never original full-size artwork in the persistent cache. */
internal object PosterImageCodec {
    const val WIDTH = 208
    const val HEIGHT = 312
    const val MAX_BYTES = 48 * 1024

    fun decode(bytes: ByteArray, width: Int = WIDTH, height: Int = HEIGHT): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..12000 || bounds.outHeight !in 1..12000 ||
            bounds.outWidth.toLong() * bounds.outHeight > 40_000_000) throw IOException("Invalid poster image")
        var sample = 1
        while (bounds.outWidth / sample > width * 2 || bounds.outHeight / sample > height * 2) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw IOException("Invalid poster image")
        return scaledToFit(bitmap, width, height).also { if (it !== bitmap) bitmap.recycle() }
    }

    private fun scaledToFit(bitmap: Bitmap, width: Int, height: Int): Bitmap {
        val ratio = min(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
        if (ratio >= 1f) return bitmap
        return Bitmap.createScaledBitmap(bitmap, (bitmap.width * ratio).roundToInt().coerceAtLeast(1),
            (bitmap.height * ratio).roundToInt().coerceAtLeast(1), true)
    }

    fun compact(bytes: ByteArray): ByteArray {
        val decoded = decode(bytes)
        return try { compactBitmap(decoded) } finally { decoded.recycle() }
    }

    /** The caller can keep showing the original on screen. */
    @Suppress("DEPRECATION") // WEBP_LOSSY was introduced in API 30; WEBP is its lossy predecessor.
    fun compactBitmap(source: Bitmap): ByteArray {
        var bitmap = scaledToFit(source, WIDTH, HEIGHT)
        try {
            val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
            for (quality in listOf(75, 60, 45)) {
                val output = ByteArrayOutputStream()
                if (!bitmap.compress(format, quality, output)) throw IOException("Cannot encode poster")
                if (output.size() <= MAX_BYTES) return output.toByteArray()
            }
            val smaller = Bitmap.createScaledBitmap(bitmap, (bitmap.width / 2).coerceAtLeast(1), (bitmap.height / 2).coerceAtLeast(1), true)
            if (smaller !== bitmap && bitmap !== source) bitmap.recycle()
            bitmap = smaller
            val output = ByteArrayOutputStream()
            if (!bitmap.compress(format, 60, output) || output.size() > MAX_BYTES) throw IOException("Poster thumbnail too large")
            return output.toByteArray()
        } finally { if (bitmap !== source) bitmap.recycle() }
    }
}
