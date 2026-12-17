package com.arbdevai.sstiker

import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Logika murni mesin video (Bagian 1 v1.3.0): rencana frame, clamp trim,
 * keputusan remux/transcode audio, resample. Tanpa Android API supaya bisa
 * di-unit-test di JVM. Mesin Android-nya di VideoEngine.kt.
 *
 * Batas memori mengikuti AnimEngine yang sudah ada: maks 100 frame tersimpan,
 * sisi terpanjang maks 512, total piksel maks 48 juta. Hitungan terburuk:
 * 100 frame 512x512 ARGB_8888 = 100 x 262.144 px = 26,2 juta px (di bawah
 * 48 juta) = 104.857.600 byte (~100 MB) bila videonya persegi penuh.
 * Video 16:9 jadi 512x288 = 147.456 px/frame, 100 frame = 14,7 juta px
 * (~59 MB). Frame didecode dan diperkecil satu per satu, tidak ada bitmap
 * resolusi asli yang disimpan.
 */
const val VIDEO_MAX_FRAMES = 100
const val VIDEO_MAX_TOTAL_PIXELS = 48_000_000L
const val VIDEO_MAX_SIDE = 512
val VIDEO_FPS_CHOICES = listOf(10, 12, 15)

/** Rentang trim valid: [startMs, startMs + durationMs), durasi <= 10 detik. */
data class TrimRange(val startMs: Long, val durationMs: Long) {
    val endMs: Long get() = startMs + durationMs
}

/**
 * Clamp trim ke durasi video + maks 10 detik (aturan WA animasi & suara).
 * Null bila video durasinya 0, start di luar video, atau hasil rentang
 * terlalu pendek untuk 2 frame minimum WA (2 x 8ms).
 */
fun clampTrim(videoDurationMs: Long, startMs: Long, durationMs: Long): TrimRange? {
    if (videoDurationMs <= 0) return null
    if (startMs >= videoDurationMs) return null
    val start = startMs.coerceAtLeast(0)
    val duration = min(
        min(durationMs, WaSpec.ANIM_MAX_MS.toLong()),
        videoDurationMs - start,
    )
    if (duration < WaSpec.ANIM_MIN_FRAME_MS * 2L) return null
    return TrimRange(start, duration)
}

/** Dimensi frame tersimpan: rotasi metadata diterapkan, sisi maks 512. */
fun scaledVideoDimensions(
    srcWidth: Int,
    srcHeight: Int,
    rotationDegrees: Int,
    maxSide: Int = VIDEO_MAX_SIDE,
): Pair<Int, Int> {
    val w = srcWidth.coerceAtLeast(1)
    val h = srcHeight.coerceAtLeast(1)
    val rotation = ((rotationDegrees % 360) + 360) % 360
    val displayW = if (rotation == 90 || rotation == 270) h else w
    val displayH = if (rotation == 90 || rotation == 270) w else h
    val longest = maxOf(displayW, displayH)
    if (longest <= maxSide) return displayW to displayH
    val scale = maxSide.toDouble() / longest
    return (displayW * scale).roundToInt().coerceAtLeast(1) to
        (displayH * scale).roundToInt().coerceAtLeast(1)
}

/** Batas jumlah frame dari 100 frame + total piksel AnimEngine. */
fun maxVideoFrames(frameWidth: Int, frameHeight: Int): Int {
    val pixels = frameWidth.coerceAtLeast(1).toLong() * frameHeight.coerceAtLeast(1)
    val byPixels = (VIDEO_MAX_TOTAL_PIXELS / pixels).toInt()
    return min(VIDEO_MAX_FRAMES, byPixels).coerceAtLeast(2)
}

/** Rencana sampling frame: waktu ambil absolut (ms) + durasi tampil (ms). */
data class VideoFramePlan(
    val sampleTimesMs: List<Long>,
    val durationsMs: List<Int>,
)

/**
 * Rencana frame rentang trim pada fps pilihan 10/12/15 (nilai lain di-snap
 * ke pilihan terdekat). Jumlah frame di-cap [maxVideoFrames]: 15fps x 10dtk
 * = 150 frame diinginkan, tersimpan 100, durasi frame yang dilewati
 * digabung ke frame tersimpan sehingga total durasi tetap persis rentang
 * trim. Durasi dibagi semerata mungkin (selisih maks 1ms antar frame),
 * tiap frame >= 8ms (aturan WA), minimal 2 frame.
 */
