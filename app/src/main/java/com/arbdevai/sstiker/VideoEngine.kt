package com.arbdevai.sstiker

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Mesin video Bagian 1 v1.3.0: probe video, ekstrak frame rentang trim
 * jadi [AnimSource] format "video" (editor + encode animated WebP lama
 * dipakai ulang), dan ekstrak audio asli rentang yang sama jadi file
 * suara yang lolos [validateSound].
 *
 * Semua fungsi BLOCKING dan wajib dipanggil dari background thread
 * (Dispatchers.IO/Default). Progres lewat callback, pembatalan lewat
 * [isCancelled] yang dicek di tiap putaran codec.
 *
 * Jalur decode frame: MediaExtractor + MediaCodec hardware, output
 * COLOR_FormatYUV420Flexible dibaca lewat getOutputImage lalu di-sampling
 * bilinear langsung ke ukuran maks 512 (tanpa bitmap resolusi asli, hemat
 * RAM Helio G35; jalur Surface+ImageReader butuh readback GL dan format
 * PRIVATE yang plane-nya tidak bisa dibaca CPU). Timestamp sample di-scan
 * dulu supaya slot sampling dapat frame yang benar-benar aktif pada waktu
 * itu (variable frame rate), frame hilang diduplikat dari frame terakhir.
 */

data class VideoInfo(
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    /** Dimensi tampil setelah rotasi metadata (belum diperkecil). */
    val displayWidth: Int,
    val displayHeight: Int,
    val videoMime: String,
    val hasAudio: Boolean,
    val audioMime: String?,
    val audioSampleRate: Int,
    val audioChannels: Int,
    val audioBitRate: Int,
)

data class VideoError(val kind: VideoErrorKind, val message: String)

sealed interface VideoProbeResult {
    data class Success(val info: VideoInfo) : VideoProbeResult
    data class Failure(val error: VideoError) : VideoProbeResult
}

sealed interface VideoFramesResult {
    data class Success(
        val source: AnimSource,
        val info: VideoInfo,
        val trim: TrimRange,
    ) : VideoFramesResult

    data class Failure(val error: VideoError) : VideoFramesResult
    data object Cancelled : VideoFramesResult
}

sealed interface VideoAudioResult {
    data class Success(
        val file: File,
        val info: SoundInfo,
        val plan: AudioPlan,
    ) : VideoAudioResult

    /** Video tidak punya track audio: bukan error, stiker tanpa suara. */
    data object NoAudio : VideoAudioResult
    data class Failure(val error: VideoError) : VideoAudioResult
    data object Cancelled : VideoAudioResult
}

object VideoEngine {

    private class Fail(
        val error: VideoError,
        /** Sebab internal spesifik untuk log, mis. remux_no_samples. */
        val reason: String = "",
    ) : Exception(error.message)

    private class CancelledSignal : Exception()

    private fun fail(
        kind: VideoErrorKind,
        mime: String? = null,
        reason: String = "",
    ): Nothing =
        throw Fail(VideoError(kind, videoErrorMessage(kind, mime)), reason)

    /** Hasil tulis audio: durasi hasil + jumlah sample tertulis (log). */
    private class AudioWriteResult(val durationMs: Long, val written: Int)

    /**
     * Extractor audio yang sudah diposisikan sesuai strategi seek
     * (v1.3.2) + bukti posisinya untuk log/diagnosis. Pemanggil pemilik
     * [extractor] dan wajib release.
     */
    private class PositionedAudio(
        val extractor: MediaExtractor,
        val internal: ProbeInternal,
        val strategy: AudioSeekStrategy,
        val firstPtsUs: Long,
        val sampleTrackIndex: Int,
    )

    /** Hasil satu percobaan remux; [result] null = tertulis 0. */
    private class RemuxAttempt(
        val result: AudioWriteResult?,
        val seen: Int,
        val firstPtsUs: Long,
        val shiftUs: Long,
        val trackCount: Int,
        val audioTrack: Int,
        val sampleTrackIndex: Int,
    )

    /** Hasil satu percobaan decode; [pcm] null = PCM kosong. */
    private class DecodeAttempt(
        val pcm: MonoPcm?,
        val fed: Int,
        val firstPtsUs: Long,
        val shiftUs: Long,
        val sampleRate: Int,
        val trackCount: Int,
        val audioTrack: Int,
        val sampleTrackIndex: Int,
    )

    private class ProbeInternal(
        val info: VideoInfo,
        val videoTrack: Int,
        val audioTrack: Int,
        val videoFormat: MediaFormat,
        val audioFormat: MediaFormat?,
    )

    // ---------------------------------------------------------------- probe

    /** Probe metadata video dari [uri]. Blocking, background thread. */
    fun probe(context: Context, uri: Uri): VideoProbeResult {
        val extractor = MediaExtractor()
        return try {
            openExtractor(context, uri, extractor)
            val internal = probeInternal(context, uri, extractor)
            logProbe(context, internal.info)
            VideoProbeResult.Success(internal.info)
        } catch (e: Fail) {
            DebugLog.log(context, "video", "probe gagal sebab=${e.error.kind}")
            VideoProbeResult.Failure(e.error)
        } catch (e: Exception) {
            DebugLog.log(
                context, "video",
                "probe gagal exception=${e.javaClass.simpleName}",
            )
            VideoProbeResult.Failure(
                VideoError(
                    VideoErrorKind.FILE_RUSAK,
                    videoErrorMessage(VideoErrorKind.FILE_RUSAK),
                ),
            )
        } finally {
            extractor.release()
        }
    }

    private fun logProbe(context: Context, info: VideoInfo) {
        // Tanpa nama file/isi: hanya mime, durasi, resolusi, codec audio.
        DebugLog.log(
            context, "video",
            "probe ok mime=${info.videoMime} durasiMs=${info.durationMs} " +
                "resolusi=${info.width}x${info.height} rotasi=${info.rotationDegrees} " +
                "audio=${info.audioMime ?: "tidak_ada"} sr=${info.audioSampleRate} " +
                "kanal=${info.audioChannels} bitrate=${info.audioBitRate}",
        )
    }

    private fun openExtractor(context: Context, uri: Uri, extractor: MediaExtractor) {
        try {
            extractor.setDataSource(context, uri, null)
        } catch (e: SecurityException) {
            fail(VideoErrorKind.TIDAK_BISA_DIBUKA)
        } catch (e: Exception) {
            // IOException IllegalArgument: container tidak dikenal / rusak.
            fail(VideoErrorKind.FILE_RUSAK)
        }
        if (extractor.trackCount == 0) fail(VideoErrorKind.FILE_RUSAK)
    }

    private fun probeInternal(
        context: Context,
        uri: Uri,
        extractor: MediaExtractor,
    ): ProbeInternal {
        var videoTrack = -1
        var audioTrack = -1
        var videoFormat: MediaFormat? = null
        var audioFormat: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = formatString(format, MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("video/") && videoTrack < 0) {
                videoTrack = i
                videoFormat = format
            } else if (mime.startsWith("audio/") && audioTrack < 0) {
                audioTrack = i
                audioFormat = format
            }
        }
        if (videoTrack < 0 || videoFormat == null) {
            fail(VideoErrorKind.TIDAK_ADA_VIDEO)
        }
        val vf: MediaFormat = videoFormat ?: fail(VideoErrorKind.TIDAK_ADA_VIDEO)
        val videoMime = formatString(vf, MediaFormat.KEY_MIME) ?: ""
        var width = formatInt(vf, MediaFormat.KEY_WIDTH, 0)
        var height = formatInt(vf, MediaFormat.KEY_HEIGHT, 0)
        var rotation = formatInt(vf, MediaFormat.KEY_ROTATION, -1)
        var durationMs = formatLong(vf, MediaFormat.KEY_DURATION, 0) / 1000
        val audioDurationMs = audioFormat?.let {
            formatLong(it, MediaFormat.KEY_DURATION, 0) / 1000
        } ?: 0
        if (audioDurationMs > durationMs) durationMs = audioDurationMs

