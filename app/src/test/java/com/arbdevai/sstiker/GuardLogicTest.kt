package com.arbdevai.sstiker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuardLogicTest {

    @Test
    fun ketukanPertamaMengunciDobelDiabaikan() {
        // Belum ada operasi berjalan: ketukan pertama jalan.
        assertEquals(
            SubmitGuardDecision.ACQUIRE,
            submitGuardDecision(inFlight = false),
        )
        // Operasi berjalan: ketukan kedua (Tambah/Business, Simpan
        // statis, Duplikat paket) diabaikan, bukan antre.
        assertEquals(
            SubmitGuardDecision.IGNORE,
            submitGuardDecision(inFlight = true),
        )
    }

    @Test
    fun kelanjutanDialogDuplikatTetapJalan() {
        // Keputusan dialog duplikat adalah kelanjutan operasi Tambah
        // yang sama: guard tetap terkunci, tapi langkahnya jalan.
        assertEquals(
            SubmitGuardDecision.CONTINUE,
            submitGuardDecision(inFlight = true, continuation = true),
        )
        // Kelanjutan tanpa guard terkunci (mis. sesudah batal)
        // diperlakukan sebagai ketukan pertama.
        assertEquals(
            SubmitGuardDecision.ACQUIRE,
            submitGuardDecision(inFlight = false, continuation = true),
        )
    }

    @Test
    fun pratinjauLanjutHanyaBilaTadiBerputarDanTidakExport() {
        assertTrue(previewShouldResume(wasPlayingBeforePause = true, saving = false))
        // User sudah menjeda sendiri: kembali ke aplikasi tidak
        // menghidupkan audio.
        assertFalse(previewShouldResume(wasPlayingBeforePause = false, saving = false))
        // Sedang export: audio berhenti dan tidak lanjut otomatis,
        // termasuk sesudah export gagal.
        assertFalse(previewShouldResume(wasPlayingBeforePause = true, saving = true))
        assertFalse(previewShouldResume(wasPlayingBeforePause = false, saving = true))
    }
}
