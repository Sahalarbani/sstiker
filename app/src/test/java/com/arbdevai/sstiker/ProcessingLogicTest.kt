package com.arbdevai.sstiker

import org.junit.Assert.assertEquals
import org.junit.Test

class ProcessingLogicTest {

    @Test
    fun fraksiTahapDariPekerjaanNyata() {
        // Salin video menempati 0..10%, frame 10..70%, suara 70..100%.
        assertEquals(0f, stageFraction(0f, 0.1f, 0, 100), 0.0001f)
        assertEquals(0.05f, stageFraction(0f, 0.1f, 50, 100), 0.0001f)
        assertEquals(0.4f, stageFraction(0.1f, 0.7f, 50, 100), 0.0001f)
        assertEquals(0.7f, stageFraction(0.1f, 0.7f, 100, 100), 0.0001f)
        assertEquals(1f, stageFraction(0.7f, 1f, 8000, 8000), 0.0001f)
        // Total tidak diketahui/nol: tetap di awal tahap, bukan persen palsu.
        assertEquals(0.1f, stageFraction(0.1f, 0.7f, 0, 0), 0.0001f)
        // Lewat total dijepit ke akhir tahap.
        assertEquals(0.7f, stageFraction(0.1f, 0.7f, 150, 100), 0.0001f)
    }

    @Test
    fun fraksiRenderDanEncodePercobaan() {
        assertEquals(0f, renderSaveFraction(0, 50), 0.0001f)
        assertEquals(0.1f, renderSaveFraction(25, 50), 0.0001f)
        assertEquals(0.2f, renderSaveFraction(50, 50), 0.0001f)
        // Callback encode menyala di awal percobaan: percobaan 1 = 20%,
        // percobaan terakhir 18/18 belum 100% sebelum hasilnya terbukti.
        assertEquals(0.2f, encodeSaveFraction(1, 18), 0.0001f)
        assertEquals(0.2f + 0.8f * 8 / 18, encodeSaveFraction(9, 18), 0.0001f)
        assertEquals(0.2f + 0.8f * 17 / 18, encodeSaveFraction(18, 18), 0.0001f)
    }

    @Test
    fun teksPersenDijepit() {
        assertEquals("0%", percentText(0f))
        assertEquals("50%", percentText(0.5f))
        assertEquals("100%", percentText(1f))
        assertEquals("100%", percentText(1.5f))
        assertEquals("0%", percentText(-0.2f))
    }
}
