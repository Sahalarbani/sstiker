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
 * - bitrate sangat tinggi sampai perkiraan hasil > 950KB (batas WA 1MB)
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

/** Jenis kegagalan jalur audio untuk keputusan fallback (v1.3.1). */
enum class AudioFailureKind {
    /** Kegagalan internal terstruktur dari remux (Fail), mis. 0 sample. */
    REMUX_FAIL,
    /** Exception tak terduga dari remux, mis. muxer menolak format. */
    REMUX_EXCEPTION,
    /** Transcode sendiri gagal: tidak ada jalur cadangan lagi. */
    TRANSCODE_FAIL,
    /** User membatalkan: tidak boleh lanjut ke jalur apa pun. */
    CANCELLED,
}

/**
 * Keputusan fallback audio (v1.3.1, bug kasus AAC 22050 mono): SEMUA
 * kegagalan remux — Fail internal maupun Exception — jatuh ke transcode
 * AAC. Sebelumnya Fail langsung dilempar keluar sehingga transcode tidak
 * pernah jalan. Batal tidak fallback, transcode gagal tidak fallback.
 */
fun shouldFallbackToTranscode(plan: AudioPlan, failure: AudioFailureKind): Boolean =
    plan != AudioPlan.TRANSCODE_AAC && plan != AudioPlan.TANPA_SUARA &&
        (failure == AudioFailureKind.REMUX_FAIL ||
            failure == AudioFailureKind.REMUX_EXCEPTION)

/** Urutan jalur audio yang dicoba: jalur awal, lalu transcode cadangan. */
fun audioAttemptPlans(initial: AudioPlan): List<AudioPlan> =
    if (initial == AudioPlan.TRANSCODE_AAC || initial == AudioPlan.TANPA_SUARA) {
        listOf(initial)
    } else {
        listOf(initial, AudioPlan.TRANSCODE_AAC)
    }

/**
 * Strategi memposisikan extractor audio (v1.3.2). Log HP user
 * 2026-12-15 membuktikan seekTo(0, SEEK_TO_PREVIOUS_SYNC) pada track
 * audio AAC container itu membuat sampleTime langsung -1 (terlihat=0 di
 * remux DAN transcode, csd-0 ada, pratinjau berbunyi): seek ke awal
 * melompat ke EOS. Jadi start 0 tidak seek sama sekali; start > 0 boleh
 * seek, tetapi bila hasilnya nol sample, ulangi extractor segar scan
 * dari awal membuang sample sebelum start (rentang maks 10 detik, scan
 * murah). Jangan mengandalkan SEEK_TO_PREVIOUS_SYNC untuk audio AAC.
 */
enum class AudioSeekStrategy { TANPA_SEEK, SEEK, SCAN_ULANG }

/** Strategi awal: start 0 tanpa seek, start > 0 seek. */
fun initialAudioSeekStrategy(startMs: Long): AudioSeekStrategy =
    if (startMs <= 0) AudioSeekStrategy.TANPA_SEEK else AudioSeekStrategy.SEEK

/**
 * Perlu scan ulang tanpa seek? Hanya sesudah percobaan SEEK yang
 * menghasilkan nol sample terlihat (sampleTime pertama -1 atau tidak
 * ada sample masuk loop). TANPA_SEEK/SCAN_ULANG sudah scan dari awal,
 * mengulanginya tidak mengubah apa pun.
 */
fun shouldRetryAudioScan(
    strategy: AudioSeekStrategy,
    firstPtsUs: Long,
    seen: Int,
): Boolean =
    strategy == AudioSeekStrategy.SEEK && (firstPtsUs < 0 || seen == 0)

/** Nama strategi untuk log debug. */
fun audioSeekStrategyLogName(strategy: AudioSeekStrategy): String = when (strategy) {
    AudioSeekStrategy.TANPA_SEEK -> "tanpa_seek"
    AudioSeekStrategy.SEEK -> "seek"
    AudioSeekStrategy.SCAN_ULANG -> "scan_ulang"
}

/**
 * Geseran timestamp audio bila pts sample pertama jauh di luar rentang
 * trim (offset pts container, mis. audio mulai di pts raksasa): pts
 * efektif = pts mentah - geseran, sehingga sample pertama dianggap di
 * start trim. Pts normal (sample pertama di sekitar/sebelum start, atau
 * audio memang mulai terlambat di dalam rentang) tidak digeser supaya
 * sinkron dengan gambar tetap terjaga.
 */
fun audioPtsShiftUs(firstPtsUs: Long, startUs: Long, endUs: Long): Long {
    if (firstPtsUs < 0 || endUs <= startUs) return 0
    if (firstPtsUs > endUs) return firstPtsUs - startUs
    if (firstPtsUs < startUs - (endUs - startUs)) return firstPtsUs - startUs
    return 0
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
 * Sample audio remux masuk rentang trim: mulai tidak sebelum start, dan
 * selesai tidak sesudah end (frame terakhir yang melewati end dibuang
 * supaya durasi file tidak melewati 10 detik gara-gara satu frame).
 */
fun audioSampleIncluded(
    ptsUs: Long,
    startUs: Long,
    endUs: Long,
    frameDurationUs: Long,
): Boolean {
    if (ptsUs < startUs) return false
    return if (frameDurationUs > 0) ptsUs + frameDurationUs <= endUs else ptsUs < endUs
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
    val outLength = (input.size.toLong() * outRate / inRate).toInt().coerceAtLeast(1)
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
