package au.ingo.longshot.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import au.ingo.longshot.pebble.Protocol

/** What the watch told us about its screen in its hello message. */
data class WatchInfo(
    val width: Int,
    val height: Int,
    val color: Boolean,
    val round: Boolean,
    val inboxSize: Int,
    val platform: String,
)

class EncodedFrame(
    val width: Int,
    val height: Int,
    val format: Int,
    /** RLE-compressed pixel data. */
    val data: ByteArray,
)

object FrameEncoder {

    /**
     * Crop [src] to [crop], rotate clockwise by [rotationCw] degrees, fit (letterbox) into the watch
     * resolution, apply contrast, then encode as 1-bit Atkinson-dithered or Pebble 64-colour, and RLE it.
     */
    fun encode(src: Bitmap, crop: Rect, rotationCw: Int, watch: WatchInfo, oneBit: Boolean, contrast: Int): EncodedFrame {
        val safeCrop = Rect(crop).apply {
            if (!intersect(0, 0, src.width, src.height) || width() < 4 || height() < 4) set(0, 0, src.width, src.height)
        }
        // Crop + rotate in one step.
        val m = Matrix().apply { postRotate(rotationCw.toFloat()) }
        var img = Bitmap.createBitmap(src, safeCrop.left, safeCrop.top, safeCrop.width(), safeCrop.height(), m, true)

        val w = watch.width
        val h = watch.height
        val targetWidth = img.width * minOf(w.toFloat() / img.width, h.toFloat() / img.height)
        // Downscale in halving steps first so fine detail averages out instead of aliasing.
        while (img.width > 2 * targetWidth && img.width >= 4 && img.height >= 4) {
            val half = Bitmap.createScaledBitmap(img, img.width / 2, img.height / 2, true)
            if (img !== src) img.recycle()
            img = half
        }
        val finalScale = minOf(w.toFloat() / img.width, h.toFloat() / img.height)
        val dw = img.width * finalScale
        val dh = img.height * finalScale
        val out = createBitmap(w, h)
        Canvas(out).apply {
            drawColor(Color.BLACK)
            val dst = RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f)
            drawBitmap(img, null, dst, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        if (img !== src) img.recycle()

        val pixels = IntArray(w * h)
        out.getPixels(pixels, 0, w, 0, 0, w, h)
        out.recycle()

        val useColor = watch.color && !oneBit
        val raw = if (useColor) PixelCodec.encode8Bit(pixels, w, h, contrast) else PixelCodec.encode1Bit(pixels, w, h, contrast)
        return EncodedFrame(w, h, if (useColor) Protocol.FORMAT_8BIT else Protocol.FORMAT_1BIT, Rle.encode(raw))
    }
}
