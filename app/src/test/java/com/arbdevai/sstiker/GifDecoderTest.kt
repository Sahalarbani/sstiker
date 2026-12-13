package com.arbdevai.sstiker

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixture GIF dibuat lokal dengan Python PIL 10.2.0 lalu color table-nya dipangkas
 * dari 256 ke entri yang dipakai (header size bits disesuaikan); setiap fixture
 * diverifikasi ulang dengan PIL setelah pemangkasan: n_frames, duration, disposal,
 * loop, dan piksel RGBA hasil compositing PIL identik sebelum/sesudah pangkas.
 * Ekspektasi piksel di bawah diambil dari hasil compositing PIL itu (piksel alpha 0
 * di PIL = 0x00000000 di decoder ini).
 *
 * - A: 4x4, 3 frame penuh merah/biru/kuning, delay 20/5/1 cs, loop NETSCAPE2.0 = 3,
 *   frame 2-3 memakai local color table.
 * - B: 4x4, hijau penuh -> rect 2x2 merah di tengah (disposal 2, indeks transparan)
 *   -> biru di (0,0) sisanya transparan; loop = 0 (selamanya).
 * - B3: sama seperti B tapi frame tengah disposal 3 dan tanpa NETSCAPE2.0.
 * - C: 16x16 interlaced, warna unik per baris, GIF87a tanpa GCE.
 * - D: 64x64 noise 16 warna (seed tetap), interlaced; memaksa LZW code size naik
 *   sampai 12 bit dan dictionary penuh/clear. Checksum dari piksel sumber PIL.
 * - E: 16x16 putih solid (pola string berulang, jalur KwKwK), interlaced.
 */
class GifDecoderTest {

    private fun fixture(base64: String): ByteArray = Base64.getDecoder().decode(base64)

    private val gifA = fixture((
        "R0lGODlhBAAEAIEAAP8AAAAA////AAAAACH/C05FVFNDQVBFMi4wAwEDAAAh+QQEFAAAACwAAAAABAAEAAAICQABCBxIsCCAgAAh" +
        "+QQEBQAAACwAAAAABAAEAIH/AAAAAP///wAAAAAICQADCBxIsGCAgAAh+QQEAQAAACwAAAAABAAEAIH/AAAAAP///wAAAAAICQAF" +
        "CBxIsKCAgAA7"
    ))
    private val gifB = fixture((
        "R0lGODlhBAAEAIEAAADIAP8AAAAA//8A/yH/C05FVFNDQVBFMi4wAwEAAAAh+QQFCgADACwAAAAABAAEAAAICQABCBxIsCCAgAAh" +
        "+QQJCgADACwBAAEAAgACAIEAyAD/AAAAAP//AP8IBgADCAwQEAAh+QQFCgADACwAAAAAAwADAIEAyAD/AAAAAP//AP8ICAAFDBhI" +
        "cGBAADs="
    ))
    private val gifB3 = fixture((
        "R0lGODlhBAAEAIEAAADIAP8AAAAA//8A/yH5BAUKAAMALAAAAAAEAAQAAAgJAAEIHEiwIICAACH5BA0KAAMALAAAAAAEAAQAgQDI" +
        "AP8AAAAA//8A/wgNAAcIFBggAEGDAwcEBAAh+QQFCgADACwAAAAAAwADAIEAyAD/AAAAAP//AP8ICAAFDBhIcGBAADs="
    ))
    private val gifC = fixture((
        "R0lGODdhEAAQAIMAAAD/ABDvJSDfSjDPb0C/lFCvuWCf3nCPA4B/KJBvTaBfcrBPl8A/vNAv4eAfBvAPKywAAAAAEAAQAEAIbwAB" +
        "CBxIsCAABAgTKlyIgIDDhxAjEmBAsaLFiwwEaNzIsaMAAyBDihxpQIHJkyhTKnDAsqXLlw4CyJxJs2aAAThz6tw5oIDPn0CDFjhA" +
        "tKjRowcSKF3KtGmCBVCjSp26oIHVq1izNnjAtavXrw8CAgA7"
    ))
    private val gifD = fixture((
        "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"
    ))
    private val gifE = fixture("R0lGODdhEAAQAIAAAP///wAAACwAAAAAEAAQAEAIHQABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFgQEBADs=")

