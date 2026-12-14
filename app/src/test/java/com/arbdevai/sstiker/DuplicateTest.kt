package com.arbdevai.sstiker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateTest {

    private fun sticker(id: String, sound: String? = null) = StickerItem(
        id = id, fileName = "$id.webp", sizeBytes = 10_000, soundFileName = sound,
    )

    @Test
    fun hashSha256Stabil() {
        // Vektor SHA-256 yang diketahui untuk "abc".
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            sha256Hex("abc".toByteArray()),
        )
        assertEquals(sha256Hex(byteArrayOf(1, 2, 3)), sha256Hex(byteArrayOf(1, 2, 3)))
        assertFalse(sha256Hex(byteArrayOf(1, 2, 3)) == sha256Hex(byteArrayOf(1, 2, 4)))
    }

    @Test
    fun baruBersuaraLamaTidakGantiDisarankan() {
        // Kasus user: kucing lama tanpa suara, kucing baru bersuara,
        // file WebP identik. Ganti harus jadi saran utama.
        assertTrue(replaceRecommended(existingHasSound = false, newHasSound = true))
        val context = duplicateSoundContext(existingHasSound = false, newHasSound = true)
        assertTrue(context.contains("belum ada suaranya"))
        assertTrue(context.contains("ada suaranya"))
    }

    @Test
    fun keduanyaBersuara() {
        assertTrue(replaceRecommended(existingHasSound = true, newHasSound = true))
        assertTrue(
            duplicateSoundContext(true, true).contains("Keduanya ada suaranya")
        )
    }

    @Test
    fun keduanyaTidakBersuara() {
        assertTrue(replaceRecommended(existingHasSound = false, newHasSound = false))
        assertTrue(
            duplicateSoundContext(false, false).contains("belum ada suaranya")
        )
    }

    @Test
    fun lamaBersuaraBaruTidakGantiTidakDisarankan() {
        // Mengganti akan membuang suara lama; simpan keduanya jadi utama.
        assertFalse(replaceRecommended(existingHasSound = true, newHasSound = false))
        assertTrue(
            duplicateSoundContext(true, false).contains("suara lama ikut hilang")
        )
    }

    @Test
    fun deteksiHanyaDiPaketYangSama() {
        val packA = listOf(sticker("a1"), sticker("a2"))
        val hashesA = listOf("hashX", "hashY")
        assertEquals(0, findDuplicateIndex(packA, hashesA, "hashX", excludeId = null))
        assertEquals(-1, findDuplicateIndex(packA, hashesA, "hashZ", excludeId = null))
        // Hash sama di paket lain boleh: paket B kosong/tidak berisi hashX.
        val packB = listOf(sticker("b1"))
        assertEquals(
            -1,
            findDuplicateIndex(packB, listOf("hashLain"), "hashX", excludeId = null),
        )
        // Edit stiker itu sendiri bukan duplikat dengan dirinya.
        assertEquals(-1, findDuplicateIndex(packA, hashesA, "hashX", excludeId = "a1"))
        // Hash kosong (file hilang/data lama belum terhitung) bukan duplikat.
        assertEquals(-1, findDuplicateIndex(packA, listOf("", ""), "", excludeId = null))
        assertEquals(
            -1,
            findDuplicateIndex(packA, listOf("", "hashY"), "hashX", excludeId = null),
        )
    }

    @Test
    fun gantiMempertahankanUrutan() {
        val ids = listOf("s1", "lama", "s3")
        // Stiker baru mengganti lama: menempati posisi lama.
        assertEquals(
            listOf("s1", "baru", "s3"),
            duplicateResolvedOrder(ids, "lama", selfId = null, newId = "baru", replace = true),
        )
        // Edit stiker yang sudah ada: posisinya tetap, duplikat dibuang.
        assertEquals(
            listOf("s1", "s3"),
            duplicateResolvedOrder(ids, "lama", selfId = "s3", newId = "s3", replace = true),
        )
        // Tetap keduanya: baru di akhir; edit tidak mengubah urutan.
        assertEquals(
            listOf("s1", "lama", "s3", "baru"),
            duplicateResolvedOrder(ids, "lama", selfId = null, newId = "baru", replace = false),
        )
        assertEquals(
            ids,
            duplicateResolvedOrder(ids, "lama", selfId = "s3", newId = "s3", replace = false),
        )
    }

    @Test
    fun grupDanBadgeDuplikat() {
        val stickers = listOf(sticker("a"), sticker("b"), sticker("c"), sticker("d"))
        val hashes = listOf("x", "y", "x", "")
        assertEquals(mapOf("x" to listOf(0, 2)), duplicateGroups(hashes))
        assertEquals(setOf("a", "c"), duplicateStickerIds(stickers, hashes))
        assertTrue(duplicateGroups(listOf("x", "y", "")).isEmpty())
    }

    @Test
    fun perbaikiOtomatisPertahankanBersuara() {
        // Paket lama user: lama tanpa suara + baru bersuara, hash sama.
        val stickers = listOf(
            sticker("lama"),
            sticker("lain"),
            sticker("baru", sound = "sound_baru.m4a"),
        )
        val hashes = listOf("kucing", "lain", "kucing")
        assertEquals(
            listOf(0),
            duplicateRepairRemoveIndices(stickers, hashes),
        )
        // Bersuara yang lama, tanpa suara yang baru: lama dipertahankan
        // walau lebih tua.
        val stickers2 = listOf(
            sticker("lama", sound = "sound_lama.m4a"),
            sticker("baru"),
        )
        assertEquals(
            listOf(1),
            duplicateRepairRemoveIndices(stickers2, listOf("kucing", "kucing")),
        )
    }

    @Test
    fun perbaikiOtomatisSamaSamaPertahankanTerbaru() {
        val tanpaSuara = listOf(sticker("a"), sticker("b"), sticker("c"))
        assertEquals(
            listOf(1, 0),
            duplicateRepairRemoveIndices(tanpaSuara, listOf("x", "x", "x")),
        )
        val bersuara = listOf(
            sticker("a", sound = "sound_a.m4a"),
            sticker("b", sound = "sound_b.m4a"),
        )
        assertEquals(
            listOf(0),
            duplicateRepairRemoveIndices(bersuara, listOf("x", "x")),
        )
        // Tanpa duplikat: tidak ada yang dibuang.
        assertTrue(
            duplicateRepairRemoveIndices(tanpaSuara, listOf("x", "y", "z")).isEmpty()
        )
    }

    @Test
    fun ringkasanDuplikatMenyebutJumlahDanSuara() {
        val stickers = listOf(
            sticker("lama"),
            sticker("baru", sound = "sound_baru.m4a"),
            sticker("lain"),
        )
        val text = duplicateSummaryText(stickers, listOf("kucing", "kucing", "lain"))
        assertTrue(text.contains("2 stiker"))
        assertTrue(text.contains("1 gambar duplikat"))
        assertTrue(text.contains("1 di antaranya bersuara"))
    }
}
