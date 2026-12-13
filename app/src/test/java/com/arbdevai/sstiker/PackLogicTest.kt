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
    fun loopKualitasWebp() {
        val steps = webpQualitySteps()
        assertEquals(steps.sortedDescending(), steps)
        assertTrue(steps.first() >= 80)
        assertEquals(0, steps.last())
        assertTrue(fitsStickerLimit(100 * 1024))
        assertFalse(fitsStickerLimit(100 * 1024 + 1))
        assertFalse(fitsStickerLimit(0))
    }
}
