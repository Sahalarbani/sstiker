package com.arbdevai.sstiker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Muxer Ogg Opus murni + keputusan konversi suara (v1.3.7). Granule
 * dicocokkan dengan pola paket tes "audio tes" yang terbukti diterima
 * WhatsApp: 131 paket 20 ms, pre-skip 312, PCM 2,6 detik = 124.800
 * sample, halaman audio granule 48.000 / 96.000 / 125.112.
 */
class OpusSoundTest {

    private fun fakePacket(size: Int = 100): ByteArray {
        // TOC config 31 (CELT 20 ms) code 0 = 1 frame 960 sample.
        val packet = ByteArray(size)
        packet[0] = (31 shl 3).toByte()
        return packet
    }

    private fun readLe32(data: ByteArray, offset: Int): Int {
        var value = 0
        for (i in 3 downTo 0) {
            value = (value shl 8) or (data[offset + i].toInt() and 0xFF)
        }
        return value
    }

    private fun readLe64(data: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 7 downTo 0) {
            value = (value shl 8) or (data[offset + i].toLong() and 0xFF)
        }
        return value
    }

    /** Parse halaman Ogg: (headerType, granule, sequence, bodySize). */
    private fun parsePages(data: ByteArray): List<List<Long>> {
        val pages = mutableListOf<List<Long>>()
        var pos = 0
        while (pos < data.size) {
            assertEquals("OggS", String(data, pos, 4, Charsets.US_ASCII))
            val headerType = data[pos + 5].toInt() and 0xFF
            val granule = readLe64(data, pos + 6)
            val sequence = readLe32(data, pos + 18)
            val segmentCount = data[pos + 26].toInt() and 0xFF
            var bodySize = 0
            for (i in 0 until segmentCount) {
                bodySize += data[pos + 27 + i].toInt() and 0xFF
            }
            // CRC halaman harus cocok bila field CRC dinolkan.
            val page = data.copyOfRange(pos, pos + 27 + segmentCount + bodySize)
            val storedCrc = readLe32(page, 22)
            for (i in 22 until 26) page[i] = 0
            assertEquals(storedCrc, oggCrc32(page))
            pages.add(
                listOf(
                    headerType.toLong(), granule, sequence.toLong(),
                    bodySize.toLong(),
                )
            )
            pos += 27 + segmentCount + bodySize
        }
        assertEquals(data.size, pos)
        return pages
    }

    @Test
    fun granuleKontinuTanpaGapSepertiPaketTerbukti() {
        val packets = List(131) { fakePacket() }
        val bytes = buildOggOpus(packets, preSkip = 312, totalPcmSamples = 124_800)
        val pages = parsePages(bytes)
        assertEquals(5, pages.size)
        // BOS OpusHead + OpusTags granule 0.
        assertEquals(listOf(0x02L, 0L, 0L, 19L), pages[0])
        assertEquals(0L, pages[1][1])
        assertEquals(1L, pages[1][2])
        // Halaman audio: granule kontinu tanpa gap, EOS di terakhir,
        // akhir di-trim ke pre-skip + PCM asli (312 + 124.800).
        assertEquals(listOf(0L, 48_000L, 2L), pages[2].take(3))
        assertEquals(listOf(0L, 96_000L, 3L), pages[3].take(3))
        assertEquals(listOf(0x04L, 125_112L, 4L), pages[4].take(3))
        // Magic + kanal mono terbaca dari header file hasil.
        assertEquals(SoundMagic.OGG_OPUS, soundMagic(bytes.copyOf(512)))
        assertEquals(1, opusHeadChannels(bytes.copyOf(512)))
    }

    @Test
    fun granuleSatuHalamanDanTrimAkhir() {
        // 10 paket 20 ms = 9.600 sample packet, PCM asli 9.000:
        // granule = 312 + 9.000, bukan 9.600 (padding tidak memanjangkan).
        assertEquals(
            9_312L,
            oggGranuleForPage(List(10) { 960 }, 50, 0, 312, 9_000),
        )
        // Halaman tengah tidak di-trim: 50 paket = 48.000 granule.
        assertEquals(
            48_000L,
            oggGranuleForPage(List(131) { 960 }, 50, 0, 312, 124_800),
        )
        assertEquals(
            125_112L,
            oggGranuleForPage(List(131) { 960 }, 50, 2, 312, 124_800),
        )
    }

    @Test
    fun durasiPaketDariToc() {
        // CELT 20 ms (config 31) 1 frame.
        assertEquals(960, opusPacketSamples(fakePacket()))
        // SILK 60 ms (config 3) 1 frame = 2.880 sample.
        assertEquals(2_880, opusPacketSamples(byteArrayOf((3 shl 3).toByte(), 0)))
        // Hybrid 10 ms (config 12) code 1 = 2 frame = 960 sample.
        assertEquals(960, opusPacketSamples(byteArrayOf(((12 shl 3) or 1).toByte(), 0)))
        // CELT 2,5 ms (config 16) code 3 count 4 = 480 sample.
        assertEquals(
            480,
            opusPacketSamples(byteArrayOf(((16 shl 3) or 3).toByte(), 4, 0, 0)),
        )
        assertEquals(0, opusPacketSamples(ByteArray(0)))
    }

    @Test
    fun segmentTableLacing() {
        // Paket 300 byte = segmen 255 + 45; paket tepat 255 = 255 + 0.
        val table = oggSegmentTable(listOf(ByteArray(300), ByteArray(255), ByteArray(0)))
        assertEquals(
            listOf(255, 45, 255, 0, 0),
            table.map { it.toInt() and 0xFF },
        )
    }

    @Test
    fun magicBytesDanKanal() {
        val opus = buildOggOpus(List(3) { fakePacket() }, 312, 2_880)
        assertEquals(SoundMagic.OGG_OPUS, soundMagic(opus.copyOf(512)))
        assertEquals(1, opusHeadChannels(opus.copyOf(512)))
        // Ogg tanpa OpusHead (mis. Vorbis) bukan opus.
        val vorbis = "OggS".toByteArray() + ByteArray(64)
        assertNull(soundMagic(vorbis))
        // ftyp MP4/m4a.
        val m4a = ByteArray(32)
        m4a[4] = 'f'.code.toByte(); m4a[5] = 't'.code.toByte()
        m4a[6] = 'y'.code.toByte(); m4a[7] = 'p'.code.toByte()
        assertEquals(SoundMagic.MP4_FTYP, soundMagic(m4a))
        assertNull(soundMagic(ByteArray(4)))
        assertEquals(0, opusHeadChannels(m4a))
    }

    @Test
    fun namaFileSuaraAman() {
        assertTrue(soundFileNameSafe("sound_abc123.opus"))
        assertTrue(soundFileNameSafe("sound_abc123.m4a"))
        assertFalse(soundFileNameSafe("../sound.opus"))
        assertFalse(soundFileNameSafe("folder/sound.opus"))
        assertFalse(soundFileNameSafe("sound..opus"))
        assertFalse(soundFileNameSafe("sound.mp3"))
        assertFalse(soundFileNameSafe(""))
        assertFalse(soundFileNameSafe("a".repeat(125) + ".opus"))
        assertTrue(soundFileNameSafe("a".repeat(123) + ".opus"))
    }

    @Test
    fun keputusanKonversiSuaraLama() {
        val opusMono = buildOggOpus(List(3) { fakePacket() }, 312, 2_880)
            .copyOf(512)
        val opusStereoHeader = opusHeadPacket(312, channels = 2)
        val stereoFile = oggPage(0x02, 0, 1, 0, listOf(opusStereoHeader))
        val m4a = ByteArray(32)
        m4a[4] = 'f'.code.toByte(); m4a[5] = 't'.code.toByte()
        m4a[6] = 'y'.code.toByte(); m4a[7] = 'p'.code.toByte()

        // Sudah opus mono di bawah batas: tidak dikonversi.
        assertNull(soundConvertReason("sound_a.opus", 68_157, opusMono, 34))
        // Kasus user: m4a remux HE-AAC 68.157 byte wajib dikonversi.
        assertEquals(
            SoundConvertReason.BUKAN_OPUS,
            soundConvertReason("sound_a.m4a", 68_157, m4a, 34),
        )
        // Opus stereo dikonversi ke mono.
        assertEquals(
            SoundConvertReason.BUKAN_MONO,
            soundConvertReason("sound_a.opus", 50_000, stereoFile, 34),
        )
        // Opus kegedean (>256.000) dikonversi ulang lebih kecil.
        assertEquals(
            SoundConvertReason.KEGEDEAN,
            soundConvertReason("sound_a.opus", 300_000, opusMono, 34),
        )
        // Ekstensi opus tapi isi m4a: magic tidak cocok.
        assertEquals(
            SoundConvertReason.MAGIC_TIDAK_COCOK,
            soundConvertReason("sound_a.opus", 50_000, m4a, 34),
        )
        // API 26-28 tanpa encoder Opus: fallback jujur, tidak dikonversi.
        assertNull(soundConvertReason("sound_a.m4a", 68_157, m4a, 28))
        assertNull(soundConvertReason("sound_a.m4a", 68_157, m4a, 26))
        assertTrue(opusEncoderAvailable(29))
        assertFalse(opusEncoderAvailable(28))
    }
}
