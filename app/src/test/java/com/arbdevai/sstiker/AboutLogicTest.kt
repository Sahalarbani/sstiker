package com.arbdevai.sstiker

import org.junit.Assert.assertEquals
import org.junit.Test

class AboutLogicTest {

    @Test
    fun batasByteDesimalDitulisDenganPemisahRibuanTitik() {
        // Tabel batas di Tentang (v1.4.1) harus menunjukkan angka
        // desimal persis batas WhatsApp, bukan KB kelipatan 1024.
        assertEquals("100.000", formatDecimalBytes(WaSpec.STICKER_MAX_BYTES))
        assertEquals("500.000", formatDecimalBytes(WaSpec.ANIM_MAX_BYTES))
        assertEquals("50.000", formatDecimalBytes(WaSpec.TRAY_MAX_BYTES))
        assertEquals("256.000", formatDecimalBytes(WaSpec.SOUND_MAX_BYTES))
    }

    @Test
    fun angkaKecilTanpaPemisah() {
        assertEquals("0", formatDecimalBytes(0))
        assertEquals("512", formatDecimalBytes(512))
        assertEquals("1.000", formatDecimalBytes(1000))
        assertEquals("1.234.567", formatDecimalBytes(1_234_567))
    }
}
