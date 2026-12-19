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
    fun navigasiPulihSesudahRecreate() {
        val packs = setOf("p1", "p2")
        assertEquals("list", restoredNavTarget(null, packs))
        assertEquals("list", restoredNavTarget("list", packs))
        assertEquals("about", restoredNavTarget("about", packs))
        assertEquals("detail:p1", restoredNavTarget("detail:p1", packs))
        // Sumber editor/video hilang: jatuh ke detail paketnya.
        assertEquals("detail:p1", restoredNavTarget("editor:p1", packs))
        assertEquals("detail:p2", restoredNavTarget("anim:p2", packs))
        assertEquals("detail:p2", restoredNavTarget("video:p2", packs))
        // Paket sudah tidak ada / kunci rusak: daftar paket.
        assertEquals("list", restoredNavTarget("detail:hilang", packs))
        assertEquals("list", restoredNavTarget("editor:hilang", packs))
        assertEquals("list", restoredNavTarget("ngawur", packs))
        assertEquals("list", restoredNavTarget("", packs))
    }

    @Test
    fun urungkanHapusMengembalikanPosisi() {
        fun item(id: String) =
            StickerItem(id = id, fileName = "$id.webp", sizeBytes = 1)
        val stickers = mutableListOf(item("a"), item("b"), item("c"))
        val deleted = stickers.removeAt(1)
        assertTrue(reinsertDeletedSticker(stickers, deleted, 1))
        assertEquals(listOf("a", "b", "c"), stickers.map { it.id })
        // Urungkan dobel tidak menggandakan.
        assertFalse(reinsertDeletedSticker(stickers, deleted, 1))
        assertEquals(3, stickers.size)
        // Hapus beruntun: indeks lama dijepit ke ukuran sekarang.
        val tail = stickers.removeAt(2)
        stickers.removeAt(1)
        assertTrue(reinsertDeletedSticker(stickers, tail, 2))
        assertEquals(listOf("a", "c"), stickers.map { it.id })
        assertEquals(".trash-b-b.webp", deletedTrashName("b", "b.webp"))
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
        assertNull(validateSound("m4a", 256_000, 10_000))
        assertNotNull(validateSound("mp3", 50_000, 3_000))
        assertNotNull(validateSound("opus", 256_001, 3_000))
        assertNotNull(validateSound("m4a", 50_000, 10_001))
        assertNotNull(validateSound("opus", 0, 3_000))
    }

    @Test
    fun validasiSuaraPaketSebelumWa() {
        fun packWith(vararg sounds: String?): StickerPack {
            val pack = StickerPack(id = "p1", name = "Paket", publisher = "Penulis")
            sounds.forEachIndexed { i, sound ->
                pack.stickers.add(
                    StickerItem(
                        id = "s$i", fileName = "s$i.webp", sizeBytes = 10_000,
                        soundFileName = sound,
                    )
                )
            }
            return pack
        }
        val ok = SoundFileCheck(exists = true, sizeBytes = 50_000, durationMs = 3_000)
        // tanpa suara sama sekali: lolos
        assertNull(validatePackSounds(packWith(null, null), listOf(null, null)))
        // suara valid: lolos
        assertNull(validatePackSounds(packWith("sound_s0.m4a", null), listOf(ok, null)))
        // file hilang: pesan menyebut nomor stiker
        val missing = validatePackSounds(
            packWith(null, "sound_s1.opus"),
            listOf(null, SoundFileCheck(exists = false, sizeBytes = 0, durationMs = 0)),
        )
        assertNotNull(missing)
        assertTrue(missing!!.contains("Stiker 2"))
        // checks tidak diberikan untuk stiker bersuara: dianggap hilang
        assertNotNull(validatePackSounds(packWith("sound_s0.m4a"), emptyList()))
        // ukuran lewat batas: pesan menyebut stiker + sebab
        val tooBig = validatePackSounds(
            packWith("sound_s0.m4a"),
            listOf(SoundFileCheck(true, 256_001, 3_000)),
        )
        assertTrue(tooBig!!.contains("Stiker 1"))
        // durasi lewat batas / tidak terbaca
        assertNotNull(
            validatePackSounds(
                packWith("sound_s0.opus"),
                listOf(SoundFileCheck(true, 50_000, 10_001)),
            )
        )
        assertNotNull(
            validatePackSounds(
                packWith("sound_s0.opus"),
                listOf(SoundFileCheck(true, 50_000, 0)),
            )
        )
        // ekstensi bukan opus/m4a
        assertNotNull(validatePackSounds(packWith("sound_s0.mp3"), listOf(ok)))
        // magic bytes tidak cocok ekstensi: pesan menyebut nomor + sebab
        val magicSalah = validatePackSounds(
            packWith(null, "sound_s1.opus"),
            listOf(
                null,
                SoundFileCheck(true, 50_000, 3_000, magicOk = false),
            ),
        )
        assertTrue(magicSalah!!.contains("Stiker 2"))
        assertTrue(magicSalah.contains("tidak cocok"))
        // nama file tidak aman (path traversal / terlalu panjang)
        val namaJahat = validatePackSounds(
            packWith("../sound_s0.opus"), listOf(ok),
        )
        assertTrue(namaJahat!!.contains("Stiker 1"))
        assertTrue(namaJahat.contains("tidak aman"))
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
        // Target encode aman 99.000 byte (batas resmi WA 100.000 desimal).
        assertTrue(fitsStickerLimit(99_000))
        assertFalse(fitsStickerLimit(99_001))
        assertFalse(fitsStickerLimit(100_000))
        assertFalse(fitsStickerLimit(100 * 1024))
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

    @Test
    fun batasByteDesimalWhatsApp() {
        // Batas resmi byte desimal, bukan kelipatan 1024 (bug v1.3.5:
        // stiker animasi 508.156 byte lolos batas lama 512.000 lalu
        // ditolak WhatsApp).
        assertEquals(100_000, WaSpec.STICKER_MAX_BYTES)
        assertEquals(500_000, WaSpec.ANIM_MAX_BYTES)
        assertEquals(50_000, WaSpec.TRAY_MAX_BYTES)
        assertEquals(256_000, WaSpec.SOUND_MAX_BYTES)
        // Target encode margin aman 1.000 byte di bawah batas resmi.
        assertEquals(99_000, WaSpec.STICKER_ENCODE_MAX_BYTES)
        assertEquals(499_000, WaSpec.ANIM_ENCODE_MAX_BYTES)
        assertEquals(49_000, WaSpec.TRAY_ENCODE_MAX_BYTES)
        assertEquals(255_000, WaSpec.SOUND_ENCODE_MAX_BYTES)
        assertEquals(500_000, stickerSizeLimit(true))
        assertEquals(100_000, stickerSizeLimit(false))
        assertEquals(499_000, stickerEncodeLimit(true))
        assertEquals(99_000, stickerEncodeLimit(false))
        // Encode animasi: 499.000 lolos, 499.001 dan kasus user 508.156 tidak.
        assertTrue(fitsAnimLimit(499_000))
        assertFalse(fitsAnimLimit(499_001))
        assertFalse(fitsAnimLimit(508_156))
        assertFalse(fitsAnimLimit(0))
    }

    @Test
    fun validasiKegedeanMenyebutNomorUkuranBatas() {
        val pack = StickerPack(
            id = "p", name = "Anim", publisher = "Saya", animated = true,
            stickers = mutableListOf(
                StickerItem("a", "a.webp", 10_000, animated = true, frameCount = 3, durationMs = 300),
                StickerItem("b", "b.webp", 508_156, animated = true, frameCount = 3, durationMs = 300),
                StickerItem("c", "c.webp", 10_000, animated = true, frameCount = 3, durationMs = 300),
            ),
        )
        // Ukuran file aktual 508.156 (kasus user) harus diblokir sebelum intent.
        val error = validatePackContents(pack, listOf(10_000, 508_156, 10_000))
        assertNotNull(error)
        assertTrue(error!!.contains("Stiker 2"))
        assertTrue(error.contains("508156"))
        assertTrue(error.contains("500000"))
        assertTrue(error.contains("Perkecil"))
        // Tepat batas resmi lolos, satu byte di atasnya tidak.
        assertNull(validatePackContents(pack, listOf(10_000, 500_000, 10_000)))
        assertNotNull(validatePackContents(pack, listOf(10_000, 500_001, 10_000)))
        assertNull(validatePackContents(pack, listOf(10_000, 499_000, 10_000)))
        // Badge Kegedean dari ukuran aktual, bukan metadata.
        assertEquals(
            listOf(1),
            oversizeStickerIndices(pack, listOf(10_000, 508_156, 10_000)),
        )
        assertEquals(
            emptyList<Int>(),
            oversizeStickerIndices(pack, listOf(10_000, 500_000, -1)),
        )
        // Statis: 100.000 lolos, 100.001 dan 102.400 (100*1024 lama) tidak.
        val staticPack = StickerPack(
            id = "s", name = "Statis", publisher = "Saya", animated = false,
            stickers = mutableListOf(
                StickerItem("a", "a.webp", 10_000),
                StickerItem("b", "b.webp", 10_000),
                StickerItem("c", "c.webp", 10_000),
            ),
        )
        assertNull(validatePackContents(staticPack, listOf(100_000, 10_000, 10_000)))
        val staticError = validatePackContents(staticPack, listOf(10_000, 100_001, 10_000))
        assertNotNull(staticError)
        assertTrue(staticError!!.contains("Stiker 2"))
        assertTrue(staticError.contains("100001"))
        assertTrue(staticError.contains("100000"))
        assertNotNull(validatePackContents(staticPack, listOf(102_400, 10_000, 10_000)))
    }

    @Test
    fun validasiSuaraBatasByteDesimal() {
        // Batas suara resmi 256.000 byte (koreksi v1.3.7, bukan 1MB).
        assertNull(validateSound("opus", 256_000, 5_000))
        assertNotNull(validateSound("opus", 256_001, 5_000))
        assertNotNull(validateSound("opus", 1_000_000, 5_000))
        // Suara hasil encode/konversi: target aman 255.000.
        assertNull(validateSound("opus", 255_000, 5_000, WaSpec.SOUND_ENCODE_MAX_BYTES))
        assertNotNull(validateSound("opus", 255_001, 5_000, WaSpec.SOUND_ENCODE_MAX_BYTES))
    }

    @Test
    fun pangkasLogDebug() {
        val many = (1..300).joinToString("\n") { "baris $it" } + "\n"
        val trimmed = trimDebugLog(many)
        val lines = trimmed.trimEnd('\n').split("\n")
        assertEquals(DEBUG_LOG_MAX_LINES, lines.size)
        assertEquals("baris 101", lines.first())
        assertEquals("baris 300", lines.last())
        // Batas byte: baris panjang dipangkas dari depan, utuh per baris.
        val long = (1..50).joinToString("\n") { "x".repeat(2000) + it } + "\n"
        val trimmedLong = trimDebugLog(long)
        assertTrue(trimmedLong.toByteArray(Charsets.UTF_8).size <= DEBUG_LOG_MAX_BYTES)
        assertTrue(trimmedLong.trimEnd('\n').endsWith("50"))
        // Log pendek tidak berubah; kosong tetap kosong.
        assertEquals("a\nb\n", trimDebugLog("a\nb\n"))
        assertEquals("", trimDebugLog(""))
    }
}
