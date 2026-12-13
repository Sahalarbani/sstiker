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
