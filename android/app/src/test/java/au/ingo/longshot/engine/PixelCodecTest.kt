package au.ingo.longshot.engine

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PixelCodecTest {
    @Test
    fun rleRoundTrips() {
        val rnd = Random(42)
        val cases = listOf(
            ByteArray(0),
            ByteArray(1) { 7 },
            ByteArray(500) { 0 },
            ByteArray(1000) { rnd.nextInt().toByte() },
            ByteArray(1000) { if (it % 300 < 150) 0xff.toByte() else rnd.nextInt(4).toByte() },
        )
        for (c in cases) {
            val enc = Rle.encode(c)
            assertArrayEquals(c, Rle.decode(enc, c.size))
        }
    }

    @Test
    fun rleCompressesRuns() {
        val data = ByteArray(4000) { 0 }
        assertTrue(Rle.encode(data).size < 70)
    }

    @Test
    fun oneBitPacksLsbFirstWhiteIsOne() {
        val w = 10
        val h = 1
        val px = IntArray(w) { if (it == 0 || it == 9) 0xffffffff.toInt() else 0xff000000.toInt() }
        val out = PixelCodec.encode1Bit(px, w, h, 100)
        assertEquals(2, out.size)
        assertEquals(1, out[0].toInt() and 0xff)
        assertEquals(2, out[1].toInt() and 0xff)
    }

    @Test
    fun midGreyDithersToRoughlyHalf() {
        val w = 64
        val h = 64
        val px = IntArray(w * h) { 0xff808080.toInt() }
        val out = PixelCodec.encode1Bit(px, w, h, 100)
        val ones = out.sumOf { Integer.bitCount(it.toInt() and 0xff) }
        assertTrue("ones=$ones", ones in (w * h * 35 / 100)..(w * h * 65 / 100))
    }

    @Test
    fun eightBitQuantises() {
        val px = intArrayOf(0xffff0000.toInt(), 0xff00ff00.toInt(), 0xff0000ff.toInt(), 0xffffffff.toInt(), 0xff000000.toInt())
        val out = PixelCodec.encode8Bit(px, 5, 1, 100).map { it.toInt() and 0xff }
        assertEquals(listOf(0xF0, 0xCC, 0xC3, 0xFF, 0xC0), out)
    }

    @Test
    fun contrastStretchesAroundMidGrey() {
        assertEquals(128, PixelCodec.applyContrast(128, 200))
        assertEquals(255, PixelCodec.applyContrast(200, 200))
        assertEquals(0, PixelCodec.applyContrast(50, 200))
        assertEquals(100, PixelCodec.applyContrast(100, 100))
    }
}