fun planVideoFrames(
    trim: TrimRange,
    fps: Int,
    frameWidth: Int,
    frameHeight: Int,
): VideoFramePlan {
    val snappedFps = VIDEO_FPS_CHOICES.minByOrNull { kotlin.math.abs(it - fps) } ?: 12
    val desired = ceil(trim.durationMs * snappedFps / 1000.0).toInt()
    val byMinDuration = (trim.durationMs / WaSpec.ANIM_MIN_FRAME_MS).toInt()
    val count = desired
        .coerceAtMost(maxVideoFrames(frameWidth, frameHeight))
        .coerceAtMost(byMinDuration)
        .coerceAtLeast(2)
    val base = (trim.durationMs / count).toInt()
    val remainder = (trim.durationMs % count).toInt()
    val durations = List(count) { i -> base + if (i < remainder) 1 else 0 }
    val sampleTimes = ArrayList<Long>(count)
    var cursor = trim.startMs
    for (duration in durations) {
        sampleTimes.add(cursor)
        cursor += duration
    }
    return VideoFramePlan(sampleTimes, durations)
}

/**
 * Indeks frame sumber yang aktif pada [slotUs]: pts terbesar yang <= slot
 * (menangani variable frame rate). Slot sebelum frame pertama memakai
 * frame pertama. -1 bila tidak ada frame. [sortedPtsUs] harus terurut naik.
 */