    @Test
    fun tigaFrameWarnaDelayDanLoop() {
        assertTrue(GifDecoder.isGif(gifA))
        val image = GifDecoder.decode(gifA)
        assertNotNull(image)
        image!!
        assertEquals(4, image.width)
        assertEquals(4, image.height)
        assertEquals(3, image.loopCount)
        assertEquals(3, image.frames.size)
        // delay 20cs -> 200ms, 5cs -> 50ms, 1cs -> 100ms (konvensi browser)
        assertEquals(listOf(200, 50, 100), image.frames.map { it.delayMs })
        assertTrue(image.frames[0].pixels.all { it == 0xFFFF0000.toInt() })
        assertTrue(image.frames[1].pixels.all { it == 0xFF0000FF.toInt() })
        assertTrue(image.frames[2].pixels.all { it == 0xFFFFFF00.toInt() })
    }

    @Test
    fun transparansiDanDisposal2() {
        val image = GifDecoder.decode(gifB)!!
        assertEquals(0, image.loopCount) // 0 = loop selamanya
        assertEquals(3, image.frames.size)
        val green = 0xFF00C800.toInt()
        val red = 0xFFFF0000.toInt()
        val blue = 0xFF0000FF.toInt()
        assertTrue(image.frames[0].pixels.all { it == green })
        // frame 2: rect merah 2x2 di tengah, sudut tetap hijau
        assertEquals(red, image.frames[1].pixels[1 * 4 + 1])
        assertEquals(red, image.frames[1].pixels[2 * 4 + 2])
        assertEquals(green, image.frames[1].pixels[0])
        assertEquals(green, image.frames[1].pixels[15])
        // frame 3: disposal 2 membersihkan rect tengah ke transparan,
        // indeks transparan tidak menggambar (tepi tetap hijau), biru di (0,0)
        assertEquals(blue, image.frames[2].pixels[0])
        assertEquals(0, image.frames[2].pixels[1 * 4 + 1])
        assertEquals(0, image.frames[2].pixels[2 * 4 + 2])
        assertEquals(green, image.frames[2].pixels[1])
        assertEquals(green, image.frames[2].pixels[15])
    }

    @Test
    fun disposal3MemulihkanCanvas() {
        val image = GifDecoder.decode(gifB3)!!
        assertEquals(1, image.loopCount) // tanpa NETSCAPE2.0: putar sekali
        assertEquals(3, image.frames.size)
        // setelah disposal 3, merah di tengah hilang dan hijau di bawahnya kembali
        assertEquals(0xFF0000FF.toInt(), image.frames[2].pixels[0])
        assertEquals(0xFF00C800.toInt(), image.frames[2].pixels[1 * 4 + 1])
        assertEquals(0xFF00C800.toInt(), image.frames[2].pixels[2 * 4 + 2])
    }

    @Test
    fun interlaceUrutanBarisBenar() {
        assertTrue(GifDecoder.isGif(gifC)) // header GIF87a
        val image = GifDecoder.decode(gifC)!!
        assertEquals(16, image.width)
        assertEquals(16, image.height)
        assertEquals(1, image.frames.size)
        assertEquals(100, image.frames[0].delayMs) // tanpa GCE
        val rowColors = intArrayOf(0xFF00FF00.toInt(), 0xFF10EF25.toInt(), 0xFF20DF4A.toInt(), 0xFF30CF6F.toInt(), 0xFF40BF94.toInt(), 0xFF50AFB9.toInt(), 0xFF609FDE.toInt(), 0xFF708F03.toInt(), 0xFF807F28.toInt(), 0xFF906F4D.toInt(), 0xFFA05F72.toInt(), 0xFFB04F97.toInt(), 0xFFC03FBC.toInt(), 0xFFD02FE1.toInt(), 0xFFE01F06.toInt(), 0xFFF00F2B.toInt())
        for (y in 0 until 16) {
            for (x in 0 until 16) {
                assertEquals("baris $y", rowColors[y], image.frames[0].pixels[y * 16 + x])
            }
        }
    }

