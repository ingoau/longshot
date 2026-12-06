package au.ingo.longshot.engine

import java.io.ByteArrayOutputStream

/**
 * Pure (Android-free) pixel encoding for the watch, so it can be unit tested.
 * Input pixels are ARGB ints, row-major.
 */
object PixelCodec {

    fun applyContrast(v: Int, contrastPercent: Int): Int {
        if (contrastPercent == 100) return v
        val f = contrastPercent / 100f
        return ((v - 128) * f + 128).toInt().coerceIn(0, 255)
    }

    fun luminance(argb: Int): Int {
        val r = (argb shr 16) and 0xff
        val g = (argb shr 8) and 0xff
        val b = argb and 0xff
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    /**
     * 1-bit Atkinson dither. Output rows are ceil(w/8) bytes, LSB = leftmost pixel, 1 = white
     * (Pebble GBitmapFormat1Bit bit order).
     */
    fun encode1Bit(pixels: IntArray, w: Int, h: Int, contrastPercent: Int): ByteArray {
        val lum = FloatArray(w * h) { applyContrast(luminance(pixels[it]), contrastPercent).toFloat() }
        val stride = (w + 7) / 8
        val out = ByteArray(stride * h)
        fun spread(x: Int, y: Int, e: Float) {
            if (x in 0 until w && y in 0 until h) lum[y * w + x] += e
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val old = lum[i]
                val white = old >= 128f
                if (white) out[y * stride + x / 8] = (out[y * stride + x / 8].toInt() or (1 shl (x % 8))).toByte()
                val err = (old - (if (white) 255f else 0f)) / 8f
                spread(x + 1, y, err)
                spread(x + 2, y, err)
                spread(x - 1, y + 1, err)
                spread(x, y + 1, err)
                spread(x + 1, y + 1, err)
                spread(x, y + 2, err)
            }
        }
        return out
    }

    private fun quant2(v: Int): Int = ((v + 42) / 85).coerceIn(0, 3)

    /** Pebble 64-colour: one byte per pixel, 0b11rrggbb (GColor8 with full alpha). */
    fun encode8Bit(pixels: IntArray, w: Int, h: Int, contrastPercent: Int): ByteArray {
        val out = ByteArray(w * h)
        for (i in 0 until w * h) {
            val p = pixels[i]
            val r = quant2(applyContrast((p shr 16) and 0xff, contrastPercent))
            val g = quant2(applyContrast((p shr 8) and 0xff, contrastPercent))
            val b = quant2(applyContrast(p and 0xff, contrastPercent))
            out[i] = (0xC0 or (r shl 4) or (g shl 2) or b).toByte()
        }
        return out
    }
}

/**
 * Simple PackBits-style RLE (decoder: pebble/src/c/frame.c).
 *  control c < 128  -> c + 1 literal bytes follow
 *  control c >= 128 -> next byte repeats (c - 125) times (3..130)
 */
object Rle {
    private const val MAX_LITERAL = 128
    private const val MIN_RUN = 3
    private const val MAX_RUN = 130

    fun encode(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(input.size / 2 + 16)
        var i = 0
        val literal = ByteArrayOutputStream()
        fun flushLiteral() {
            val bytes = literal.toByteArray()
            var off = 0
            while (off < bytes.size) {
                val n = minOf(MAX_LITERAL, bytes.size - off)
                out.write(n - 1)
                out.write(bytes, off, n)
                off += n
            }
            literal.reset()
        }
        while (i < input.size) {
            val b = input[i]
            var run = 1
            while (i + run < input.size && input[i + run] == b && run < MAX_RUN) run++
            if (run >= MIN_RUN) {
                flushLiteral()
                out.write(run + 125)
                out.write(b.toInt())
                i += run
            } else {
                literal.write(b.toInt())
                i++
            }
        }
        flushLiteral()
        return out.toByteArray()
    }

    fun decode(input: ByteArray, expectedSize: Int): ByteArray {
        val out = ByteArrayOutputStream(expectedSize)
        var i = 0
        while (i < input.size) {
            val c = input[i++].toInt() and 0xff
            if (c < 128) {
                val n = c + 1
                out.write(input, i, n)
                i += n
            } else {
                val n = c - 125
                val v = input[i++].toInt()
                repeat(n) { out.write(v) }
            }
        }
        return out.toByteArray()
    }
}