fun chooseFrameIndexForSlot(sortedPtsUs: List<Long>, slotUs: Long): Int {
    if (sortedPtsUs.isEmpty()) return -1
    var lo = 0
    var hi = sortedPtsUs.size - 1
    var best = 0
    while (lo <= hi) {
        val mid = (lo + hi) / 2
        if (sortedPtsUs[mid] <= slotUs) {
            best = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return best
}

enum class AudioPlan { TANPA_SUARA, REMUX_M4A, REMUX_OPUS, TRANSCODE_AAC }

/** Perkiraan ukuran byte audio dari bitrate; 0 bila bitrate tidak diketahui. */
fun estimateAudioBytes(bitRateBps: Int, durationMs: Long): Long {
    if (bitRateBps <= 0 || durationMs <= 0) return 0
    return bitRateBps.toLong() * durationMs / 8000
}

/**
 * Keputusan jalur audio dari codec + level API:
 * - tidak ada track audio -> TANPA_SUARA (bukan error)
 * - AAC (audio/mp4a-latm) -> remux ke .m4a tanpa re-encode
 * - Opus -> remux ke .opus (muxer OGG hanya API >= 29), di bawah itu
 *   transcode AAC
 * - codec lain (MP3, Vorbis, AMR, AC3, ...) -> transcode AAC mono 64kbps
 * - bitrate sangat tinggi sampai perkiraan hasil > 950.000 byte (batas WA 1.000.000)
 *   -> transcode AAC supaya hasil tetap lolos validateSound
 */
fun decideAudioPlan(
    audioMime: String?,
    sdkInt: Int,
    bitRateBps: Int = 0,
    durationMs: Long = 0,
): AudioPlan {
    val mime = audioMime?.lowercase()?.substringBefore(';')?.trim()
    if (mime.isNullOrEmpty()) return AudioPlan.TANPA_SUARA
    if (estimateAudioBytes(bitRateBps, durationMs) > 950_000) {
        return AudioPlan.TRANSCODE_AAC
    }
    return when (mime) {
        "audio/mp4a-latm" -> AudioPlan.REMUX_M4A
        "audio/opus" -> if (sdkInt >= 29) AudioPlan.REMUX_OPUS else AudioPlan.TRANSCODE_AAC
        else -> AudioPlan.TRANSCODE_AAC
    }
}

/**
 * Normalisasi timeline audio (v1.3.3, pipeline tahan kondisi).
 *
 * Bukti file asli user (TikTok MP4, ffprobe + log HP 2026-12-15): packet
 * audio AAC pertama pts=-161134us, langkah 46440us (1024/22050 core
 * HE-AAC), ada edit list (segment 8057ms, media_time 7106/44100=161ms).
 * Pts negatif itu SAH (priming/edit list), bukan akhir file: sentinel
 * EOS Android adalah sampleTrackIndex<0 / advance() false, sedangkan
 * sampleTime -1 hanyalah satu nilai pts yang mungkin. Kode lama
 * berhenti di rawPtsUs<0 sehingga remux terlihat 0 dan transcode tidak
 * mengumpan sample negatif; dugaan seek v1.3.2 gugur.
 *
 * Aturan geseran KONSTAN (sinkron gambar terjaga, bukan per-sample):
 * - Timeline presentasi normal, termasuk pts negatif kecil priming dan
 *   audio yang mulai terlambat di dalam durasi video: geseran 0. Sample
 *   yang sebagian masuk rentang trim tetap diambil, timestamp keluaran
 *   di-clamp tidak pernah negatif.
 * - Seluruh span audio berada di luar timeline video [0, durasiVideo]
 *   (offset container besar, mis. pts mulai 3600 detik atau -3600
 *   detik) dan durasinya masuk akal untuk video itu: geseran = pts
 *   pertama, sehingga audio mulai di 0 dan trim di tengah tetap
 *   memotong posisi yang benar.
 */
fun audioTimelineShiftUs(
    firstPtsUs: Long?,
    audioDurationUs: Long,
    videoDurationUs: Long,
): Long {
    if (firstPtsUs == null || videoDurationUs <= 0) return 0
    val audioEndUs = if (audioDurationUs > 0) firstPtsUs + audioDurationUs else null
    val entirelyAfter = firstPtsUs > videoDurationUs
    // Durasi audio tidak diketahui dan pts pertama jauh negatif: offset
    // container, bukan priming (priming hanya sepersekian detik).
    val entirelyBefore = (audioEndUs != null && audioEndUs <= 0) ||
        (audioDurationUs <= 0 && firstPtsUs < -10_000_000)
    if (!entirelyAfter && !entirelyBefore) return 0
    // Span di luar video tetapi jauh lebih panjang dari videonya lebih
    // mungkin audio memang di luar rentang daripada offset container.
    if (audioDurationUs > videoDurationUs + 10_000_000) return 0
    return firstPtsUs
}

/**
 * Durasi satu frame audio (us) untuk keputusan sample sebagian masuk
 * trim. AAC 1024 sample per frame pada sample rate CORE extractor:
 * HE-AAC sr core 22050 menghasilkan 46440us, sama dengan 2048 sample
 * output 44100Hz. Opus/AMR nominal 20ms, MP3 1152 sample per frame.
 */
fun audioFrameDurationUs(audioMime: String?, sampleRate: Int): Long {
    val mime = audioMime?.lowercase()?.substringBefore(';')?.trim()
    return when (mime) {
        "audio/opus", "audio/amr-wb", "audio/amr-wb+", "audio/3gpp" -> 20_000
        "audio/mpeg" ->
            if (sampleRate > 0) 1152L * 1_000_000 / sampleRate else 26_000
        else ->
            if (sampleRate > 0) 1024L * 1_000_000 / sampleRate else 23_000
    }
}

/**
 * Sample masuk rentang trim bila intervalnya [pts, pts+durasiFrame)
 * tumpang tindih [start, end): sample sebagian di batas awal maupun
 * akhir tetap diambil (mis. pts -21814us durasi 46440us untuk trim
 * mulai 0). Durasi hasil yang melewati batas WA ditangani rantai
 * cadangan transcode, bukan dengan membuang sample diam-diam.
 */
fun audioSampleOverlapsTrim(
    effectivePtsUs: Long,
    frameDurationUs: Long,
    startUs: Long,
    endUs: Long,
): Boolean =
    effectivePtsUs < endUs &&
        effectivePtsUs + frameDurationUs.coerceAtLeast(1) > startUs

/** Timestamp keluaran remux: relatif awal trim, tidak pernah negatif. */
fun audioOutputPtsUs(effectivePtsUs: Long, startUs: Long): Long =
    (effectivePtsUs - startUs).coerceAtLeast(0)

/**
 * Basis timestamp keluaran remux: sample pertama hasil selalu di pts 0
 * supaya m4a tidak membawa edit list (syarat WA). Jeda awal kecil
 * (<=120ms, batas rantai cadangan) digeser ke 0; jeda lebih besar
 * ditangani transcode dengan hening supaya sinkron tetap terjaga.
 * Sample sebagian sebelum awal trim basisnya awal trim (di-clamp 0).
 */
fun audioRemuxBaseUs(firstIncludedPtsUs: Long, startUs: Long): Long =
    maxOf(startUs, firstIncludedPtsUs)

/** Hasil pre-scan sample audio di rentang trim sebelum jalur dipilih. */
data class AudioPreScan(
    val totalScanned: Int,
    val includedCount: Int,
    /** Indeks sample pertama/terakhir yang masuk trim; -1 bila kosong. */
    val firstIncludedIndex: Int,
    val lastIncludedIndex: Int,
    val firstIncludedPtsUs: Long?,
    val lastIncludedPtsUs: Long?,
    /** Pts sample masuk trim naik tegas (syarat muxer + decoder normal). */
    val monotonic: Boolean,
    /** Jeda hening di awal trim sebelum sample pertama; 0 bila pas. */
    val lateGapUs: Long,
    /** Perkiraan durasi file hasil dari sample masuk trim. */
    val predictedDurationUs: Long,
)

/**
 * Analisis daftar pts mentah hasil scan extractor (urutan container).
 * [shiftUs] dari [audioTimelineShiftUs]; pts efektif = mentah - shift.
 */
fun analyzeAudioPts(
    rawPtsUsList: List<Long>,
    shiftUs: Long,
    frameDurationUs: Long,
    startUs: Long,
    endUs: Long,
): AudioPreScan = analyzeAudioPts(
    rawPtsUsList.toLongArray(), rawPtsUsList.size,
    shiftUs, frameDurationUs, startUs, endUs,
)

/** Sama seperti di atas dari array primitif hasil scan extractor. */
fun analyzeAudioPts(
    rawPtsUsArray: LongArray,
    count: Int,
    shiftUs: Long,
    frameDurationUs: Long,
    startUs: Long,
    endUs: Long,
): AudioPreScan {
    val scanned = count.coerceIn(0, rawPtsUsArray.size)
    var included = 0
    var firstIndex = -1
    var lastIndex = -1
    var firstPts: Long? = null
    var lastPts: Long? = null
    var previousIncluded: Long? = null
    var monotonic = true
    for (index in 0 until scanned) {
        val effectivePtsUs = rawPtsUsArray[index] - shiftUs
        if (!audioSampleOverlapsTrim(effectivePtsUs, frameDurationUs, startUs, endUs)) {
            continue
        }
        included++
        if (firstIndex < 0) {
            firstIndex = index
            firstPts = effectivePtsUs
        }
        lastIndex = index
        lastPts = effectivePtsUs
        val previous = previousIncluded
        if (previous != null && effectivePtsUs <= previous) monotonic = false
        previousIncluded = effectivePtsUs
    }
    val first = firstPts
    val last = lastPts
    return AudioPreScan(
        totalScanned = scanned,
        includedCount = included,
        firstIncludedIndex = firstIndex,
        lastIncludedIndex = lastIndex,
        firstIncludedPtsUs = first,
        lastIncludedPtsUs = last,
        monotonic = monotonic,
        lateGapUs = if (first != null) (first - startUs).coerceAtLeast(0) else 0,
        predictedDurationUs = if (first != null && last != null) {
            (last + frameDurationUs.coerceAtLeast(1) - startUs).coerceAtLeast(0)
        } else {
            0
        },
    )
}

/** Satu lapis rantai cadangan audio. */
enum class AudioAttempt { REMUX, TRANSCODE, TRANSCODE_SINTESIS }

/**
 * Rantai cadangan audio: remux -> transcode -> decode timestamp
 * sintesis (pts dibuat dari urutan sample). Pre-scan menentukan titik
 * masuk berdasarkan bukti, bukan mencoba jalur yang sudah terbukti
 * akan gagal:
 * - pts tidak monoton: langsung sintesis (muxer/decoder normal menolak
 *   atau mengacaukan urutan).
 * - audio mulai terlambat >120ms di dalam trim: remux akan membuat
 *   edit list/jeda awal (WA minta m4a tanpa edit list), transcode
 *   mengisi hening di awal supaya sinkron.
 * - perkiraan hasil remux >10 detik (sample sebagian di akhir trim
 *   persis 10 detik): transcode memotong PCM tepat di akhir trim.
 * Kegagalan tiap lapis (selain batal) lanjut ke lapis berikutnya.
 */
fun audioAttemptChain(plan: AudioPlan, preScan: AudioPreScan): List<AudioAttempt> {
    if (plan == AudioPlan.TANPA_SUARA) return emptyList()
    if (!preScan.monotonic) return listOf(AudioAttempt.TRANSCODE_SINTESIS)
    if (plan == AudioPlan.TRANSCODE_AAC) {
        return listOf(AudioAttempt.TRANSCODE, AudioAttempt.TRANSCODE_SINTESIS)
    }
    if (preScan.lateGapUs > 120_000 ||
        preScan.predictedDurationUs > WaSpec.SOUND_MAX_MS * 1000
    ) {
        return listOf(AudioAttempt.TRANSCODE, AudioAttempt.TRANSCODE_SINTESIS)
    }
    return listOf(
        AudioAttempt.REMUX,
        AudioAttempt.TRANSCODE,
        AudioAttempt.TRANSCODE_SINTESIS,
    )
}

/** Sebab lapis awal dilewati, untuk log; null bila mulai dari remux. */
fun audioChainSkipReason(plan: AudioPlan, preScan: AudioPreScan): String? = when {
    plan == AudioPlan.TANPA_SUARA -> "tanpa_suara"
    !preScan.monotonic -> "pts_tidak_monoton"
    plan == AudioPlan.TRANSCODE_AAC -> "codec_transcode"
    preScan.lateGapUs > 120_000 -> "audio_mulai_terlambat_${preScan.lateGapUs}us"
    preScan.predictedDurationUs > WaSpec.SOUND_MAX_MS * 1000 ->
        "perkiraan_durasi_${preScan.predictedDurationUs}us"
    else -> null
}

/** Timestamp sintesis sample ke-[indexInTrim] dari urutan container. */
fun syntheticAudioPtsUs(indexInTrim: Int, frameDurationUs: Long, startUs: Long): Long =
    startUs + indexInTrim.coerceAtLeast(0) * frameDurationUs.coerceAtLeast(1)

/**
 * Durasi hasil menyimpang jauh dari perkiraan pre-scan (mis. remux
 * HE-AAC yang timescale-nya salah membuat durasi dua kali lipat, atau
 * decoder membuang separuh sample): lapis berikutnya harus mencoba.
 * Toleransi longgar supaya perbedaan priming/padding tidak memicu.
 */
fun audioDurationMismatch(expectedMs: Long, actualMs: Long): Boolean {
    if (expectedMs <= 0 || actualMs <= 0) return false
    val tolerance = maxOf(750L, expectedMs / 4)
    return kotlin.math.abs(actualMs - expectedMs) > tolerance
}

/** Batas salin video ke cache lokal sebelum ekstraksi (512 MB). */
const val VIDEO_COPY_MAX_BYTES = 512L * 1024 * 1024

fun videoCopySizeAllowed(sizeBytes: Long): Boolean =
    sizeBytes in 1..VIDEO_COPY_MAX_BYTES

/**
 * Potongan PCM decoder yang masuk rentang trim: berapa frame dilewati
 * di awal chunk (chunk mulai sebelum trim), berapa frame diambil, dan
 * berapa us hening yang harus diisi sebelum chunk (audio mulai
 * terlambat / jeda). [assembledUntilUs] adalah posisi timeline hasil
 * yang sudah terisi, relatif awal trim.
 */
data class PcmSegment(val skipFrames: Int, val takeFrames: Int, val padUs: Long)

fun pcmSegmentOverlap(
    chunkStartUs: Long,
    chunkFrames: Int,
    sampleRate: Int,
    startUs: Long,
    endUs: Long,
    assembledUntilUs: Long,
): PcmSegment {
    if (chunkFrames <= 0 || sampleRate <= 0 || endUs <= startUs) {
        return PcmSegment(0, 0, 0)
    }
    val chunkEndUs = chunkStartUs + chunkFrames.toLong() * 1_000_000 / sampleRate
    if (chunkEndUs <= startUs || chunkStartUs >= endUs) {
        return PcmSegment(chunkFrames, 0, 0)
    }
    // Posisi frame dibulatkan ke terdekat: truncasi membuat chunk utuh
    // 2048 frame terhitung 2047 karena durasi frame dalam us terpotong.
    fun frameAt(us: Long): Int =
        ((us - chunkStartUs).toDouble() * sampleRate / 1_000_000)
            .roundToInt().coerceIn(0, chunkFrames)
    val skipFrames = frameAt(maxOf(chunkStartUs, startUs))
    val takeEndUs = minOf(chunkEndUs, endUs)
    val takeFrames = (frameAt(takeEndUs) - skipFrames)
        .coerceIn(0, chunkFrames - skipFrames)
    val segmentStartUs = maxOf(chunkStartUs, startUs) - startUs
    val padUs = (segmentStartUs - assembledUntilUs).coerceAtLeast(0)
    return PcmSegment(skipFrames, takeFrames, padUs)
}

/** Konfigurasi AAC dari AudioSpecificConfig (csd-0). */
data class AacConfig(
    val objectType: Int,
    val coreSampleRate: Int,
    val coreChannels: Int,
    /** Rate/kanal keluaran decoder: HE-AAC SBR menggandakan rate core. */
    val outputSampleRate: Int,
    val outputChannels: Int,
) {
    val isHeAac: Boolean get() = objectType == 5 || objectType == 29
}

fun aacSampleRateFromIndex(index: Int): Int = when (index) {
    0 -> 96_000
    1 -> 88_200
    2 -> 64_000
    3 -> 48_000
    4 -> 44_100
    5 -> 32_000
    6 -> 24_000
    7 -> 22_050
    8 -> 16_000
    9 -> 12_000
    10 -> 11_025
    11 -> 8_000
    12 -> 7_350
    else -> 0
}

/**
 * Parse AudioSpecificConfig AAC (csd-0 extractor). HE-AAC eksplisit
 * (object type 5 SBR / 29 PS) membawa extension sampling frequency:
 * extractor Android melaporkan rate CORE (mis. 22050 mono) padahal
 * keluaran decoder 44100 stereo. Format muxer remux harus memakai
 * rate/kanal keluaran supaya container hasil sama dengan aslinya;
 * decoder transcode diberi format core + csd-0 apa adanya dan rate
 * aktualnya dibaca dari output format decoder. Null bila bytes tidak
 * cukup / tidak masuk akal.
 */
fun parseAacAudioSpecificConfig(bytes: ByteArray): AacConfig? {
    if (bytes.size < 2) return null
    var bitPos = 0
    fun readBits(count: Int): Int? {
        if (bitPos + count > bytes.size * 8) return null
        var value = 0
        repeat(count) {
            val byte = bytes[bitPos / 8].toInt() and 0xFF
            val bit = (byte shr (7 - bitPos % 8)) and 1
            value = (value shl 1) or bit
            bitPos++
        }
        return value
    }
    var objectType = readBits(5) ?: return null
    if (objectType == 31) {
        objectType = 32 + (readBits(6) ?: return null)
    }
    val sfIndex = readBits(4) ?: return null
    val coreRate = if (sfIndex == 15) {
        readBits(24) ?: return null
    } else {
        aacSampleRateFromIndex(sfIndex)
    }
    val channelConfig = readBits(4) ?: return null
    val coreChannels = if (channelConfig == 7) 8 else channelConfig
    if (coreRate <= 0 || coreChannels !in 1..8) return null
    var outputRate = coreRate
    var outputChannels = coreChannels
    if (objectType == 5 || objectType == 29) {
        val extSfIndex = readBits(4) ?: return null
        val extRate = if (extSfIndex == 15) {
            readBits(24) ?: return null
        } else {
            aacSampleRateFromIndex(extSfIndex)
        }
        if (extRate > 0) outputRate = extRate
        // Parametric stereo: core mono jadi stereo di keluaran.
        if (objectType == 29) outputChannels = 2
    }
    return AacConfig(objectType, coreRate, coreChannels, outputRate, outputChannels)
}


/** Indeks sample rate AudioSpecificConfig AAC; -1 bila tidak dikenal. */
fun aacSampleRateIndex(sampleRate: Int): Int = when (sampleRate) {
    96_000 -> 0
    88_200 -> 1
    64_000 -> 2
    48_000 -> 3
    44_100 -> 4
    32_000 -> 5
    24_000 -> 6
    22_050 -> 7
    16_000 -> 8
    12_000 -> 9
    11_025 -> 10
    8_000 -> 11
    7_350 -> 12
    else -> -1
}

/**
 * AudioSpecificConfig (csd-0) AAC 2 byte dari profil/sample rate/kanal,
 * untuk track AAC yang format extractor-nya tidak membawa csd-0 (muxer
 * MPEG-4 dan sebagian decoder menolak AAC tanpa csd-0). Null bila sample
 * rate/kanal/profil tidak valid. Contoh AAC LC 22050Hz mono = 13 88.
 */
fun aacAudioSpecificConfig(
    profile: Int,
    sampleRate: Int,
    channels: Int,
): ByteArray? {
    val index = aacSampleRateIndex(sampleRate)
    if (index < 0 || profile !in 1..4 || channels !in 1..7) return null
    val value = (profile shl 11) or (index shl 7) or (channels shl 3)
    return byteArrayOf((value shr 8).toByte(), value.toByte())
}

/** Ekstensi file hasil per jalur audio; null untuk tanpa suara. */
fun audioPlanExtension(plan: AudioPlan): String? = when (plan) {
    AudioPlan.TANPA_SUARA -> null
    AudioPlan.REMUX_M4A, AudioPlan.TRANSCODE_AAC -> "m4a"
    AudioPlan.REMUX_OPUS -> "opus"
}

/**
 * Batas sample PCM yang di-encode AAC: durasi trim dikurangi satu frame
 * AAC (1024 sample) untuk priming/padding encoder, supaya durasi file
 * hasil tidak melewati batas 10 detik.
 */
fun capTranscodeSamples(durationMs: Long, sampleRate: Int): Int {
    val total = durationMs * sampleRate / 1000
    return (total - 1024).coerceAtLeast(0).toInt()
}

/** Downmix PCM 16-bit interleaved ke mono (rata-rata kanal). */
fun downmixToMono(interleaved: ShortArray, channels: Int): ShortArray {
    if (channels <= 1) return interleaved.copyOf()
    val frames = interleaved.size / channels
    val out = ShortArray(frames)
    for (i in 0 until frames) {
        var sum = 0
        for (c in 0 until channels) sum += interleaved[i * channels + c]
        out[i] = (sum / channels).toShort()
    }
    return out
}

/** Resample mono linear; cukup untuk suara stiker. */
fun resampleMono(input: ShortArray, inRate: Int, outRate: Int): ShortArray {
    if (input.isEmpty() || inRate <= 0 || outRate <= 0) return ShortArray(0)
    if (inRate == outRate) return input.copyOf()
    val outLength = (input.size.toDouble() * outRate / inRate).roundToInt().coerceAtLeast(1)
    val out = ShortArray(outLength)
    for (i in 0 until outLength) {
        val pos = i.toDouble() * inRate / outRate
        val index = pos.toInt().coerceAtMost(input.size - 1)
        val frac = pos - index
        val next = if (index + 1 < input.size) input[index + 1].toInt() else input[index].toInt()
        out[i] = (input[index] + (next - input[index]) * frac).roundToInt().toShort()
    }
    return out
}

enum class VideoErrorKind {
    TIDAK_BISA_DIBUKA,
    FILE_RUSAK,
    TIDAK_ADA_VIDEO,
    CODEC_VIDEO_TIDAK_DIDUKUNG,
    DURASI_NOL,
    RENTANG_TIDAK_VALID,
    DECODE_GAGAL,
    AUDIO_GAGAL,
    MEMORI_PENUH,
}

/** Pesan error Bahasa Indonesia spesifik per sebab. Murni, di-unit-test. */
fun videoErrorMessage(kind: VideoErrorKind, mime: String? = null): String = when (kind) {
    VideoErrorKind.TIDAK_BISA_DIBUKA ->
        "Video tidak bisa dibuka. File mungkin sudah dipindah atau izinnya dicabut."
    VideoErrorKind.FILE_RUSAK ->
        "File video rusak atau bukan video yang valid."
    VideoErrorKind.TIDAK_ADA_VIDEO ->
        "File ini tidak punya track video (mungkin file audio)."
    VideoErrorKind.CODEC_VIDEO_TIDAK_DIDUKUNG ->
        "Codec video ${mime ?: "ini"} tidak didukung perangkat ini. " +
            "Coba video H.264/MP4 dari kamera atau galeri."
    VideoErrorKind.DURASI_NOL ->
        "Durasi video tidak terbaca (0 detik); file mungkin rusak atau streaming."
    VideoErrorKind.RENTANG_TIDAK_VALID ->
        "Rentang potong tidak valid untuk video ini."
    VideoErrorKind.DECODE_GAGAL ->
        "Video gagal didecode di tengah jalan. Coba rentang lain atau video lain."
    VideoErrorKind.AUDIO_GAGAL ->
        "Suara video gagal diambil. Stiker tetap bisa dibuat tanpa suara."
    VideoErrorKind.MEMORI_PENUH ->
        "Memori penuh saat memproses video. Coba rentang lebih pendek atau fps lebih rendah."
}
