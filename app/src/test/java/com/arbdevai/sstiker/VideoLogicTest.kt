package com.arbdevai.sstiker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoLogicTest {

    @Test
    fun clampTrimKeDurasiDanSepuluhDetik() {
        // trim normal
        assertEquals(TrimRange(2_000, 5_000), clampTrim(60_000, 2_000, 5_000))
        // durasi diminta > 10 detik dipotong 10 detik
        assertEquals(TrimRange(0, 10_000), clampTrim(60_000, 0, 30_000))
        // trim melewati akhir video dipotong ke sisa video
        assertEquals(TrimRange(58_000, 2_000), clampTrim(60_000, 58_000, 10_000))
        // start negatif jadi 0
        assertEquals(TrimRange(0, 3_000), clampTrim(60_000, -500, 3_000))
        // tidak valid: durasi video 0, start di luar, rentang terlalu pendek
        assertNull(clampTrim(0, 0, 5_000))
        assertNull(clampTrim(60_000, 60_000, 5_000))
        assertNull(clampTrim(60_000, 0, 0))
        assertNull(clampTrim(60_000, 0, 10))
    }

    @Test
    fun samplingFpsPilihan() {
        // 10fps x 5 detik = 50 frame, durasi 100ms tiap frame
        val plan10 = planVideoFrames(TrimRange(1_000, 5_000), 10, 512, 288)
        assertEquals(50, plan10.sampleTimesMs.size)
        assertEquals(1_000L, plan10.sampleTimesMs.first())
        assertEquals(5_900L, plan10.sampleTimesMs.last())
        assertEquals(5_000, plan10.durationsMs.sum())
        assertTrue(plan10.durationsMs.all { it == 100 })

        // 12fps x 5 detik = 60 frame
        val plan12 = planVideoFrames(TrimRange(0, 5_000), 12, 512, 288)
        assertEquals(60, plan12.sampleTimesMs.size)
        assertEquals(5_000, plan12.durationsMs.sum())

        // 15fps x 5 detik = 75 frame
        val plan15 = planVideoFrames(TrimRange(0, 5_000), 15, 512, 288)
        assertEquals(75, plan15.sampleTimesMs.size)
        assertEquals(5_000, plan15.durationsMs.sum())
        assertTrue(plan15.durationsMs.all { it >= WaSpec.ANIM_MIN_FRAME_MS })

        // fps di luar pilihan di-snap ke terdekat (24 -> 15, 11 -> 10/12)
        assertEquals(75, planVideoFrames(TrimRange(0, 5_000), 24, 512, 288)
            .sampleTimesMs.size)
    }

    @Test
    fun capSeratusFrameDurasiDigabungTotalTetap() {
        // 15fps x 10 detik = 150 diinginkan, tersimpan maks 100,
        // total durasi tetap persis 10 detik (durasi digabung).
        val plan = planVideoFrames(TrimRange(0, 10_000), 15, 512, 512)
        assertEquals(100, plan.sampleTimesMs.size)
        assertEquals(100, plan.durationsMs.size)
        assertEquals(10_000, plan.durationsMs.sum())
        assertTrue(plan.durationsMs.all { it == 100 })
        // 12fps x 10 detik = 120 -> 100 frame durasi 100ms
        val plan12 = planVideoFrames(TrimRange(5_000, 10_000), 12, 512, 288)
        assertEquals(100, plan12.sampleTimesMs.size)
        assertEquals(10_000, plan12.durationsMs.sum())
        assertEquals(5_000L, plan12.sampleTimesMs.first())
        // 10fps x 10 detik = 100 pas, tidak di-cap
        assertEquals(100, planVideoFrames(TrimRange(0, 10_000), 10, 512, 288)
            .sampleTimesMs.size)
        // rentang pendek tetap minimal 2 frame
        val pendek = planVideoFrames(TrimRange(0, 100), 10, 512, 288)
        assertEquals(2, pendek.sampleTimesMs.size)
        assertEquals(100, pendek.durationsMs.sum())
    }

    @Test
    fun batasFrameDanPiksel() {
        // 512x512: 100 frame = 26,2 juta px < 48 juta, cap dari jumlah frame
        assertEquals(100, maxVideoFrames(512, 512))
        assertEquals(100, maxVideoFrames(512, 288))
        // frame raksasa (tidak mungkin dari mesin, tapi batas piksel bekerja)
        assertEquals(12, maxVideoFrames(2000, 2000))
        assertTrue(maxVideoFrames(8000, 8000) >= 2)
        // total piksel rencana terburuk di bawah batas AnimEngine
        val plan = planVideoFrames(TrimRange(0, 10_000), 15, 512, 512)
        val totalPixels = plan.sampleTimesMs.size.toLong() * 512 * 512
        assertTrue(totalPixels <= VIDEO_MAX_TOTAL_PIXELS)
    }

    @Test
    fun dimensiRotasiDanDownscale() {
        // landscape 1920x1080 -> 512x288
        assertEquals(512 to 288, scaledVideoDimensions(1920, 1080, 0))
        // portrait hasil rotasi 90: 1920x1080 rotasi 90 -> tampil 1080x1920 -> 288x512
        assertEquals(288 to 512, scaledVideoDimensions(1920, 1080, 90))
        assertEquals(288 to 512, scaledVideoDimensions(1920, 1080, 270))
        assertEquals(512 to 288, scaledVideoDimensions(1920, 1080, 180))
        // video kecil tidak diperbesar
        assertEquals(320 to 240, scaledVideoDimensions(320, 240, 0))
        // persegi 4K -> 512x512
        assertEquals(512 to 512, scaledVideoDimensions(3840, 3840, 0))
    }

    @Test
    fun pilihFrameVariableFrameRate() {
        // frame aktif: 0ms, 500ms, 2000ms (VFR/slideshow)
        val pts = listOf(0L, 500_000L, 2_000_000L)
        assertEquals(0, chooseFrameIndexForSlot(pts, 0))
        assertEquals(0, chooseFrameIndexForSlot(pts, 499_000))
        assertEquals(1, chooseFrameIndexForSlot(pts, 500_000))
        assertEquals(1, chooseFrameIndexForSlot(pts, 1_500_000))
        assertEquals(2, chooseFrameIndexForSlot(pts, 9_000_000))
        // slot sebelum frame pertama memakai frame pertama
        assertEquals(0, chooseFrameIndexForSlot(listOf(300_000L), 0))
        assertEquals(-1, chooseFrameIndexForSlot(emptyList(), 0))
    }

    @Test
    fun keputusanAudioDariCodecDanApi() {
        // tanpa track audio = tanpa suara, bukan error
        assertEquals(AudioPlan.TANPA_SUARA, decideAudioPlan(null, 34))
        assertEquals(AudioPlan.TANPA_SUARA, decideAudioPlan("", 34))
        // AAC remux .m4a di semua API
        assertEquals(AudioPlan.REMUX_M4A, decideAudioPlan("audio/mp4a-latm", 26))
        assertEquals(AudioPlan.REMUX_M4A, decideAudioPlan("audio/mp4a-latm", 34))
        // Opus remux .opus hanya API >= 29, di bawahnya transcode
        assertEquals(AudioPlan.REMUX_OPUS, decideAudioPlan("audio/opus", 29))
        assertEquals(AudioPlan.REMUX_OPUS, decideAudioPlan("audio/opus", 34))
        assertEquals(AudioPlan.TRANSCODE_AAC, decideAudioPlan("audio/opus", 28))
        assertEquals(AudioPlan.TRANSCODE_AAC, decideAudioPlan("audio/opus", 26))
        // codec lain transcode
        assertEquals(AudioPlan.TRANSCODE_AAC, decideAudioPlan("audio/mpeg", 34))
        assertEquals(AudioPlan.TRANSCODE_AAC, decideAudioPlan("audio/vorbis", 34))
        assertEquals(AudioPlan.TRANSCODE_AAC, decideAudioPlan("audio/amr-wb", 34))
        assertEquals(AudioPlan.TRANSCODE_AAC, decideAudioPlan("audio/ac3", 34))
        // bitrate raksasa: remux bakal > 1MB, transcode supaya lolos WA
        assertEquals(
            AudioPlan.TRANSCODE_AAC,
            decideAudioPlan("audio/mp4a-latm", 34, bitRateBps = 1_000_000, durationMs = 10_000),
        )
        // bitrate normal tetap remux (128kbps x 10dtk = 160KB)
        assertEquals(
            AudioPlan.REMUX_M4A,
            decideAudioPlan("audio/mp4a-latm", 34, bitRateBps = 128_000, durationMs = 10_000),
        )
        // ekstensi per jalur
        assertEquals("m4a", audioPlanExtension(AudioPlan.REMUX_M4A))
        assertEquals("opus", audioPlanExtension(AudioPlan.REMUX_OPUS))
        assertEquals("m4a", audioPlanExtension(AudioPlan.TRANSCODE_AAC))
        assertNull(audioPlanExtension(AudioPlan.TANPA_SUARA))
    }

    @Test
    fun sampleSebagianMasukTrimTetapDiambil() {
        val startUs = 2_000_000L
        val endUs = 12_000_000L
        val frameUs = 46_440L
        // selesai tepat sebelum start: tidak masuk
        assertFalse(
            audioSampleOverlapsTrim(startUs - frameUs, frameUs, startUs, endUs),
        )
        // sebagian masuk di batas awal (pts negatif relatif trim): masuk
        assertTrue(
            audioSampleOverlapsTrim(startUs - 21_814, frameUs, startUs, endUs),
        )
        assertTrue(audioSampleOverlapsTrim(startUs, frameUs, startUs, endUs))
        // sebagian masuk di batas akhir: masuk (rantai transcode yang
        // memotong tepat bila hasil remux melewati batas WA)
        assertTrue(
            audioSampleOverlapsTrim(endUs - 1_000, frameUs, startUs, endUs),
        )
        assertFalse(audioSampleOverlapsTrim(endUs, frameUs, startUs, endUs))
        // timestamp keluaran tidak pernah negatif
        assertEquals(0L, audioOutputPtsUs(-21_814, 0))
        assertEquals(24_626L, audioOutputPtsUs(24_626, 0))
        assertEquals(0L, audioOutputPtsUs(1_975_106, 2_000_000))
        assertEquals(21_546L, audioOutputPtsUs(2_021_546, 2_000_000))
    }

    @Test
    fun capPcmTranscodeDanResample() {
        // 10 detik 44,1kHz dikurangi satu frame AAC priming
        assertEquals(441_000 - 1024, capTranscodeSamples(10_000, 44_100))
        assertEquals(0, capTranscodeSamples(10, 44_100))
        // downmix stereo ke mono rata-rata
        val stereo = shortArrayOf(100, 300, -100, 100)
        assertEquals(listOf<Short>(200, 0), downmixToMono(stereo, 2).toList())
        assertEquals(
            listOf<Short>(1, 2, 3),
            downmixToMono(shortArrayOf(1, 2, 3), 1).toList(),
        )
        // resample 48k -> 44,1k memperpendek, 22,05k -> 44,1k menggandakan
        val input48 = ShortArray(48_000) { 1000 }
        assertEquals(44_100, resampleMono(input48, 48_000, 44_100).size)
        val input22 = ShortArray(22_050) { 500 }
        val up = resampleMono(input22, 22_050, 44_100)
        assertEquals(44_100, up.size)
        assertTrue(up.all { it == 500.toShort() })
        // rate sama = salinan utuh
        assertEquals(
            listOf<Short>(7, 8),
            resampleMono(shortArrayOf(7, 8), 44_100, 44_100).toList(),
        )
    }

    @Test
    fun pesanErrorSpesifik() {
        for (kind in VideoErrorKind.entries) {
            assertTrue(videoErrorMessage(kind).isNotBlank())
        }
        assertTrue(
            videoErrorMessage(VideoErrorKind.CODEC_VIDEO_TIDAK_DIDUKUNG, "video/av01")
                .contains("video/av01"),
        )
    }

    /**
     * Sequence packet NYATA file user (ffprobe 2026-12-15): pts pertama
     * -161134us, langkah 46440us (1024/22050 core HE-AAC), 177 packet
     * sampai 8012306us, edit list segment 8057ms media_time 161ms.
     * Fixture sintetis ini meniru struktur itu tanpa file user.
     */
    private fun packetNyataUser(): List<Long> =
        List(177) { -161_134L + it * 46_440L }

    @Test
    fun ptsNegatifPrimingDinormalisasiTanpaGeseran() {
        val raw = packetNyataUser()
        // Span audio tumpang tindih timeline video: geseran 0, sinkron
        // gambar terjaga; pts negatif bukan EOS dan bukan offset.
        assertEquals(
            0L,
            audioTimelineShiftUs(raw.first(), 8_218_000, 8_066_000),
        )
        val scan = analyzeAudioPts(raw, 0, 46_440, 0, 8_066_000)
        assertEquals(177, scan.totalScanned)
        // 3 packet priming sebelum 0 dibuang, packet -21814us sebagian
        // masuk tetap diambil sebagai sample pertama.
        assertEquals(174, scan.includedCount)
        assertEquals(3, scan.firstIncludedIndex)
        assertEquals(176, scan.lastIncludedIndex)
        assertEquals(-21_814L, scan.firstIncludedPtsUs)
        assertEquals(8_012_306L, scan.lastIncludedPtsUs)
        assertTrue(scan.monotonic)
        assertEquals(0L, scan.lateGapUs)
        assertEquals(8_058_746L, scan.predictedDurationUs)
        // Keluaran remux mulai 0 lalu naik tegas.
        assertEquals(0L, audioOutputPtsUs(scan.firstIncludedPtsUs ?: -1, 0))
        assertEquals(
            listOf(
                AudioAttempt.REMUX,
                AudioAttempt.TRANSCODE,
                AudioAttempt.TRANSCODE_SINTESIS,
            ),
            audioAttemptChain(AudioPlan.REMUX_M4A, scan),
        )
        assertNull(audioChainSkipReason(AudioPlan.REMUX_M4A, scan))
    }

    @Test
    fun trimDiTengahDenganPtsNegatif() {
        val raw = packetNyataUser()
        val scan = analyzeAudioPts(raw, 0, 46_440, 2_000_000, 5_000_000)
        assertEquals(66, scan.includedCount)
        assertEquals(46, scan.firstIncludedIndex)
        assertEquals(1_975_106L, scan.firstIncludedPtsUs)
        assertEquals(4_993_706L, scan.lastIncludedPtsUs)
        assertTrue(scan.monotonic)
        assertEquals(0L, scan.lateGapUs)
        // Sample pertama sebagian masuk: keluaran di-clamp ke 0.
        assertEquals(
            0L,
            audioOutputPtsUs(scan.firstIncludedPtsUs ?: -1, 2_000_000),
        )
    }

    @Test
    fun offsetPtsBesarDinormalisasiKeNol() {
        // Offset container +3600 detik: seluruh span di luar timeline
        // video, geseran = pts pertama, trim tengah tetap tepat.
        val rawPositif = List(177) { 3_600_000_000L + it * 46_440L }
        val shiftPositif = audioTimelineShiftUs(
            rawPositif.first(), 8_218_000, 8_066_000,
        )
        assertEquals(3_600_000_000L, shiftPositif)
        val scanPositif = analyzeAudioPts(
            rawPositif, shiftPositif, 46_440, 2_000_000, 5_000_000,
        )
        assertEquals(65, scanPositif.includedCount)
        assertEquals(1_996_920L, scanPositif.firstIncludedPtsUs)
        assertTrue(scanPositif.monotonic)

        // Offset container -3600 detik: span seluruhnya sebelum video.
        val rawNegatif = List(177) { -3_600_000_000L + it * 46_440L }
        val shiftNegatif = audioTimelineShiftUs(
            rawNegatif.first(), 8_218_000, 8_066_000,
        )
        assertEquals(-3_600_000_000L, shiftNegatif)
        val scanNegatif = analyzeAudioPts(
            rawNegatif, shiftNegatif, 46_440, 0, 8_066_000,
        )
        assertEquals(174, scanNegatif.includedCount)
        assertEquals(0L, scanNegatif.firstIncludedPtsUs)

        // Audio mulai sebelum video (pre-roll 3 detik, span tumpang
        // tindih): bukan offset, trim 0 mengambil posisi yang sinkron.
        assertEquals(
            0L,
            audioTimelineShiftUs(-3_000_000, 11_000_000, 8_000_000),
        )
        // Tidak ada sample: tidak digeser.
        assertEquals(0L, audioTimelineShiftUs(null, 8_000_000, 8_000_000))
        // Durasi audio tidak diketahui + pts jauh negatif: offset.
        assertEquals(
            -3_600_000_000L,
            audioTimelineShiftUs(-3_600_000_000L, 0, 8_066_000),
        )
        // Basis remux: sample pertama selalu pts 0 (tanpa edit list).
        assertEquals(0L, audioRemuxBaseUs(-21_814, 0))
        assertEquals(46_440L, audioRemuxBaseUs(46_440, 0))
        assertEquals(2_000_000L, audioRemuxBaseUs(1_975_106, 2_000_000))
    }

    @Test
    fun ptsNormalDanAudioMulaiTerlambat() {
        // Normal mulai 0.
        val normal = List(100) { it * 23_220L }
        assertEquals(0L, audioTimelineShiftUs(0, 2_322_000, 8_000_000))
        val scanNormal = analyzeAudioPts(normal, 0, 23_220, 0, 8_000_000)
        assertEquals(100, scanNormal.includedCount)
        assertEquals(0L, scanNormal.lateGapUs)

        // Audio mulai terlambat 3 detik di dalam rentang: jeda awal
        // dipertahankan lewat transcode (remux akan bikin edit list).
        val terlambat = List(100) { 3_000_000L + it * 46_440L }
        assertEquals(
            0L,
            audioTimelineShiftUs(3_000_000, 4_644_000, 8_066_000),
        )
        val scanTerlambat = analyzeAudioPts(
            terlambat, 0, 46_440, 0, 8_066_000,
        )
        assertEquals(100, scanTerlambat.includedCount)
        assertEquals(3_000_000L, scanTerlambat.lateGapUs)
        assertEquals(
            listOf(AudioAttempt.TRANSCODE, AudioAttempt.TRANSCODE_SINTESIS),
            audioAttemptChain(AudioPlan.REMUX_M4A, scanTerlambat),
        )
        assertTrue(
            audioChainSkipReason(AudioPlan.REMUX_M4A, scanTerlambat)
                ?.startsWith("audio_mulai_terlambat") == true,
        )

        // Audio baru mulai sesudah trim tetapi masih di dalam video:
        // nol sample masuk trim (error spesifik di awal), bukan digeser.
        val sesudahTrim = List(100) { 20_000_000L + it * 46_440L }
        assertEquals(
            0L,
            audioTimelineShiftUs(20_000_000, 4_644_000, 60_000_000),
        )
        val scanKosong = analyzeAudioPts(
            sesudahTrim, 0, 46_440, 0, 10_000_000,
        )
        assertEquals(0, scanKosong.includedCount)
        assertEquals(-1, scanKosong.firstIncludedIndex)
        assertNull(scanKosong.firstIncludedPtsUs)
    }

    @Test
    fun ptsTidakMonotonLangsungSintesis() {
        // Pts melompat mundur di tengah rentang: muxer/decoder normal
        // tidak bisa dipercaya, rantai langsung ke timestamp sintesis
        // dari urutan sample.
        val raw = listOf(
            0L, 46_440L, 92_880L, 46_440L, 139_320L, 185_760L,
        )
        val scan = analyzeAudioPts(raw, 0, 46_440, 0, 8_000_000)
        assertEquals(6, scan.includedCount)
        assertFalse(scan.monotonic)
        assertEquals(
            listOf(AudioAttempt.TRANSCODE_SINTESIS),
            audioAttemptChain(AudioPlan.REMUX_M4A, scan),
        )
        assertEquals(
            "pts_tidak_monoton",
            audioChainSkipReason(AudioPlan.REMUX_M4A, scan),
        )
        // Timestamp sintesis naik tegas dari awal trim per urutan.
        assertEquals(2_000_000L, syntheticAudioPtsUs(0, 46_440, 2_000_000))
        assertEquals(2_046_440L, syntheticAudioPtsUs(1, 46_440, 2_000_000))
        assertEquals(2_092_880L, syntheticAudioPtsUs(2, 46_440, 2_000_000))
        // Duplikat pts juga tidak monoton untuk muxer.
        val duplikat = analyzeAudioPts(
            listOf(0L, 46_440L, 46_440L), 0, 46_440, 0, 8_000_000,
        )
        assertFalse(duplikat.monotonic)
    }

    @Test
    fun rantaiCadanganDanBatasDurasi() {
        val scanNormal = analyzeAudioPts(
            List(100) { it * 46_440L }, 0, 46_440, 0, 8_000_000,
        )
        // Codec transcode: transcode lalu sintesis.
        assertEquals(
            listOf(AudioAttempt.TRANSCODE, AudioAttempt.TRANSCODE_SINTESIS),
            audioAttemptChain(AudioPlan.TRANSCODE_AAC, scanNormal),
        )
        assertEquals(
            emptyList<AudioAttempt>(),
            audioAttemptChain(AudioPlan.TANPA_SUARA, scanNormal),
        )
        // Trim persis 10 detik + sample sebagian di akhir: perkiraan
        // hasil remux >10 detik, transcode memotong PCM tepat.
        val rawSepuluh = List(220) { it * 46_440L }
        val scanSepuluh = analyzeAudioPts(
            rawSepuluh, 0, 46_440, 0, 10_000_000,
        )
        assertTrue(scanSepuluh.predictedDurationUs > 10_000_000)
        assertEquals(
            listOf(AudioAttempt.TRANSCODE, AudioAttempt.TRANSCODE_SINTESIS),
            audioAttemptChain(AudioPlan.REMUX_M4A, scanSepuluh),
        )
        // Durasi hasil menyimpang jauh (mis. timescale HE-AAC salah
        // membuat durasi dua kali lipat) terdeteksi untuk fallback.
        assertTrue(audioDurationMismatch(8_066, 16_132))
        assertTrue(audioDurationMismatch(8_066, 3_000))
        assertFalse(audioDurationMismatch(8_066, 8_043))
        assertFalse(audioDurationMismatch(8_066, 8_500))
        assertFalse(audioDurationMismatch(0, 8_066))
    }

    @Test
    fun heAacCoreVsKeluaranDanCsdSintesis() {
        // Durasi frame dari rate core extractor: 1024/22050 = 46440us,
        // sama dengan 2048 sample keluaran 44100Hz.
        assertEquals(46_439L, audioFrameDurationUs("audio/mp4a-latm", 22_050))
        assertEquals(23_219L, audioFrameDurationUs("audio/mp4a-latm", 44_100))
        assertEquals(20_000L, audioFrameDurationUs("audio/opus", 48_000))

        // ASC HE-AAC eksplisit: AOT 5, core 22050 stereo, ekstensi
        // 44100. Extractor melaporkan core, muxer harus keluaran.
        val he = parseAacAudioSpecificConfig(
            byteArrayOf(0x2B, 0x92.toByte(), 0x08),
        )
        assertEquals(5, he?.objectType)
        assertEquals(22_050, he?.coreSampleRate)
        assertEquals(2, he?.coreChannels)
        assertEquals(44_100, he?.outputSampleRate)
        assertEquals(2, he?.outputChannels)
        assertTrue(he?.isHeAac == true)

        // ASC HE-AAC PS: AOT 29, core 22050 mono -> keluaran 44100 stereo.
        val ps = parseAacAudioSpecificConfig(
            byteArrayOf(0xEB.toByte(), 0x8A.toByte(), 0x08),
        )
        assertEquals(29, ps?.objectType)
        assertEquals(22_050, ps?.coreSampleRate)
        assertEquals(1, ps?.coreChannels)
        assertEquals(44_100, ps?.outputSampleRate)
        assertEquals(2, ps?.outputChannels)

        // ASC AAC LC 22050 mono = 13 88, keluaran sama dengan core.
        val lc = parseAacAudioSpecificConfig(
            byteArrayOf(0x13, 0x88.toByte()),
        )
        assertEquals(2, lc?.objectType)
        assertEquals(22_050, lc?.outputSampleRate)
        assertEquals(1, lc?.outputChannels)
        assertFalse(lc?.isHeAac == true)
        assertNull(parseAacAudioSpecificConfig(byteArrayOf(0x13)))
        assertNull(parseAacAudioSpecificConfig(ByteArray(0)))

        // csd-0 sintesis bila hilang (kasus lama tetap tertutup).
        assertEquals(
            listOf<Byte>(0x13, 0x88.toByte()),
            aacAudioSpecificConfig(2, 22_050, 1)?.toList(),
        )
        assertEquals(
            listOf<Byte>(0x12, 0x10),
            aacAudioSpecificConfig(2, 44_100, 2)?.toList(),
        )
        assertNull(aacAudioSpecificConfig(2, 12_345, 1))
        assertEquals(7, aacSampleRateIndex(22_050))
        assertEquals(22_050, aacSampleRateFromIndex(7))
        assertEquals(0, aacSampleRateFromIndex(15))
    }

    @Test
    fun segmenPcmTrimDanBatasSalin() {
        // Chunk mulai sebelum trim: bagian awal dilewati, tanpa pad.
        val sebelum = pcmSegmentOverlap(
            chunkStartUs = -21_814, chunkFrames = 2048, sampleRate = 44_100,
            startUs = 0, endUs = 8_066_000, assembledUntilUs = 0,
        )
        assertEquals(962, sebelum.skipFrames)
        assertEquals(1086, sebelum.takeFrames)
        assertEquals(0L, sebelum.padUs)
        // Chunk mulai terlambat 3 detik: hening diisi supaya sinkron.
        val terlambat = pcmSegmentOverlap(
            chunkStartUs = 3_000_000, chunkFrames = 2048, sampleRate = 44_100,
            startUs = 0, endUs = 8_066_000, assembledUntilUs = 0,
        )
        assertEquals(0, terlambat.skipFrames)
        assertEquals(2048, terlambat.takeFrames)
        assertEquals(3_000_000L, terlambat.padUs)
        // Chunk melewati akhir trim: dipotong tepat di akhir.
        val akhir = pcmSegmentOverlap(
            chunkStartUs = 7_990_000, chunkFrames = 4410, sampleRate = 44_100,
            startUs = 0, endUs = 8_000_000, assembledUntilUs = 7_990_000,
        )
        assertEquals(441, akhir.takeFrames)
        assertEquals(0L, akhir.padUs)
        // Chunk seluruhnya di luar trim: tidak diambil.
        assertEquals(
            0,
            pcmSegmentOverlap(9_000_000, 2048, 44_100, 0, 8_000_000, 0)
                .takeFrames,
        )
        // Batas salin video ke cache lokal.
        assertTrue(videoCopySizeAllowed(294_697))
        assertTrue(videoCopySizeAllowed(VIDEO_COPY_MAX_BYTES))
        assertFalse(videoCopySizeAllowed(VIDEO_COPY_MAX_BYTES + 1))
        assertFalse(videoCopySizeAllowed(0))
    }
}
