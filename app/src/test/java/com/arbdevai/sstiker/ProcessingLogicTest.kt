package com.arbdevai.sstiker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
    fun teksPersenFloorDijepit() {
        assertEquals("0%", percentText(0f))
        assertEquals("50%", percentText(0.5f))
        // Floor: 99,9% tampil 99% sampai garis benar-benar menyentuh 100%.
        assertEquals("99%", percentText(0.999f))
        assertEquals("100%", percentText(1f))
        assertEquals("100%", percentText(1.5f))
        assertEquals("0%", percentText(-0.2f))
    }

    @Test
    fun gerakCincinMengejarAsliTanpaMelewati() {
        // Cepat di awal: satu frame 16ms menutup sebagian jarak.
        val step1 = creepDisplayed(0f, 0.5f, 16)
        assertTrue(step1 > 0f && step1 < 0.5f)
        // Melambat menjelang tujuan: langkah dekat tujuan lebih kecil.
        val nearStep = creepDisplayed(0.49f, 0.5f, 16) - 0.49f
        assertTrue(nearStep < step1)
        // Merayap asimtotik: lama pun tidak menyentuh/melewati tujuan
        // sebelum progres asli bergerak, dan tidak pernah mundur.
        var shown = 0f
        repeat(600) { shown = creepDisplayed(shown, 0.5f, 16) }
        assertTrue(shown < 0.5f)
        assertTrue(shown > 0.49f)
        assertEquals(shown, creepDisplayed(shown, 0.4f, 16), 0.0001f)
        // Dorongan tahap berganti lebih cepat dari gerak biasa.
        assertTrue(
            creepDisplayed(0f, 0.8f, 16, boost = true) >
                creepDisplayed(0f, 0.8f, 16, boost = false),
        )
        // Tujuan 100% akhirnya disentuh persis (ujung menyatu).
        var done = 0.9f
        repeat(600) { done = creepDisplayed(done, 1f, 16) }
        assertEquals(1f, done, 0.0001f)
    }
}