        // Pelengkap dari retriever bila extractor tidak memberi nilai.
        if (width <= 0 || height <= 0 || rotation < 0 || durationMs <= 0) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                if (width <= 0) {
                    width = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH,
                    )?.toIntOrNull() ?: 0
                }
                if (height <= 0) {
                    height = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT,
                    )?.toIntOrNull() ?: 0
                }
                if (rotation < 0) {
                    rotation = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION,
                    )?.toIntOrNull() ?: 0
                }
                if (durationMs <= 0) {
                    durationMs = retriever.extractMetadata(
                        MediaMetadataRetriever.METADATA_KEY_DURATION,
                    )?.toLongOrNull() ?: 0
                }
            } catch (e: Exception) {
                // Nilai extractor saja yang dipakai; validasi di bawah jujur.
            } finally {
                retriever.release()
            }
        }
        if (rotation < 0) rotation = 0
        if (durationMs <= 0) fail(VideoErrorKind.DURASI_NOL)
        if (width <= 0 || height <= 0) fail(VideoErrorKind.FILE_RUSAK)
        val (displayW, displayH) = scaledVideoDimensions(
            width, height, rotation, maxSide = Int.MAX_VALUE,
        )
        val info = VideoInfo(
            durationMs = durationMs,
            width = width,
            height = height,
            rotationDegrees = rotation,
            displayWidth = displayW,
            displayHeight = displayH,
            videoMime = videoMime,
            hasAudio = audioTrack >= 0,
            audioMime = audioFormat?.let { formatString(it, MediaFormat.KEY_MIME) },
            audioSampleRate = audioFormat?.let {
                formatInt(it, MediaFormat.KEY_SAMPLE_RATE, 0)
            } ?: 0,
            audioChannels = audioFormat?.let {
                formatInt(it, MediaFormat.KEY_CHANNEL_COUNT, 0)
            } ?: 0,
            audioBitRate = audioFormat?.let {
                formatInt(it, MediaFormat.KEY_BIT_RATE, 0)
            } ?: 0,
        )
        return ProbeInternal(info, videoTrack, audioTrack, vf, audioFormat)
    }

    /**
     * Buka extractor segar, pilih track audio, posisikan sesuai
     * [strategy] (v1.3.2): SEEK hanya untuk start > 0; TANPA_SEEK dan
     * SCAN_ULANG membaca dari sample pertama container dan pemanggil
     * membuang sample pts < start. Log membuktikan posisi hasil:
     * strategi, trackCount, indeks track audio, sampleTrackIndex, dan
     * sampleTime pertama mentah. Tanpa nama file.
     */
    private fun openAudioExtractor(
        context: Context,
        uri: Uri,
        trim: TrimRange,
        strategy: AudioSeekStrategy,
        stage: String,
    ): PositionedAudio {
        val extractor = MediaExtractor()
        try {
            openExtractor(context, uri, extractor)
            val internal = probeInternal(context, uri, extractor)
            if (internal.audioTrack < 0 || internal.audioFormat == null) {
                fail(
                    VideoErrorKind.AUDIO_GAGAL,
                    reason = "${stage}_format_null strategi=" +
                        audioSeekStrategyLogName(strategy),
                )
            }
            extractor.selectTrack(internal.audioTrack)
            if (strategy == AudioSeekStrategy.SEEK) {
                extractor.seekTo(
                    trim.startMs * 1000,
                    MediaExtractor.SEEK_TO_PREVIOUS_SYNC,
                )
            }
            val firstPtsUs = extractor.sampleTime
            val sampleTrackIndex = extractor.sampleTrackIndex
            DebugLog.log(
                context, "video",
                "audio tahap=$stage posisi strategi=" +
                    "${audioSeekStrategyLogName(strategy)} " +
                    "trackCount=${extractor.trackCount} " +
                    "audioTrack=${internal.audioTrack} " +
                    "sampleTrackIndex=$sampleTrackIndex " +
                    "firstPtsUs=$firstPtsUs startUs=${trim.startMs * 1000}",
            )
            return PositionedAudio(
                extractor, internal, strategy, firstPtsUs, sampleTrackIndex,
            )
        } catch (e: Exception) {
            extractor.release()
            throw e
        }
    }

    // ------------------------------------------------------------ frame

    /**
     * Ekstrak frame rentang [startMs, startMs+durationMs) (di-clamp ke
     * durasi video + maks 10 detik) pada [fps] 10/12/15 jadi [AnimSource]
     * format "video", maks 100 frame sisi maks 512, rotasi diterapkan.
     * [onProgress] menerima (slotTerisi, totalSlot). Blocking.
     */
    fun extractFrames(
        context: Context,
        uri: Uri,
        startMs: Long,
        durationMs: Long,
        fps: Int,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): VideoFramesResult {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            openExtractor(context, uri, extractor)
            val internal = probeInternal(context, uri, extractor)
            val info = internal.info
            logProbe(context, info)
            val trim = clampTrim(info.durationMs, startMs, durationMs)
                ?: fail(VideoErrorKind.RENTANG_TIDAK_VALID)
            val (targetW, targetH) = scaledVideoDimensions(
                info.width, info.height, info.rotationDegrees,
            )
            val plan = planVideoFrames(trim, fps, targetW, targetH)
            val totalSlots = plan.sampleTimesMs.size
            val filled = arrayOfNulls<Bitmap>(totalSlots)
            onProgress(0, totalSlots)

            extractor.selectTrack(internal.videoTrack)
            // Scan timestamp dulu (tanpa decode): tahu frame mana yang aktif
            // di tiap slot walau variable frame rate / frame hilang.
            val startUs = trim.startMs * 1000
            val endUs = trim.endMs * 1000
            val ptsList = scanSamplePts(extractor, startUs, endUs)
            val slotsByPts = HashMap<Long, MutableList<Int>>()
            if (ptsList.isNotEmpty()) {
                for ((slot, slotMs) in plan.sampleTimesMs.withIndex()) {
                    val idx = chooseFrameIndexForSlot(ptsList, slotMs * 1000)
                    if (idx >= 0) {
                        slotsByPts.getOrPut(ptsList[idx]) { mutableListOf() }.add(slot)
                    }
                }
            }
            val wantedPts = slotsByPts.keys

            codec = createVideoDecoder(internal, info)
            val decoder: MediaCodec = codec ?: fail(VideoErrorKind.DECODE_GAGAL)
            var colorStandard = formatInt(
                internal.videoFormat, MediaFormat.KEY_COLOR_STANDARD, -1,
            )
            var colorRange = formatInt(
                internal.videoFormat, MediaFormat.KEY_COLOR_RANGE, -1,
            )

            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var inputDone = false
            var outputDone = false
            var filledCount = 0
            var lastActivityMs = System.currentTimeMillis()
            val bufferInfo = MediaCodec.BufferInfo()
            while (!outputDone && filledCount < totalSlots) {
                if (isCancelled()) throw CancelledSignal()
                if (System.currentTimeMillis() - lastActivityMs > 15_000) {
                    fail(VideoErrorKind.DECODE_GAGAL)
                }
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        lastActivityMs = System.currentTimeMillis()
                        inputDone = feedVideoSample(
                            extractor, decoder, inputIndex, endUs,
                        )
                    }
                }
                val outputIndex = decoder.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outputIndex >= 0 -> {
                        lastActivityMs = System.currentTimeMillis()
                        val ptsUs = bufferInfo.presentationTimeUs
                        val isEos = bufferInfo.flags and
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val slotList = slotsByPts[ptsUs]
                        if (slotList != null && bufferInfo.size > 0) {
                            val image = decoder.getOutputImage(outputIndex)
                            if (image != null) {
                                val bitmap = yuvImageToBitmap(
                                    image, targetW, targetH,
                                    info.rotationDegrees, colorStandard, colorRange,
                                )
                                image.close()
                                for ((n, slot) in slotList.withIndex()) {
                                    if (filled[slot] == null) {
                                        filled[slot] = if (n == 0) {
                                            bitmap
                                        } else {
                                            bitmap.copy(Bitmap.Config.ARGB_8888, false)
                                        }
                                        filledCount++
                                    }
                                }
                                onProgress(filledCount, totalSlots)
                            }
                        } else if (wantedPts.isEmpty() && bufferInfo.size > 0 &&
                            ptsUs >= startUs && ptsUs < endUs
                        ) {
                            // Timestamp tidak bisa di-scan: ambil frame
                            // pertama pada/setelah tiap slot.
                            val slotMs = plan.sampleTimesMs.getOrNull(filledCount)
                            if (slotMs != null && ptsUs >= slotMs * 1000) {
                                val image = decoder.getOutputImage(outputIndex)
                                if (image != null) {
                                    filled[filledCount] = yuvImageToBitmap(
                                        image, targetW, targetH,
                                        info.rotationDegrees, colorStandard, colorRange,
                                    )
                                    image.close()
                                    filledCount++
                                    onProgress(filledCount, totalSlots)
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outputIndex, false)
                        if (isEos) outputDone = true
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        lastActivityMs = System.currentTimeMillis()
                        val outFormat = decoder.outputFormat
                        val std = formatInt(
                            outFormat, MediaFormat.KEY_COLOR_STANDARD, -1,
                        )
                        if (std >= 0) colorStandard = std
                        val range = formatInt(
                            outFormat, MediaFormat.KEY_COLOR_RANGE, -1,
                        )
                        if (range >= 0) colorRange = range
                    }
                }
            }

            // Frame hilang (decoder drop / pts tidak cocok): duplikat
            // frame terakhir yang ada, atau frame berikutnya bila awal kosong.
            var last: Bitmap? = null
            for (i in filled.indices) {
                val current = filled[i]
                if (current != null) {
                    last = current
                } else if (last != null) {
                    filled[i] = last.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
            var next: Bitmap? = null
            for (i in filled.indices.reversed()) {
                val current = filled[i]
                if (current != null) {
                    next = current
                } else if (next != null) {
                    filled[i] = next.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
            val frames = filled.filterNotNull()
            if (frames.size < 2) fail(VideoErrorKind.DECODE_GAGAL)
            DebugLog.log(
                context, "video",
                "frame ok mime=${info.videoMime} trim=${trim.startMs}+${trim.durationMs}ms " +
                    "fps=$fps frame=${frames.size} ukuran=${targetW}x$targetH",
            )
            return VideoFramesResult.Success(
                AnimSource(frames, plan.durationsMs, "video"), info, trim,
            )
        } catch (e: CancelledSignal) {
            return VideoFramesResult.Cancelled
        } catch (e: Fail) {
            DebugLog.log(context, "video", "frame gagal sebab=${e.error.kind}")
            return VideoFramesResult.Failure(e.error)
        } catch (e: OutOfMemoryError) {
            return VideoFramesResult.Failure(
                VideoError(
                    VideoErrorKind.MEMORI_PENUH,
                    videoErrorMessage(VideoErrorKind.MEMORI_PENUH),
                ),
            )
        } catch (e: Exception) {
            DebugLog.log(
                context, "video",
                "frame gagal exception=${e.javaClass.simpleName}",
            )
            return VideoFramesResult.Failure(
                VideoError(
                    VideoErrorKind.DECODE_GAGAL,
                    videoErrorMessage(VideoErrorKind.DECODE_GAGAL),
                ),
            )
        } finally {
            releaseCodec(codec)
            extractor.release()
        }
    }

    /** Daftar pts (us) sample video di sekitar rentang, terurut naik. */
    private fun scanSamplePts(
        extractor: MediaExtractor,
        startUs: Long,
        endUs: Long,
    ): List<Long> {
        val out = ArrayList<Long>()
        try {
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            var guard = 0
            while (guard < 20_000) {
                guard++
                val pts = extractor.sampleTime
                if (pts < 0) break
                // Urutan decode B-frame bisa mundur sedikit; berhenti jauh
                // sesudah end supaya frame aktif di slot terakhir ikut.
                if (pts > endUs + 2_000_000) break
                if (pts <= endUs) out.add(pts)
                if (!extractor.advance()) break
            }
        } catch (e: Exception) {
            return emptyList()
        }
        out.sort()
        return out.distinct()
    }

    private fun createVideoDecoder(
        internal: ProbeInternal,
        info: VideoInfo,
    ): MediaCodec {
        val codec = try {
            MediaCodec.createDecoderByType(info.videoMime)
        } catch (e: Exception) {
            fail(VideoErrorKind.CODEC_VIDEO_TIDAK_DIDUKUNG, info.videoMime)
        }
        try {
            val caps = codec.codecInfo.getCapabilitiesForType(info.videoMime)
            if (!caps.colorFormats.contains(
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
                )
            ) {
                codec.release()
                fail(VideoErrorKind.CODEC_VIDEO_TIDAK_DIDUKUNG, info.videoMime)
            }
            val format = MediaFormat.createVideoFormat(
                info.videoMime, info.width, info.height,
            )
            copyCsd(internal.videoFormat, format)
            format.setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible,
            )
            val maxInput = formatInt(
                internal.videoFormat, MediaFormat.KEY_MAX_INPUT_SIZE, 0,
            )
            if (maxInput > 0) {
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxInput)
            }
            codec.configure(format, null, null, 0)
            codec.start()
        } catch (e: Fail) {
            throw e
        } catch (e: Exception) {
            try {
                codec.release()
            } catch (ignored: Exception) {
            }
            fail(VideoErrorKind.CODEC_VIDEO_TIDAK_DIDUKUNG, info.videoMime)
        }
        return codec
    }

    /**
     * Masukkan satu sample video ke decoder. True bila input selesai
     * (EOS terkirim). Sample sesudah end + 1 detik tidak dimasukkan;
     * kelonggaran 1 detik untuk B-frame di akhir rentang yang bergantung
     * pada frame referensi sesudahnya.
     */
    private fun feedVideoSample(
        extractor: MediaExtractor,
        codec: MediaCodec,
        inputIndex: Int,
        endUs: Long,
    ): Boolean {
        val buffer = codec.getInputBuffer(inputIndex)
        val ptsUs = extractor.sampleTime
        if (buffer == null || ptsUs < 0 || ptsUs > endUs + 1_000_000) {
            codec.queueInputBuffer(
                inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
            )
            return true
        }
        val size = extractor.readSampleData(buffer, 0)
        if (size < 0) {
            codec.queueInputBuffer(
                inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM,
            )
            return true
        }
        val flags = if (extractor.sampleFlags and
            MediaExtractor.SAMPLE_FLAG_SYNC != 0
        ) {
            MediaCodec.BUFFER_FLAG_KEY_FRAME
        } else {
            0
        }
        codec.queueInputBuffer(inputIndex, 0, size, ptsUs, flags)
        extractor.advance()
        return false
    }

    /**
     * Konversi Image YUV_420_888 ke Bitmap ukuran target dengan sampling
     * bilinear langsung (downscale sejak frame diterima, rotasi metadata
     * diterapkan lewat pemetaan koordinat). Koefisien warna mengikuti
     * color standard/range format; tebakan BT.709 untuk HD, BT.601 SD.
     */
    private fun yuvImageToBitmap(
        image: android.media.Image,
        targetW: Int,
        targetH: Int,
        rotationDegrees: Int,
        colorStandard: Int,
        colorRange: Int,
    ): Bitmap {
        val planes = image.planes
        val crop = image.cropRect
        val cropW = if (crop != null && crop.width() > 0) crop.width() else image.width
        val cropH = if (crop != null && crop.height() > 0) crop.height() else image.height
        val cropLeft = crop?.left ?: 0
        val cropTop = crop?.top ?: 0
        val rotation = ((rotationDegrees % 360) + 360) % 360
        val is709 = when (colorStandard) {
            MediaFormat.COLOR_STANDARD_BT709,
            MediaFormat.COLOR_STANDARD_BT2020 -> true
            MediaFormat.COLOR_STANDARD_BT601_PAL,
            MediaFormat.COLOR_STANDARD_BT601_NTSC -> false
            else -> cropH >= 720 || cropW >= 1280
        }
        val fullRange = colorRange == MediaFormat.COLOR_RANGE_FULL
        val pixels = IntArray(targetW * targetH)
        for (y in 0 until targetH) {
            val fy = (y + 0.5) / targetH
            for (x in 0 until targetW) {
                val fx = (x + 0.5) / targetW
                val sx: Double
                val sy: Double
                when (rotation) {
                    90 -> { sx = fy; sy = 1 - fx }
                    180 -> { sx = 1 - fx; sy = 1 - fy }
                    270 -> { sx = 1 - fy; sy = fx }
                    else -> { sx = fx; sy = fy }
                }
                val px = cropLeft + sx * cropW - 0.5
                val py = cropTop + sy * cropH - 0.5
                val yVal = samplePlane(planes[0], px, py, image.width, image.height)
                val chromaW = (image.width + 1) / 2
                val chromaH = (image.height + 1) / 2
                val uVal = samplePlane(planes[1], px / 2, py / 2, chromaW, chromaH)
                val vVal = samplePlane(planes[2], px / 2, py / 2, chromaW, chromaH)
                pixels[y * targetW + x] = yuvToArgb(
                    yVal, uVal, vVal, is709, fullRange,
                )
            }
        }
        return Bitmap.createBitmap(pixels, targetW, targetH, Bitmap.Config.ARGB_8888)
    }

    private fun samplePlane(
        plane: android.media.Image.Plane,
        px: Double,
        py: Double,
        planeW: Int,
        planeH: Int,
    ): Double {
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val x0 = px.toInt().coerceIn(0, planeW - 1)
        val y0 = py.toInt().coerceIn(0, planeH - 1)
        val x1 = (x0 + 1).coerceAtMost(planeW - 1)
        val y1 = (y0 + 1).coerceAtMost(planeH - 1)
        val fracX = (px - x0).coerceIn(0.0, 1.0)
        val fracY = (py - y0).coerceIn(0.0, 1.0)
        fun at(xx: Int, yy: Int): Int {
            val index = yy * rowStride + xx * pixelStride
            return if (index in 0 until buffer.capacity()) {
                buffer.get(index).toInt() and 0xFF
            } else {
                128
            }
        }
        val top = at(x0, y0) + (at(x1, y0) - at(x0, y0)) * fracX
        val bottom = at(x0, y1) + (at(x1, y1) - at(x0, y1)) * fracX
        return top + (bottom - top) * fracY
    }

    private fun yuvToArgb(
        yVal: Double,
        uVal: Double,
        vVal: Double,
        is709: Boolean,
        fullRange: Boolean,
    ): Int {
        val yy: Double
        val rCoef: Double
        val gCoefU: Double
        val gCoefV: Double
        val bCoef: Double
        if (fullRange) {
            yy = yVal
            if (is709) {
                rCoef = 1.575; gCoefU = -0.187; gCoefV = -0.468; bCoef = 1.856
            } else {
                rCoef = 1.402; gCoefU = -0.344; gCoefV = -0.714; bCoef = 1.772
            }
        } else {
            yy = 1.164 * (yVal - 16)
            if (is709) {
                rCoef = 1.793; gCoefU = -0.213; gCoefV = -0.533; bCoef = 2.115
            } else {
                rCoef = 1.596; gCoefU = -0.391; gCoefV = -0.813; bCoef = 2.018
            }
        }
        val du = uVal - 128
        val dv = vVal - 128
        val r = (yy + rCoef * dv).roundToInt().coerceIn(0, 255)
        val g = (yy + gCoefU * du + gCoefV * dv).roundToInt().coerceIn(0, 255)
        val b = (yy + bCoef * du).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    // ------------------------------------------------------------ audio

    /**
     * Ekstrak audio asli rentang trim yang sama ke file tujuan.
     * [destFileWithoutExtension] mis. File(dir, "sound_<stickerId>");
     * ekstensi (.m4a/.opus) ditentukan jalur codec dan file final
     * dikembalikan di hasil. AAC di-remux tanpa re-encode, Opus di-remux
     * OGG (API >= 29), codec lain di-transcode AAC mono 64kbps. Hasil
     * diverifikasi [validateSound] (<=1MB, <=10 detik); gagal = file
     * dihapus + error jujur. Tanpa track audio = [VideoAudioResult.NoAudio].
     * [onProgress] menerima (msTerproses, msRentang). Blocking.
     */
    fun extractAudio(
        context: Context,
        uri: Uri,
        startMs: Long,
        durationMs: Long,
        destFileWithoutExtension: File,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): VideoAudioResult {
        var tmpFile: File? = null
        // Konteks log tahap: log lama "audio gagal sebab=AUDIO_GAGAL"
        // tidak cukup untuk diagnosis (kasus AAC 22050 mono v1.3.0).
        var stage = "probe"
        var logMime = "-"
        var logSampleRate = 0
        var logChannels = 0
        var currentPlan: AudioPlan? = null
        try {
            // Probe dulu untuk keputusan jalur + trim yang sama dengan frame.
            val info = when (val probe = probe(context, uri)) {
                is VideoProbeResult.Success -> probe.info
                is VideoProbeResult.Failure -> return VideoAudioResult.Failure(probe.error)
            }
            if (!info.hasAudio || info.audioMime == null) {
                DebugLog.log(context, "video", "audio tidak_ada mime=${info.videoMime}")
                return VideoAudioResult.NoAudio
            }
            logMime = info.audioMime
            logSampleRate = info.audioSampleRate
            logChannels = info.audioChannels
            val trim = clampTrim(info.durationMs, startMs, durationMs)
                ?: fail(VideoErrorKind.RENTANG_TIDAK_VALID, reason = "trim_tidak_valid")
            val initialPlan = decideAudioPlan(
                info.audioMime, Build.VERSION.SDK_INT,
                info.audioBitRate, trim.durationMs,
            )
            val parent = destFileWithoutExtension.parentFile
                ?: fail(VideoErrorKind.AUDIO_GAGAL, reason = "dest_tanpa_parent")
            parent.mkdirs()
            val baseName = destFileWithoutExtension.name
            DebugLog.log(
                context, "video",
                "audio mulai plan=$initialPlan mime=$logMime sr=$logSampleRate " +
                    "kanal=$logChannels trim=${trim.startMs}+${trim.durationMs}ms",
            )

            // v1.3.1: SEMUA kegagalan remux (Fail internal maupun
            // Exception, termasuk hasil tidak lolos validasi) jatuh ke
            // transcode AAC. Sebelumnya catch Fail langsung melempar
            // keluar sehingga fallback tidak pernah jalan untuk
            // kegagalan remux berbentuk Fail (0 sample, encrypted,
            // format null) — persis bug video AAC 22050 mono user.
            val attempts = audioAttemptPlans(initialPlan)
            for ((attemptIndex, plan) in attempts.withIndex()) {
                currentPlan = plan
                stage = if (plan == AudioPlan.TRANSCODE_AAC) "transcode" else "remux"
                val isLastAttempt = attemptIndex == attempts.lastIndex
                try {
                    val ext = audioPlanExtension(plan)
                        ?: fail(
                            VideoErrorKind.AUDIO_GAGAL,
                            reason = "plan_tanpa_ekstensi",
                        )
                    val tmp = File(parent, "$baseName.tmp.$ext")
                    tmpFile = tmp
                    if (tmp.exists()) tmp.delete()
                    val written = when (plan) {
                        AudioPlan.REMUX_M4A, AudioPlan.REMUX_OPUS -> remuxAudio(
                            context, uri, trim, plan, tmp, onProgress, isCancelled,
                        )
                        AudioPlan.TRANSCODE_AAC -> transcodeAudio(
                            context, uri, trim, tmp, onProgress, isCancelled,
                        )
                        AudioPlan.TANPA_SUARA -> fail(
                            VideoErrorKind.AUDIO_GAGAL,
                            reason = "plan_tanpa_suara",
                        )
                    }
                    stage = "validasi"
                    val sizeBytes = if (tmp.exists()) tmp.length() else 0
                    val retrieverDurationMs = probeDurationMs(tmp)
                    val durationForValidate = if (retrieverDurationMs > 0) {
                        retrieverDurationMs
                    } else {
                        written.durationMs
                    }
                    val validationError =
                        validateSound(ext, sizeBytes, durationForValidate)
                    if (validationError != null) {
                        throw Fail(
                            VideoError(VideoErrorKind.AUDIO_GAGAL, validationError),
                            "validasi_gagal ukuran=$sizeBytes " +
                                "durasiMs=$durationForValidate tertulis=${written.written}",
                        )
                    }
                    val dest = File(parent, "$baseName.$ext")
                    // Hapus suara lama format lain supaya tidak ada file yatim.
                    for (other in listOf("opus", "m4a")) {
                        if (other != ext) File(parent, "$baseName.$other").delete()
                    }
                    if (dest.exists()) dest.delete()
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                    tmpFile = null
                    DebugLog.log(
                        context, "video",
                        "audio ok tahap=$stage plan=$plan mime=$logMime " +
                            "sr=$logSampleRate kanal=$logChannels ext=$ext " +
                            "ukuran=${dest.length()} durasiMs=$durationForValidate " +
                            "tertulis=${written.written} " +
                            "trim=${trim.startMs}+${trim.durationMs}ms",
                    )
                    return VideoAudioResult.Success(
                        dest, SoundInfo(ext, dest.length(), durationForValidate), plan,
                    )
                } catch (e: CancelledSignal) {
                    // Batal tidak fallback ke jalur apa pun.
                    throw e
                } catch (e: Fail) {
                    tmpFile?.delete()
                    tmpFile = null
                    val failureKind = if (plan == AudioPlan.TRANSCODE_AAC) {
                        AudioFailureKind.TRANSCODE_FAIL
                    } else {
                        AudioFailureKind.REMUX_FAIL
                    }
                    val fallback = !isLastAttempt &&
                        shouldFallbackToTranscode(plan, failureKind)
                    DebugLog.log(
                        context, "video",
                        "audio tahap=$stage plan=$plan mime=$logMime " +
                            "sr=$logSampleRate kanal=$logChannels hasil=gagal " +
                            "sebab=${e.reason.ifBlank { e.error.kind.name }} " +
                            "fallback=" +
                            if (fallback) "transcode_aac" else "tidak_ada",
                    )
                    if (!fallback) throw e
                } catch (e: Exception) {
                    tmpFile?.delete()
                    tmpFile = null
                    val failureKind = if (plan == AudioPlan.TRANSCODE_AAC) {
                        AudioFailureKind.TRANSCODE_FAIL
                    } else {
                        AudioFailureKind.REMUX_EXCEPTION
                    }
                    val fallback = !isLastAttempt &&
                        shouldFallbackToTranscode(plan, failureKind)
                    DebugLog.log(
                        context, "video",
                        "audio tahap=$stage plan=$plan mime=$logMime " +
                            "sr=$logSampleRate kanal=$logChannels hasil=gagal " +
                            "sebab=exception:${e.javaClass.simpleName} fallback=" +
                            if (fallback) "transcode_aac" else "tidak_ada",
                    )
                    if (!fallback) {
                        throw Fail(
                            VideoError(
                                VideoErrorKind.AUDIO_GAGAL,
                                videoErrorMessage(VideoErrorKind.AUDIO_GAGAL),
                            ),
                            "tahap_${stage}_exception:${e.javaClass.simpleName}",
                        )
                    }
                }
            }
            // Tidak tercapai: percobaan terakhir selalu return/throw.
            fail(VideoErrorKind.AUDIO_GAGAL, reason = "semua_jalur_gagal")
        } catch (e: CancelledSignal) {
            tmpFile?.delete()
            DebugLog.log(
                context, "video",
                "audio batal tahap=$stage plan=$currentPlan mime=$logMime",
            )
            return VideoAudioResult.Cancelled
        } catch (e: Fail) {
            tmpFile?.delete()
            DebugLog.log(
                context, "video",
                "audio gagal tahap=$stage plan=$currentPlan mime=$logMime " +
                    "sr=$logSampleRate kanal=$logChannels " +
                    "sebab=${e.reason.ifBlank { e.error.kind.name }}",
            )
            return VideoAudioResult.Failure(e.error)
        } catch (e: OutOfMemoryError) {
            tmpFile?.delete()
            return VideoAudioResult.Failure(
                VideoError(
                    VideoErrorKind.MEMORI_PENUH,
                    videoErrorMessage(VideoErrorKind.MEMORI_PENUH),
                ),
            )
        } catch (e: Exception) {
            tmpFile?.delete()
            DebugLog.log(
                context, "video",
                "audio gagal tahap=$stage plan=$currentPlan mime=$logMime " +
                    "sr=$logSampleRate kanal=$logChannels " +
                    "sebab=exception:${e.javaClass.simpleName}",
            )
            return VideoAudioResult.Failure(
                VideoError(
                    VideoErrorKind.AUDIO_GAGAL,
                    videoErrorMessage(VideoErrorKind.AUDIO_GAGAL),
                ),
            )
        }
    }

    private fun probeDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION,
            )?.toLongOrNull() ?: 0
        } catch (e: Exception) {
            0
        } finally {
            retriever.release()
        }
    }

    /**
     * Remux sample audio rentang trim tanpa re-encode. Strategi seek
     * v1.3.2: start 0 tanpa seek; start > 0 seek, dan bila terlihat 0
     * sample ulangi extractor segar scan dari awal (SEEK_TO_PREVIOUS_SYNC
     * terbukti melompat ke EOS pada track audio user). Timestamp digeser
     * mulai dari 0, sample sebelum start dibuang, berhenti di akhir
     * rentang. Mengembalikan durasi hasil (ms) dari sample terakhir.
     */
    private fun remuxAudio(
        context: Context,
        uri: Uri,
        trim: TrimRange,
        plan: AudioPlan,
        tmpFile: File,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
    ): AudioWriteResult {
        var strategy = initialAudioSeekStrategy(trim.startMs)
        while (true) {
            if (tmpFile.exists()) tmpFile.delete()
            val attempt = remuxAudioAttempt(
                context, uri, trim, plan, tmpFile, strategy,
                onProgress, isCancelled,
            )
            if (attempt.result != null) return attempt.result
            if (shouldRetryAudioScan(strategy, attempt.firstPtsUs, attempt.seen)) {
                DebugLog.log(
                    context, "video",
                    "audio tahap=remux scan_ulang sebab=terlihat_0 " +
                        "firstPtsUs=${attempt.firstPtsUs} " +
                        "trackCount=${attempt.trackCount} " +
                        "audioTrack=${attempt.audioTrack} " +
                        "sampleTrackIndex=${attempt.sampleTrackIndex}",
                )
                strategy = AudioSeekStrategy.SCAN_ULANG
                continue
            }
            fail(
                VideoErrorKind.AUDIO_GAGAL,
                reason = "remux_no_samples terlihat=${attempt.seen} " +
                    "tertulis=0 strategi=" +
                    "${audioSeekStrategyLogName(strategy)} " +
                    "firstPtsUs=${attempt.firstPtsUs} " +
                    "trackCount=${attempt.trackCount} " +
                    "audioTrack=${attempt.audioTrack} " +
                    "sampleTrackIndex=${attempt.sampleTrackIndex} " +
                    "shiftUs=${attempt.shiftUs}",
            )
        }
    }

    private fun remuxAudioAttempt(
        context: Context,
        uri: Uri,
        trim: TrimRange,
        plan: AudioPlan,
        tmpFile: File,
        strategy: AudioSeekStrategy,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
    ): RemuxAttempt {
        val positioned = openAudioExtractor(context, uri, trim, strategy, "remux")
        val extractor = positioned.extractor
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            val internal = positioned.internal
            val audioFormat = internal.audioFormat
                ?: fail(VideoErrorKind.AUDIO_GAGAL, reason = "remux_format_null")
            val outputFormat = when (plan) {
                AudioPlan.REMUX_OPUS -> MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
                else -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            }
            muxer = MediaMuxer(tmpFile.absolutePath, outputFormat)
            // Format bersih untuk muxer: format extractor membawa kunci
            // ekstra (durasi, max-input-size) dan untuk AAC dari sebagian
            // container csd-0-nya hilang, padahal muxer MPEG-4 menolak
            // AAC tanpa AudioSpecificConfig. csd-0 yang hilang disintesis
            // dari profil/sample rate/kanal (mis. LC 22050 mono).
            val muxFormat = MediaFormat.createAudioFormat(
                internal.info.audioMime ?: "audio/mp4a-latm",
                internal.info.audioSampleRate.coerceAtLeast(8000),
                internal.info.audioChannels.coerceAtLeast(1),
            )
            copyCsd(audioFormat, muxFormat)
            var csdState = if (hasCsd(audioFormat, "csd-0")) "ada" else "tidak_ada"
            if (internal.info.audioMime == "audio/mp4a-latm" &&
                !hasCsd(audioFormat, "csd-0")
            ) {
                val profile = formatInt(
                    audioFormat, MediaFormat.KEY_AAC_PROFILE, 2,
                ).let { if (it in 1..4) it else 2 }
                val asc = aacAudioSpecificConfig(
                    profile,
                    internal.info.audioSampleRate,
                    internal.info.audioChannels.coerceAtLeast(1),
                )
                if (asc != null) {
                    muxFormat.setByteBuffer("csd-0", ByteBuffer.wrap(asc))
                    csdState = "sintesis"
                }
            }
            if (internal.info.audioBitRate > 0) {
                muxFormat.setInteger(
                    MediaFormat.KEY_BIT_RATE, internal.info.audioBitRate,
                )
            }
            DebugLog.log(
                context, "video",
                "audio tahap=remux mulai plan=$plan " +
                    "mime=${internal.info.audioMime} " +
                    "sr=${internal.info.audioSampleRate} " +
                    "kanal=${internal.info.audioChannels} csd0=$csdState",
            )
            val trackIndex = muxer.addTrack(muxFormat)
            muxer.start()
            muxerStarted = true

            val startUs = trim.startMs * 1000
            val endUs = trim.endMs * 1000
            val sampleRate = internal.info.audioSampleRate
            val frameDurationUs = when (internal.info.audioMime) {
                "audio/mp4a-latm" ->
                    if (sampleRate > 0) 1024L * 1_000_000 / sampleRate else 23_000
                "audio/opus" -> 20_000
                else -> 0
            }
            val buffer = ByteBuffer.allocate(512 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()
            // Posisi extractor sudah diatur openAudioExtractor sesuai
            // strategi (tanpa seek untuk start 0 / scan ulang). Offset
            // pts container: sample pertama jauh di luar rentang trim
            // berarti pts audio digeser konstanta.
            val ptsShiftUs = audioPtsShiftUs(positioned.firstPtsUs, startUs, endUs)
            if (ptsShiftUs != 0L) {
                DebugLog.log(
                    context, "video",
                    "audio tahap=remux pts_offset shiftUs=$ptsShiftUs " +
                        "samplePertamaUs=${positioned.firstPtsUs}",
                )
            }
            var written = 0
            var seen = 0
            var lastPtsUs = -1L
            // Geser dari sample pertama yang masuk supaya timestamp file
            // mulai persis 0 (tanpa edit list / jeda awal di m4a).
            var firstPtsUs = -1L
            while (true) {
                if (isCancelled()) throw CancelledSignal()
                val rawPtsUs = extractor.sampleTime
                if (rawPtsUs < 0) break
                val ptsUs = rawPtsUs - ptsShiftUs
                if (ptsUs >= endUs) break
                seen++
                if (extractor.sampleFlags and
                    MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0
                ) {
                    fail(
                        VideoErrorKind.AUDIO_GAGAL,
                        reason = "remux_sample_encrypted tertulis=$written",
                    )
                }
                if (audioSampleIncluded(ptsUs, startUs, endUs, frameDurationUs)) {
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    bufferInfo.offset = 0
                    bufferInfo.size = size
                    if (firstPtsUs < 0) firstPtsUs = ptsUs
                    bufferInfo.presentationTimeUs = ptsUs - firstPtsUs
                    bufferInfo.flags = if (extractor.sampleFlags and
                        MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    ) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    muxer.writeSampleData(trackIndex, buffer, bufferInfo)
                    written++
                    lastPtsUs = ptsUs
                    onProgress(
                        ((ptsUs - startUs) / 1000).toInt(),
                        trim.durationMs.toInt(),
                    )
                }
                if (!extractor.advance()) break
            }
            if (written == 0) {
                // Bukan Fail di sini: pemanggil memutuskan scan ulang
                // (sesudah seek) atau error akhir dengan bukti posisi.
                return RemuxAttempt(
                    null, seen, positioned.firstPtsUs, ptsShiftUs,
                    extractor.trackCount, internal.audioTrack,
                    positioned.sampleTrackIndex,
                )
            }
            muxer.stop()
            muxerStarted = false
            onProgress(trim.durationMs.toInt(), trim.durationMs.toInt())
            val tailUs = if (frameDurationUs > 0) frameDurationUs else 0
            DebugLog.log(
                context, "video",
                "audio tahap=remux selesai strategi=" +
                    "${audioSeekStrategyLogName(strategy)} terlihat=$seen " +
                    "tertulis=$written firstPtsUs=${positioned.firstPtsUs}",
            )
            return RemuxAttempt(
                AudioWriteResult(
                    (lastPtsUs - firstPtsUs + tailUs) / 1000, written,
                ),
                seen, positioned.firstPtsUs, ptsShiftUs,
                extractor.trackCount, internal.audioTrack,
                positioned.sampleTrackIndex,
            )
        } finally {
            if (muxerStarted) {
                try {
                    muxer?.stop()
                } catch (ignored: Exception) {
                }
            }
            try {
                muxer?.release()
            } catch (ignored: Exception) {
            }
            extractor.release()
        }
    }

    /**
     * Transcode audio rentang trim ke AAC mono 64kbps 44,1kHz .m4a:
     * decode PCM (maks 10 detik, ~2MB), downmix mono, resample linear,
     * encode. Mengembalikan durasi PCM hasil (ms).
     */
    private fun transcodeAudio(
        context: Context,
        uri: Uri,
        trim: TrimRange,
        tmpFile: File,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
    ): AudioWriteResult {
        val pcm = decodeAudioToMonoPcm(context, uri, trim, onProgress, isCancelled)
        val targetRate = 44_100
        val resampled = resampleMono(pcm.samples, pcm.sampleRate, targetRate)
        val capped = resampled.copyOf(
            minOf(resampled.size, capTranscodeSamples(trim.durationMs, targetRate)),
        )
        if (capped.isEmpty()) {
            fail(VideoErrorKind.AUDIO_GAGAL, reason = "transcode_pcm_kosong")
        }
        val written = encodeAacMono(capped, targetRate, tmpFile, isCancelled)
        onProgress(trim.durationMs.toInt(), trim.durationMs.toInt())
        return AudioWriteResult(capped.size.toLong() * 1000 / targetRate, written)
    }

    private class MonoPcm(val samples: ShortArray, val sampleRate: Int)

    /**
     * Decode audio rentang trim ke PCM mono. Strategi seek sama dengan
     * remux (v1.3.2): start 0 tanpa seek; start > 0 seek, dan bila nol
     * sample terumpan/PCM kosong ulangi extractor + decoder segar scan
     * dari awal membuang sample pts < start.
     */
    private fun decodeAudioToMonoPcm(
        context: Context,
        uri: Uri,
        trim: TrimRange,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
    ): MonoPcm {
        var strategy = initialAudioSeekStrategy(trim.startMs)
        while (true) {
            val attempt = decodeAudioAttempt(
                context, uri, trim, strategy, onProgress, isCancelled,
            )
            if (attempt.pcm != null) return attempt.pcm
            if (shouldRetryAudioScan(strategy, attempt.firstPtsUs, attempt.fed)) {
                DebugLog.log(
                    context, "video",
                    "audio tahap=transcode_decode scan_ulang " +
                        "sebab=terumpan_0 firstPtsUs=${attempt.firstPtsUs} " +
                        "trackCount=${attempt.trackCount} " +
                        "audioTrack=${attempt.audioTrack} " +
                        "sampleTrackIndex=${attempt.sampleTrackIndex}",
                )
                strategy = AudioSeekStrategy.SCAN_ULANG
                continue
            }
            fail(
                VideoErrorKind.AUDIO_GAGAL,
                reason = "transcode_no_pcm terumpan=${attempt.fed} " +
                    "strategi=${audioSeekStrategyLogName(strategy)} " +
                    "firstPtsUs=${attempt.firstPtsUs} " +
                    "trackCount=${attempt.trackCount} " +
                    "audioTrack=${attempt.audioTrack} " +
                    "sampleTrackIndex=${attempt.sampleTrackIndex} " +
                    "sr=${attempt.sampleRate} shiftUs=${attempt.shiftUs}",
            )
        }
    }

    private fun decodeAudioAttempt(
        context: Context,
        uri: Uri,
        trim: TrimRange,
        strategy: AudioSeekStrategy,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
    ): DecodeAttempt {
        val positioned = openAudioExtractor(
            context, uri, trim, strategy, "transcode_decode",
        )
        val extractor = positioned.extractor
        var codec: MediaCodec? = null
        try {
            val internal = positioned.internal
            val audioFormat = internal.audioFormat
                ?: fail(
                    VideoErrorKind.AUDIO_GAGAL,
                    reason = "transcode_format_null",
                )
            val mime = internal.info.audioMime
                ?: fail(VideoErrorKind.AUDIO_GAGAL, reason = "transcode_mime_null")

            val decoder = try {
                MediaCodec.createDecoderByType(mime)
            } catch (e: Exception) {
                fail(
                    VideoErrorKind.AUDIO_GAGAL,
                    reason = "transcode_decoder_create:${e.javaClass.simpleName}",
                )
            }
            codec = decoder
            val format = MediaFormat.createAudioFormat(
                mime,
                internal.info.audioSampleRate.coerceAtLeast(8000),
                internal.info.audioChannels.coerceAtLeast(1),
            )
            copyCsd(audioFormat, format)
            // AAC LATM (kasus nyata 22050Hz mono): decoder butuh profil +
            // csd-0; bila extractor tidak membawanya, sintesis dari
            // profil/sample rate/kanal supaya configure tidak gagal.
            var csdState = if (hasCsd(audioFormat, "csd-0")) "ada" else "tidak_ada"
            if (mime == "audio/mp4a-latm") {
                val profile = formatInt(
                    audioFormat, MediaFormat.KEY_AAC_PROFILE, 2,
                ).let { if (it in 1..4) it else 2 }
                format.setInteger(MediaFormat.KEY_AAC_PROFILE, profile)
                format.setInteger(MediaFormat.KEY_IS_ADTS, 0)
                if (!hasCsd(audioFormat, "csd-0")) {
                    val asc = aacAudioSpecificConfig(
                        profile,
                        internal.info.audioSampleRate,
                        internal.info.audioChannels.coerceAtLeast(1),
                    )
                    if (asc != null) {
                        format.setByteBuffer("csd-0", ByteBuffer.wrap(asc))
                        csdState = "sintesis"
                    }
                }
            }
            DebugLog.log(
                context, "video",
                "audio tahap=transcode_decode mulai mime=$mime " +
                    "sr=${internal.info.audioSampleRate} " +
                    "kanal=${internal.info.audioChannels} csd0=$csdState",
            )
            format.setInteger(
                MediaFormat.KEY_PCM_ENCODING,
                android.media.AudioFormat.ENCODING_PCM_16BIT,
            )
            try {
                decoder.configure(format, null, null, 0)
                decoder.start()
            } catch (e: Exception) {
                fail(
                    VideoErrorKind.AUDIO_GAGAL,
                    reason = "transcode_decoder_configure:" +
                        e.javaClass.simpleName,
                )
            }

            val startUs = trim.startMs * 1000
            val endUs = trim.endMs * 1000
            // Posisi extractor sudah diatur openAudioExtractor sesuai
            // strategi (tanpa seek untuk start 0 / scan ulang), jadi
            // seek yang terbukti melompat ke EOS tidak dipakai di sini.
            // Koreksi offset pts yang sama dengan remux.
            val ptsShiftUs = audioPtsShiftUs(positioned.firstPtsUs, startUs, endUs)
            if (ptsShiftUs != 0L) {
                DebugLog.log(
                    context, "video",
                    "audio tahap=transcode_decode pts_offset " +
                        "shiftUs=$ptsShiftUs " +
                        "samplePertamaUs=${positioned.firstPtsUs}",
                )
            }
            var fed = 0
            var sampleRate = internal.info.audioSampleRate
            var channels = internal.info.audioChannels.coerceAtLeast(1)
            var pcmEncoding = android.media.AudioFormat.ENCODING_PCM_16BIT
            val chunks = ArrayList<ShortArray>()
            var totalFrames = 0L
            var maxFrames = Long.MAX_VALUE
            var inputDone = false
            var outputDone = false
            var lastActivityMs = System.currentTimeMillis()
            val bufferInfo = MediaCodec.BufferInfo()
            while (!outputDone) {
                if (isCancelled()) throw CancelledSignal()
                if (System.currentTimeMillis() - lastActivityMs > 15_000) {
                    fail(
                        VideoErrorKind.AUDIO_GAGAL,
                        reason = "transcode_decode_stall",
                    )
                }
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        lastActivityMs = System.currentTimeMillis()
                        val buffer = decoder.getInputBuffer(inputIndex)
                        val rawPtsUs = extractor.sampleTime
                        val ptsUs = if (rawPtsUs < 0) rawPtsUs
                            else rawPtsUs - ptsShiftUs
                        if (buffer == null || ptsUs < 0 || ptsUs >= endUs) {
                            decoder.queueInputBuffer(
                                inputIndex, 0, 0, 0,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0) {
                                decoder.queueInputBuffer(
                                    inputIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                decoder.queueInputBuffer(
                                    inputIndex, 0, size, ptsUs, 0,
                                )
                                fed++
                                extractor.advance()
                            }
                        }
                    }
                }
                val outputIndex = decoder.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outputIndex >= 0 -> {
                        lastActivityMs = System.currentTimeMillis()
                        val isEos = bufferInfo.flags and
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (bufferInfo.size > 0 && sampleRate > 0) {
                            if (maxFrames == Long.MAX_VALUE) {
                                maxFrames = trim.durationMs * sampleRate / 1000
                            }
                            val buffer = decoder.getOutputBuffer(outputIndex)
                            if (buffer != null) {
                                val mono = outputBufferToMono(
                                    buffer, bufferInfo, channels, pcmEncoding,
                                )
                                // Buang sample sebelum start, cap di akhir trim.
                                var skip = 0
                                val ptsUs = bufferInfo.presentationTimeUs
                                if (ptsUs < startUs) {
                                    skip = ((startUs - ptsUs) * sampleRate /
                                        1_000_000).toInt()
                                }
                                val room = (maxFrames - totalFrames)
                                    .coerceAtLeast(0).toInt()
                                val from = skip.coerceAtMost(mono.size)
                                val take = minOf(mono.size - from, room)
                                if (take > 0) {
                                    chunks.add(mono.copyOfRange(from, from + take))
                                    totalFrames += take
                                    onProgress(
                                        (totalFrames * 1000 / sampleRate).toInt(),
                                        trim.durationMs.toInt(),
                                    )
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outputIndex, false)
                        if (isEos) outputDone = true
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        lastActivityMs = System.currentTimeMillis()
                        val outFormat = decoder.outputFormat
                        val sr = formatInt(outFormat, MediaFormat.KEY_SAMPLE_RATE, 0)
                        if (sr > 0) sampleRate = sr
                        val ch = formatInt(outFormat, MediaFormat.KEY_CHANNEL_COUNT, 0)
                        if (ch > 0) channels = ch
                        val enc = formatInt(outFormat, MediaFormat.KEY_PCM_ENCODING, 0)
                        if (enc > 0) pcmEncoding = enc
                    }
                }
            }
            if (totalFrames == 0L || sampleRate <= 0) {
                // Bukan Fail di sini: pemanggil memutuskan scan ulang
                // (sesudah seek) atau error akhir dengan bukti posisi.
                return DecodeAttempt(
                    null, fed, positioned.firstPtsUs, ptsShiftUs,
                    sampleRate, extractor.trackCount, internal.audioTrack,
                    positioned.sampleTrackIndex,
                )
            }
            val samples = ShortArray(totalFrames.toInt())
            var offset = 0
            for (chunk in chunks) {
                chunk.copyInto(samples, offset)
                offset += chunk.size
            }
            DebugLog.log(
                context, "video",
                "audio tahap=transcode_decode selesai strategi=" +
                    "${audioSeekStrategyLogName(strategy)} terumpan=$fed " +
                    "framePcm=$totalFrames " +
                    "firstPtsUs=${positioned.firstPtsUs}",
            )
            return DecodeAttempt(
                MonoPcm(samples, sampleRate), fed, positioned.firstPtsUs,
                ptsShiftUs, sampleRate, extractor.trackCount,
                internal.audioTrack, positioned.sampleTrackIndex,
            )
        } finally {
            releaseCodec(codec)
            extractor.release()
        }
    }

    private fun outputBufferToMono(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        channels: Int,
        pcmEncoding: Int,
    ): ShortArray {
        val slice = buffer.duplicate()
        slice.position(info.offset)
        slice.limit(info.offset + info.size)
        slice.order(ByteOrder.nativeOrder())
        return if (pcmEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) {
            val floats = slice.asFloatBuffer()
            val frames = floats.remaining() / channels.coerceAtLeast(1)
            val out = ShortArray(frames)
            for (i in 0 until frames) {
                var sum = 0f
                for (c in 0 until channels) sum += floats.get(i * channels + c)
                val value = (sum / channels).coerceIn(-1f, 1f)
                out[i] = (value * 32767).roundToInt().toShort()
            }
            out
        } else {
            val shorts = slice.asShortBuffer()
            val interleaved = ShortArray(shorts.remaining())
            shorts.get(interleaved)
            downmixToMono(interleaved, channels)
        }
    }

    private fun encodeAacMono(
        pcm: ShortArray,
        sampleRate: Int,
        tmpFile: File,
        isCancelled: () -> Boolean,
    ): Int {
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            val encoder = MediaCodec.createEncoderByType(
                MediaFormat.MIMETYPE_AUDIO_AAC,
            )
            codec = encoder
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1,
            )
            format.setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
            format.setInteger(
                MediaFormat.KEY_AAC_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AACObjectLC,
            )
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()
            muxer = MediaMuxer(
                tmpFile.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
            )
            var trackIndex = -1
            var inputOffset = 0
            var inputDone = false
            var outputDone = false
            var written = 0
            var lastActivityMs = System.currentTimeMillis()
            val bufferInfo = MediaCodec.BufferInfo()
            while (!outputDone) {
                if (isCancelled()) throw CancelledSignal()
                if (System.currentTimeMillis() - lastActivityMs > 15_000) {
                    fail(
                        VideoErrorKind.AUDIO_GAGAL,
                        reason = "transcode_encode_stall tertulis=$written",
                    )
                }
                if (!inputDone) {
                    val inputIndex = encoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        lastActivityMs = System.currentTimeMillis()
                        val buffer = encoder.getInputBuffer(inputIndex)
                        if (buffer == null || inputOffset >= pcm.size) {
                            encoder.queueInputBuffer(
                                inputIndex, 0, 0,
                                pcm.size.toLong() * 1_000_000 / sampleRate,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            buffer.clear()
                            buffer.order(ByteOrder.nativeOrder())
                            val capacitySamples = buffer.remaining() / 2
                            val take = minOf(
                                capacitySamples, pcm.size - inputOffset, 4096,
                            )
                            val shorts = buffer.asShortBuffer()
                            shorts.put(pcm, inputOffset, take)
                            val ptsUs = inputOffset.toLong() * 1_000_000 / sampleRate
                            encoder.queueInputBuffer(
                                inputIndex, 0, take * 2, ptsUs, 0,
                            )
                            inputOffset += take
                        }
                    }
                }
                val outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outputIndex >= 0 -> {
                        lastActivityMs = System.currentTimeMillis()
                        val isEos = bufferInfo.flags and
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val isConfig = bufferInfo.flags and
                            MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (bufferInfo.size > 0 && !isConfig && muxerStarted) {
                            val buffer = encoder.getOutputBuffer(outputIndex)
                            if (buffer != null) {
                                buffer.position(bufferInfo.offset)
                                buffer.limit(bufferInfo.offset + bufferInfo.size)
                                muxer.writeSampleData(trackIndex, buffer, bufferInfo)
                                written++
                            }
                        }
                        encoder.releaseOutputBuffer(outputIndex, false)
                        if (isEos) outputDone = true
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        lastActivityMs = System.currentTimeMillis()
                        trackIndex = muxer.addTrack(encoder.outputFormat)
                        muxer.start()
                        muxerStarted = true
                    }
                }
            }
            if (written == 0 || !muxerStarted) {
                fail(
                    VideoErrorKind.AUDIO_GAGAL,
                    reason = "transcode_encode_no_samples tertulis=$written " +
                        "muxerStarted=$muxerStarted",
                )
            }
            muxer.stop()
            muxerStarted = false
            return written
        } finally {
            if (muxerStarted) {
                try {
                    muxer?.stop()
                } catch (ignored: Exception) {
                }
            }
            try {
                muxer?.release()
            } catch (ignored: Exception) {
            }
            releaseCodec(codec)
        }
    }

    // ------------------------------------------------------------ helper

    private fun hasCsd(format: MediaFormat, key: String): Boolean = try {
        val buffer = format.getByteBuffer(key)
        buffer != null && buffer.remaining() > 0
    } catch (ignored: Exception) {
        false
    }

    private fun copyCsd(from: MediaFormat, to: MediaFormat) {
        for (key in listOf("csd-0", "csd-1", "csd-2")) {
            try {
                val buffer = from.getByteBuffer(key)
                if (buffer != null) {
                    val copy = ByteBuffer.allocate(buffer.remaining())
                    copy.put(buffer.duplicate())
                    copy.flip()
                    to.setByteBuffer(key, copy)
                }
            } catch (ignored: Exception) {
                // csd tidak ada untuk codec ini; decoder yang menilai.
            }
        }
    }

    private fun releaseCodec(codec: MediaCodec?) {
        if (codec == null) return
        try {
            codec.stop()
        } catch (ignored: Exception) {
        }
        try {
            codec.release()
        } catch (ignored: Exception) {
        }
    }

    private fun formatString(format: MediaFormat, key: String): String? = try {
        format.getString(key)
    } catch (e: Exception) {
        null
    }

    private fun formatInt(format: MediaFormat, key: String, default: Int): Int = try {
        format.getInteger(key)
    } catch (e: Exception) {
        default
    }

    private fun formatLong(format: MediaFormat, key: String, default: Long): Long = try {
        format.getLong(key)
    } catch (e: Exception) {
        default
    }
}
