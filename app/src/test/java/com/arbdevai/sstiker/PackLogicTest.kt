package com.arbdevai.sstiker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PackLogicTest {

    @Test
    fun validasiPaket() {
        assertNotNull(validatePackForWhatsApp("", "Penulis", 5))
        assertNotNull(validatePackForWhatsApp("Paket", "", 5))
        assertNotNull(validatePackForWhatsApp("Paket", "Penulis", 2))
        assertNotNull(validatePackForWhatsApp("Paket", "Penulis", 31))
        assertNull(validatePackForWhatsApp("Paket", "Penulis", 3))
        assertNull(validatePackForWhatsApp("Paket", "Penulis", 30))
    }

    @Test
    fun identifierDibersihkan() {
        assertEquals("paket_1.2-3 ok", sanitizeIdentifier("paket_1.2-3 ok!@#"))
        assertEquals("paket", sanitizeIdentifier("!!!"))
        assertTrue(sanitizeIdentifier("a".repeat(200)).length <= 128)
    }

    @Test
    fun floodFillTongkatAjaib() {
        // 4x4: latar putih, kotak merah 2x2 di tengah
        val white = 0xFFFFFFFF.toInt()
        val red = 0xFFFF0000.toInt()
        val px = IntArray(16) { white }
        px[5] = red; px[6] = red; px[9] = red; px[10] = red
        val mask = floodFillMask(px, 4, 4, 0, 0, 10)
        assertEquals(12, mask.count { it })
        assertFalse(mask[5])
        // toleransi besar menelan merah juga
        val mask2 = floodFillMask(px, 4, 4, 0, 0, 255)
        assertEquals(16, mask2.count { it })
        // mulai dari transparan: kosong
        px[0] = 0
        assertEquals(0, floodFillMask(px, 4, 4, 0, 0, 10).count { it })
        // di luar batas: kosong
        assertEquals(0, floodFillMask(px, 4, 4, 9, 9, 10).count { it })
        assertEquals(0, colorDistance(white, white))
        assertEquals(255, colorDistance(white, red))
    }

    @Test
    fun semVerNumerik() {
        assertTrue(compareSemVer("v1.0.0", "0.2.0") > 0)
        assertTrue(compareSemVer("0.10.0", "0.9.9") > 0)
        assertEquals(0, compareSemVer("1.0.0", "v1.0.0"))
        assertTrue(compareSemVer("0.1.0", "1.0.0") < 0)
    }

    @Test
    fun validasiSuara() {
        assertNull(validateSound("opus", 50_000, 3_000))
        assertNull(validateSound("m4a", 1024 * 1024, 10_000))
        assertNotNull(validateSound("mp3", 50_000, 3_000))
        assertNotNull(validateSound("opus", 1024 * 1024 + 1, 3_000))
        assertNotNull(validateSound("m4a", 50_000, 10_001))
        assertNotNull(validateSound("opus", 0, 3_000))
    }

    @Test
    fun tagEmojiMaksTiga() {
        assertEquals(3, parseEmojiTags("a b c d").size)
        assertEquals(0, parseEmojiTags("  ").size)
        assertEquals(listOf("x"), parseEmojiTags("x"))
    }

    @Test
    fun loopKualitasWebp() {
        val steps = webpQualitySteps()
        assertEquals(steps.sortedDescending(), steps)
        assertTrue(steps.first() >= 80)
        assertEquals(0, steps.last())
        assertTrue(fitsStickerLimit(100 * 1024))
        assertFalse(fitsStickerLimit(100 * 1024 + 1))
        assertFalse(fitsStickerLimit(0))
    }

    @Test
    fun sampleSizeDecode() {
        assertEquals(1, computeSampleSize(800, 600, 1024))
        assertEquals(2, computeSampleSize(2048, 1024, 1024))
        assertEquals(2, computeSampleSize(4000, 3000, 1024)) // hasil 2000, lalu downscale tepat ke 1024
        assertEquals(4, computeSampleSize(8000, 100, 1024))
        // dimensi tidak valid (bounds -1 dari format tidak dikenal): sample 1
        assertEquals(1, computeSampleSize(-1, -1, 1024))
        assertEquals(1, computeSampleSize(0, 0, 512))
    }

    @Test
    fun orientasiExif() {
        assertEquals(ExifTransform(0, false), exifTransform(1))
        assertEquals(ExifTransform(0, true), exifTransform(2))
        assertEquals(ExifTransform(180, false), exifTransform(3))
        assertEquals(ExifTransform(90, false), exifTransform(6))
        assertEquals(ExifTransform(270, false), exifTransform(8))
        assertEquals(ExifTransform(0, false), exifTransform(0))
        assertEquals(ExifTransform(0, false), exifTransform(99))
    }

    @Test
    fun klasifikasiErrorDecode() {
        assertEquals(
            DecodeErrorKind.IZIN_KEDALUWARSA,
            classifyDecodeException("java.lang.SecurityException"),
        )
        assertEquals(
            DecodeErrorKind.FILE_TIDAK_ADA,
            classifyDecodeException("java.io.FileNotFoundException"),
        )
        assertEquals(
            DecodeErrorKind.MEMORI_PENUH,
            classifyDecodeException("java.lang.OutOfMemoryError"),
        )
        assertEquals(
            DecodeErrorKind.LAINNYA,
            classifyDecodeException("java.io.IOException"),
        )
        // pesan spesifik, bukan generik, dan menyebut formatnya
        assertTrue(
            decodeErrorMessage(DecodeErrorKind.FORMAT_TIDAK_DIDUKUNG, "image/avif")
                .contains("image/avif")
        )
        assertTrue(
            decodeErrorMessage(DecodeErrorKind.TERLALU_BESAR, "image/jpeg")
                .contains("32 MB")
        )
    }
}
