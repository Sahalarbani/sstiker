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
    fun sampleAudioRentangTrim() {
        val startUs = 2_000_000L
        val endUs = 12_000_000L
        val frameUs = 23_000L
        // sebelum start dibuang
        assertFalse(audioSampleIncluded(1_990_000, startUs, endUs, frameUs))
        // tepat di start masuk
        assertTrue(audioSampleIncluded(2_000_000, startUs, endUs, frameUs))
        // frame terakhir yang selesai tepat di end masuk
        assertTrue(audioSampleIncluded(endUs - frameUs, startUs, endUs, frameUs))
        // frame yang melewati end dibuang (durasi file tidak > 10 detik)
        assertFalse(audioSampleIncluded(endUs - 1_000, startUs, endUs, frameUs))
        assertFalse(audioSampleIncluded(endUs, startUs, endUs, frameUs))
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

    @Test
    fun fallbackRemuxGagalKeTranscode() {
        // Bug v1.3.0: remux AAC gagal berbentuk Fail tidak pernah
        // fallback. Sekarang Fail DAN Exception sama-sama fallback.
        assertTrue(
            shouldFallbackToTranscode(
                AudioPlan.REMUX_M4A, AudioFailureKind.REMUX_FAIL,
            ),
        )
        assertTrue(
            shouldFallbackToTranscode(
                AudioPlan.REMUX_M4A, AudioFailureKind.REMUX_EXCEPTION,
            ),
        )
        assertTrue(
            shouldFallbackToTranscode(
                AudioPlan.REMUX_OPUS, AudioFailureKind.REMUX_FAIL,
            ),
        )
        // Batal tidak fallback ke jalur apa pun
        assertFalse(
            shouldFallbackToTranscode(
                AudioPlan.REMUX_M4A, AudioFailureKind.CANCELLED,
            ),
        )
        // Transcode gagal = error akhir, tidak ada cadangan lagi
        assertFalse(
            shouldFallbackToTranscode(
                AudioPlan.TRANSCODE_AAC, AudioFailureKind.TRANSCODE_FAIL,
            ),
        )
        assertFalse(
            shouldFallbackToTranscode(
                AudioPlan.TANPA_SUARA, AudioFailureKind.REMUX_FAIL,
            ),
        )
        // Urutan percobaan: remux lalu transcode; transcode sendirian
        assertEquals(
            listOf(AudioPlan.REMUX_M4A, AudioPlan.TRANSCODE_AAC),
            audioAttemptPlans(AudioPlan.REMUX_M4A),
        )
        assertEquals(
            listOf(AudioPlan.REMUX_OPUS, AudioPlan.TRANSCODE_AAC),
            audioAttemptPlans(AudioPlan.REMUX_OPUS),
        )
        assertEquals(
            listOf(AudioPlan.TRANSCODE_AAC),
            audioAttemptPlans(AudioPlan.TRANSCODE_AAC),
        )
    }

    @Test
    fun strategiSeekAudioTanpaSeekDiAwal() {
        // Log HP user 2026-12-15: seekTo(0, PREVIOUS_SYNC) membuat
        // sampleTime langsung -1, terlihat=0 di remux dan transcode.
        assertEquals(
            AudioSeekStrategy.TANPA_SEEK, initialAudioSeekStrategy(0),
        )
        assertEquals(
            AudioSeekStrategy.TANPA_SEEK, initialAudioSeekStrategy(-5),
        )
        assertEquals(AudioSeekStrategy.SEEK, initialAudioSeekStrategy(1))
        assertEquals(AudioSeekStrategy.SEEK, initialAudioSeekStrategy(2_000))
        // Sesudah seek nol sample -> scan ulang extractor segar
        assertTrue(
            shouldRetryAudioScan(AudioSeekStrategy.SEEK, -1, 0),
        )
        assertTrue(
            shouldRetryAudioScan(AudioSeekStrategy.SEEK, 8_066_000, 0),
        )
        // Seek yang menemukan sample tidak diulang
        assertFalse(
            shouldRetryAudioScan(AudioSeekStrategy.SEEK, 1_900_000, 12),
        )
        // Sudah scan dari awal: mengulang tidak mengubah apa pun
        assertFalse(
            shouldRetryAudioScan(AudioSeekStrategy.TANPA_SEEK, -1, 0),
        )
        assertFalse(
            shouldRetryAudioScan(AudioSeekStrategy.SCAN_ULANG, -1, 0),
        )
        assertEquals(
            "tanpa_seek",
            audioSeekStrategyLogName(AudioSeekStrategy.TANPA_SEEK),
        )
        assertEquals("seek", audioSeekStrategyLogName(AudioSeekStrategy.SEEK))
        assertEquals(
            "scan_ulang",
            audioSeekStrategyLogName(AudioSeekStrategy.SCAN_ULANG),
        )
    }

    @Test
    fun offsetPtsAudioDanCsdAac22050Mono() {
        // pts normal: sample pertama di start / sebelum start / audio
        // mulai terlambat di dalam rentang -> tidak digeser
        assertEquals(0L, audioPtsShiftUs(0, 0, 8_066_000))
        assertEquals(0L, audioPtsShiftUs(1_900_000, 2_000_000, 10_066_000))
        assertEquals(0L, audioPtsShiftUs(3_000_000, 0, 8_066_000))
        // offset container: pts pertama jauh sesudah end -> digeser ke start
        assertEquals(
            3_600_000_000L,
            audioPtsShiftUs(3_600_000_000L, 0, 8_066_000),
        )
        assertEquals(
            3_600_000_000L - 2_000_000L,
            audioPtsShiftUs(3_600_000_000L, 2_000_000, 10_066_000),
        )
        // tidak ada sample -> tidak digeser
        assertEquals(0L, audioPtsShiftUs(-1, 0, 8_066_000))
        // csd-0 AAC LC 22050Hz mono (kasus nyata user) = 13 88
        assertEquals(
            listOf<Byte>(0x13, 0x88.toByte()),
            aacAudioSpecificConfig(2, 22_050, 1)?.toList(),
        )
        // AAC LC 44100 stereo = 12 10
        assertEquals(
            listOf<Byte>(0x12, 0x10),
            aacAudioSpecificConfig(2, 44_100, 2)?.toList(),
        )
        assertNull(aacAudioSpecificConfig(2, 12_345, 1))
        assertNull(aacAudioSpecificConfig(2, 22_050, 0))
        assertEquals(7, aacSampleRateIndex(22_050))
        assertEquals(-1, aacSampleRateIndex(12_345))
    }
}