    @Test
    fun lzwNoiseBesarDanSolidKwKwK() {
        val noise = GifDecoder.decode(gifD)!!
        assertEquals(64, noise.width)
        assertEquals(64, noise.height)
        assertEquals(1, noise.frames.size)
        val pixels = noise.frames[0].pixels
        assertEquals(0xFF306F11.toInt(), pixels[0])
        assertEquals(0xFF204AB6.toInt(), pixels[pixels.size - 1])
        assertEquals(17556095339576L, pixels.fold(0L) { acc, px -> acc + (px.toLong() and 0xFFFFFFFFL) })
        assertEquals(10508966L, pixels.fold(0L) { acc, p -> acc xor (p.toLong() and 0xFFFFFFFFL) })

        val solid = GifDecoder.decode(gifE)!!
        assertEquals(256, solid.frames[0].pixels.size)
        assertTrue(solid.frames[0].pixels.all { it == 0xFFFFFFFF.toInt() })
    }

    @Test
    fun ekstensiCommentDanPlainTextDilewati() {
        // Sisipkan comment + plain text extension sebelum trailer (byte terakhir).
        val comment = byteArrayOf(0x21, 0xFE.toByte(), 5) +
            "hello".toByteArray() + byteArrayOf(0)
        val plainText = byteArrayOf(0x21, 0x01, 12) + ByteArray(12) +
            byteArrayOf(3) + "abc".toByteArray() + byteArrayOf(0)
        val spliced = gifA.copyOf(gifA.size - 1) + comment + plainText +
            byteArrayOf(gifA[gifA.size - 1])
        val image = GifDecoder.decode(spliced)!!
        assertEquals(3, image.frames.size)
        assertEquals(3, image.loopCount)
        assertTrue(image.frames[2].pixels.all { it == 0xFFFFFF00.toInt() })
    }

    @Test
    fun isGifFalseUntukFormatLain() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        assertFalse(GifDecoder.isGif(png))
        assertFalse(GifDecoder.isGif(jpeg))
        assertFalse(GifDecoder.isGif(ByteArray(0)))
        assertFalse(GifDecoder.isGif("GIF89".toByteArray()))
        assertFalse(GifDecoder.isGif("GIF88a".toByteArray()))
        assertTrue(GifDecoder.isGif("GIF87a".toByteArray()))
        assertTrue(GifDecoder.isGif("GIF89a".toByteArray()))
    }

    @Test
    fun bytesRusakMengembalikanNull() {
        assertNull(GifDecoder.decode(ByteArray(0)))
        assertNull(GifDecoder.decode("GIF89a".toByteArray()))
        assertNull(GifDecoder.decode("bukan gif sama sekali".toByteArray()))
        // terpotong di tengah satu-satunya frame
        assertNull(GifDecoder.decode(gifC.copyOf(gifC.size / 2)))
        // header valid tapi byte blok sampah
        assertNull(GifDecoder.decode(gifC.copyOf(20) + byteArrayOf(0x77, 0x77, 0x77)))
    }

    @Test
    fun maxFramesMembatasi() {
        assertEquals(2, GifDecoder.decode(gifA, maxFrames = 2)!!.frames.size)
        assertEquals(1, GifDecoder.decode(gifA, maxFrames = 1)!!.frames.size)
        assertNull(GifDecoder.decode(gifA, maxFrames = 0))
    }

    @Test
    fun dimensiTerlaluBesarNull() {
        fun headerOnly(width: Int, height: Int): ByteArray {
            return "GIF89a".toByteArray() + byteArrayOf(
                (width and 0xFF).toByte(), (width shr 8).toByte(),
                (height and 0xFF).toByte(), (height shr 8).toByte(),
                0, 0, 0, 0x3B,
            )
        }
        assertNull(GifDecoder.decode(headerOnly(4097, 10)))
        assertNull(GifDecoder.decode(headerOnly(10, 5000)))
        assertNull(GifDecoder.decode(headerOnly(0, 10)))
        assertNull(GifDecoder.decode(headerOnly(10, 0)))
    }
}
