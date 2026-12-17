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
import java.io.FileOutputStream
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

sealed interface VideoCopyResult {
    data class Success(val file: File, val sizeBytes: Long) : VideoCopyResult
    data class Failure(val error: VideoError) : VideoCopyResult
    data object Cancelled : VideoCopyResult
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

    private class ProbeInternal(
        val info: VideoInfo,
        val videoTrack: Int,
        val audioTrack: Int,
        val videoFormat: MediaFormat,
        val audioFormat: MediaFormat?,
    )

    /**
     * Sumber video untuk extractor/retriever: Uri picker apa adanya, atau
     * file cache lokal hasil [copyToCache]. Ekstraksi frame+audio memakai
     * file lokal supaya perilaku extractor konsisten dan tidak tergantung
     * provider Uri (stream cloud/picker yang tidak bisa dibuka ulang,
     * seek yang berbeda antar provider).
     */
    private class VideoSource(val uri: Uri?, val file: File?) {
        fun openExtractor(context: Context, extractor: MediaExtractor) {
            if (file != null) {
                extractor.setDataSource(file.absolutePath)
            } else if (uri != null) {
                extractor.setDataSource(context, uri, null)
            }
        }

        fun openRetriever(context: Context, retriever: MediaMetadataRetriever) {
            if (file != null) {
                retriever.setDataSource(file.absolutePath)
            } else if (uri != null) {
                retriever.setDataSource(context, uri)
            }
        }
    }

    // ---------------------------------------------------------------- probe

    /** Probe metadata video dari [uri]. Blocking, background thread. */
    fun probe(context: Context, uri: Uri): VideoProbeResult =
        probeSource(context, VideoSource(uri, null))

    private fun probeSource(context: Context, source: VideoSource): VideoProbeResult {
        val extractor = MediaExtractor()
        return try {
            openExtractor(context, source, extractor)
            val internal = probeInternal(context, source, extractor)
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

    private fun openExtractor(
        context: Context,
        source: VideoSource,
        extractor: MediaExtractor,
    ) {
        try {
            source.openExtractor(context, extractor)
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
        source: VideoSource,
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
                source.openRetriever(context, retriever)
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
    ): VideoFramesResult = extractFramesSource(
        context, VideoSource(uri, null), startMs, durationMs, fps,
        onProgress, isCancelled,
    )

    /** Sama seperti [extractFrames] tetapi dari file cache lokal. */
    fun extractFrames(
        context: Context,
        file: File,
        startMs: Long,
        durationMs: Long,
        fps: Int,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): VideoFramesResult = extractFramesSource(
        context, VideoSource(null, file), startMs, durationMs, fps,
        onProgress, isCancelled,
    )

    private fun extractFramesSource(
        context: Context,
        source: VideoSource,
        startMs: Long,
        durationMs: Long,
        fps: Int,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
    ): VideoFramesResult {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            openExtractor(context, source, extractor)
            val internal = probeInternal(context, source, extractor)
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
     * Salin video terpilih ke file cache lokal sebelum ekstraksi frame +
     * audio (v1.3.3): perilaku MediaExtractor terhadap file lokal
     * konsisten, tidak tergantung provider Uri picker/cloud (stream yang
     * tidak bisa dibuka ulang, seek berbeda antar provider). Batas
     * [VIDEO_COPY_MAX_BYTES]; gagal salin = error jujur, bukan diam-diam
     * lanjut dari Uri. Pemanggil pemilik file hasil dan wajib menghapusnya
     * sesudah ekstraksi; sisa salinan lama di folder yang sama dibersihkan
     * di awal (satu ekstraksi berjalan dalam satu waktu).
     * [onProgress] menerima (byteTersalin, totalByteDiketahuiAtauNull).
     * Blocking, background thread.
     */
    fun copyToCache(
        context: Context,
        uri: Uri,
        onProgress: (Long, Long?) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): VideoCopyResult {
        val dir = File(context.cacheDir, "video_source").apply { mkdirs() }
        try {
            dir.listFiles()?.forEach { it.delete() }
        } catch (ignored: Exception) {
            // Cache boleh dibersihkan sistem kapan saja.
        }
        val knownSize = try {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use {
                it.length
            } ?: -1L
        } catch (e: Exception) {
            -1L
        }
        if (knownSize > VIDEO_COPY_MAX_BYTES) {
            DebugLog.log(
                context, "video",
                "salin gagal sebab=terlalu_besar ukuran=$knownSize",
            )
            return VideoCopyResult.Failure(
                VideoError(
                    VideoErrorKind.TIDAK_BISA_DIBUKA,
                    "Video terlalu besar untuk diproses " +
                        "(maks ${VIDEO_COPY_MAX_BYTES / (1024 * 1024)} MB). " +
                        "Coba video yang lebih pendek atau lebih kecil.",
                ),
            )
        }
        if (knownSize > 0 && dir.usableSpace in 1 until knownSize) {
            DebugLog.log(
                context, "video",
                "salin gagal sebab=ruang_kurang ukuran=$knownSize " +
                    "tersedia=${dir.usableSpace}",
            )
            return VideoCopyResult.Failure(
                VideoError(
                    VideoErrorKind.TIDAK_BISA_DIBUKA,
                    "Ruang penyimpanan tidak cukup untuk memproses video ini. " +
                        "Kosongkan ruang lalu coba lagi.",
                ),
            )
        }
        val dest = File(dir, "sumber_${System.nanoTime()}.bin")
        var total = 0L
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: fail(VideoErrorKind.TIDAK_BISA_DIBUKA, reason = "salin_stream_null")
            input.use { stream ->
                FileOutputStream(dest).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (isCancelled()) throw CancelledSignal()
                        val read = stream.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > VIDEO_COPY_MAX_BYTES) {
                            fail(
                                VideoErrorKind.TIDAK_BISA_DIBUKA,
                                reason = "salin_terlalu_besar ukuran=$total",
                            )
                        }
                        out.write(buffer, 0, read)
                        onProgress(total, if (knownSize > 0) knownSize else null)
                    }
                }
            }
            if (total <= 0) {
                fail(VideoErrorKind.FILE_RUSAK, reason = "salin_kosong")
            }
            DebugLog.log(context, "video", "salin ok ukuran=$total")
            return VideoCopyResult.Success(dest, total)
        } catch (e: CancelledSignal) {
            dest.delete()
            DebugLog.log(context, "video", "salin batal tersalin=$total")
            return VideoCopyResult.Cancelled
        } catch (e: Fail) {
            dest.delete()
            DebugLog.log(
                context, "video",
                "salin gagal sebab=${e.reason.ifBlank { e.error.kind.name }}",
            )
            val message = if (e.reason.startsWith("salin_terlalu_besar")) {
                "Video terlalu besar untuk diproses " +
                    "(maks ${VIDEO_COPY_MAX_BYTES / (1024 * 1024)} MB). " +
                    "Coba video yang lebih pendek atau lebih kecil."
            } else {
                e.error.message
            }
            return VideoCopyResult.Failure(VideoError(e.error.kind, message))
        } catch (e: Exception) {
            dest.delete()
            DebugLog.log(
                context, "video",
                "salin gagal exception=${e.javaClass.simpleName} tersalin=$total",
            )
            return VideoCopyResult.Failure(
                VideoError(
                    VideoErrorKind.TIDAK_BISA_DIBUKA,
                    "Video gagal disalin ke penyimpanan lokal. " +
                        "File mungkin sudah dipindah atau izinnya dicabut.",
                ),
            )
        }
    }

    /** Konteks audio hasil pre-scan: timeline ternormalisasi + bukti. */
    private class AudioContext(
        val info: VideoInfo,
        val trim: TrimRange,
        val plan: AudioPlan,
        val shiftUs: Long,
        val frameDurationUs: Long,
        val preScan: AudioPreScan,
        val firstRawPtsUs: Long?,
        val aacConfig: AacConfig?,
    )

    /**
     * Ekstrak audio asli rentang trim yang sama ke file tujuan.
     * [destFileWithoutExtension] mis. File(dir, "sound_<stickerId>");
     * ekstensi (.m4a/.opus) ditentukan jalur codec dan file final
     * dikembalikan di hasil. Pipeline v1.3.3: pre-scan sample di rentang
     * trim (timeline dinormalisasi, pts negatif sah bukan EOS), lalu
     * rantai cadangan remux -> transcode -> decode timestamp sintesis,
     * tiap lapis log tahap + sebab. Hasil diverifikasi [validateSound]
     * (<=999.000 byte target aman, <=10 detik) dan durasinya dibandingkan perkiraan pre-scan.
     * Tanpa track audio = [VideoAudioResult.NoAudio]; nol sample di
     * rentang trim = error spesifik di awal. [onProgress] menerima
     * (msTerproses, msRentang). Blocking.
     */
    fun extractAudio(
        context: Context,
        uri: Uri,
        startMs: Long,
        durationMs: Long,
        destFileWithoutExtension: File,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): VideoAudioResult = extractAudioSource(
        context, VideoSource(uri, null), startMs, durationMs,
        destFileWithoutExtension, onProgress, isCancelled,
    )

    /** Sama seperti [extractAudio] tetapi dari file cache lokal. */
    fun extractAudio(
        context: Context,
        file: File,
        startMs: Long,
        durationMs: Long,
        destFileWithoutExtension: File,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): VideoAudioResult = extractAudioSource(
        context, VideoSource(null, file), startMs, durationMs,
        destFileWithoutExtension, onProgress, isCancelled,
    )

    private fun extractAudioSource(
        context: Context,
        source: VideoSource,
        startMs: Long,
        durationMs: Long,
        destFileWithoutExtension: File,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
    ): VideoAudioResult {
        var tmpFile: File? = null
        var stage = "probe"
        var logMime = "-"
        var logSampleRate = 0
        var logChannels = 0
        try {
            val info = when (val probe = probeSource(context, source)) {
                is VideoProbeResult.Success -> probe.info
                is VideoProbeResult.Failure ->
                    return VideoAudioResult.Failure(probe.error)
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
            val plan = decideAudioPlan(
                info.audioMime, Build.VERSION.SDK_INT,
                info.audioBitRate, trim.durationMs,
            )
            val parent = destFileWithoutExtension.parentFile
                ?: fail(VideoErrorKind.AUDIO_GAGAL, reason = "dest_tanpa_parent")
            parent.mkdirs()
            val baseName = destFileWithoutExtension.name
            DebugLog.log(
                context, "video",
                "audio mulai plan=$plan mime=$logMime sr=$logSampleRate " +
                    "kanal=$logChannels trim=${trim.startMs}+${trim.durationMs}ms",
            )

            stage = "prescan"
            val audio = preScanAudio(context, source, info, trim, plan, isCancelled)
            if (audio.preScan.includedCount == 0) {
                throw Fail(
                    VideoError(
                        VideoErrorKind.AUDIO_GAGAL,
                        "Suara video tidak ada di rentang potongan ini. " +
                            "Coba rentang lain, atau buat stiker tanpa suara.",
                    ),
                    "prescan_tanpa_sample_dalam_trim " +
                        "terlihat=${audio.preScan.totalScanned} " +
                        "firstRawPtsUs=${audio.firstRawPtsUs} " +
                        "shiftUs=${audio.shiftUs}",
                )
            }
            val chain = audioAttemptChain(plan, audio.preScan)
            val skipReason = audioChainSkipReason(plan, audio.preScan)
            DebugLog.log(
                context, "video",
                "audio rantai=${chain.joinToString(">") { it.name.lowercase() }} " +
                    "lewati=${skipReason ?: "tidak_ada"}",
            )
            val expectedMs = minOf(
                trim.durationMs,
                audio.preScan.predictedDurationUs / 1000,
            ).coerceAtLeast(1)

            for ((attemptIndex, attempt) in chain.withIndex()) {
                stage = when (attempt) {
                    AudioAttempt.REMUX -> "remux"
                    AudioAttempt.TRANSCODE -> "transcode"
                    AudioAttempt.TRANSCODE_SINTESIS -> "transcode_sintesis"
                }
                val nextAttempt = chain.getOrNull(attemptIndex + 1)
                try {
                    val attemptPlan = if (attempt == AudioAttempt.REMUX) {
                        plan
                    } else {
                        AudioPlan.TRANSCODE_AAC
                    }
                    val ext = audioPlanExtension(attemptPlan)
                        ?: fail(
                            VideoErrorKind.AUDIO_GAGAL,
                            reason = "plan_tanpa_ekstensi",
                        )
                    val tmp = File(parent, "$baseName.tmp.$ext")
                    tmpFile = tmp
                    if (tmp.exists()) tmp.delete()
                    val written = when (attempt) {
                        AudioAttempt.REMUX -> remuxAudioAttempt(
                            context, source, audio, tmp,
                            onProgress, isCancelled,
                        )
                        AudioAttempt.TRANSCODE -> transcodeAudioAttempt(
                            context, source, audio, tmp, synthetic = false,
                            onProgress, isCancelled,
                        )
                        AudioAttempt.TRANSCODE_SINTESIS -> transcodeAudioAttempt(
                            context, source, audio, tmp, synthetic = true,
                            onProgress, isCancelled,
                        )
                    }
                    val validationStage = stage
                    stage = "validasi"
                    val sizeBytes = if (tmp.exists()) tmp.length() else 0
                    val retrieverDurationMs = probeDurationMs(tmp)
                    val durationForValidate = if (retrieverDurationMs > 0) {
                        retrieverDurationMs
                    } else {
                        written.durationMs
                    }
                    val validationError =
                        validateSound(ext, sizeBytes, durationForValidate, WaSpec.SOUND_ENCODE_MAX_BYTES)
                    if (validationError != null) {
                        throw Fail(
                            VideoError(VideoErrorKind.AUDIO_GAGAL, validationError),
                            "validasi_gagal tahap=$validationStage " +
                                "ukuran=$sizeBytes durasiMs=$durationForValidate " +
                                "tertulis=${written.written}",
                        )
                    }
                    if (retrieverDurationMs > 0 &&
                        audioDurationMismatch(expectedMs, retrieverDurationMs)
                    ) {
                        throw Fail(
                            VideoError(
                                VideoErrorKind.AUDIO_GAGAL,
                                videoErrorMessage(VideoErrorKind.AUDIO_GAGAL),
                            ),
                            "durasi_mismatch tahap=$validationStage " +
                                "perkiraanMs=$expectedMs " +
                                "hasilMs=$retrieverDurationMs",
                        )
                    }
                    val dest = File(parent, "$baseName.$ext")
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
                        "audio ok tahap=$validationStage plan=$attemptPlan " +
                            "mime=$logMime sr=$logSampleRate kanal=$logChannels " +
                            "ext=$ext ukuran=${dest.length()} " +
                            "durasiMs=$durationForValidate " +
                            "tertulis=${written.written} " +
                            "trim=${trim.startMs}+${trim.durationMs}ms",
                    )
                    return VideoAudioResult.Success(
                        dest,
                        SoundInfo(ext, dest.length(), durationForValidate),
                        attemptPlan,
                    )
                } catch (e: CancelledSignal) {
                    throw e
                } catch (e: Fail) {
                    tmpFile?.delete()
                    tmpFile = null
                    DebugLog.log(
                        context, "video",
                        "audio tahap=$stage hasil=gagal " +
                            "sebab=${e.reason.ifBlank { e.error.kind.name }} " +
                            "fallback=" +
                            (nextAttempt?.name?.lowercase() ?: "tidak_ada"),
                    )
                    if (nextAttempt == null) throw e
                } catch (e: Exception) {
                    tmpFile?.delete()
                    tmpFile = null
                    DebugLog.log(
                        context, "video",
                        "audio tahap=$stage hasil=gagal " +
                            "sebab=exception:${e.javaClass.simpleName} fallback=" +
                            (nextAttempt?.name?.lowercase() ?: "tidak_ada"),
                    )
                    if (nextAttempt == null) {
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
            fail(VideoErrorKind.AUDIO_GAGAL, reason = "semua_jalur_gagal")
        } catch (e: CancelledSignal) {
            tmpFile?.delete()
            DebugLog.log(
                context, "video",
                "audio batal tahap=$stage mime=$logMime",
            )
            return VideoAudioResult.Cancelled
        } catch (e: Fail) {
            tmpFile?.delete()
            DebugLog.log(
                context, "video",
                "audio gagal tahap=$stage mime=$logMime sr=$logSampleRate " +
                    "kanal=$logChannels " +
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
                "audio gagal tahap=$stage mime=$logMime sr=$logSampleRate " +
                    "kanal=$logChannels " +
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

    /**
     * Buka extractor segar dan pilih track audio. Scan selalu dari sample
     * pertama container (tanpa seek): posisi deterministik untuk semua
     * container, pts negatif priming terlihat apa adanya, dan sample
     * sebelum trim dibuang berdasarkan pts efektif. Pemanggil pemilik
     * extractor dan wajib release.
     */
    private fun openAudioTrack(
        context: Context,
        source: VideoSource,
    ): Pair<MediaExtractor, ProbeInternal> {
        val extractor = MediaExtractor()
        try {
            openExtractor(context, source, extractor)
            val internal = probeInternal(context, source, extractor)
            if (internal.audioTrack < 0 || internal.audioFormat == null) {
                fail(VideoErrorKind.AUDIO_GAGAL, reason = "audio_format_null")
            }
            extractor.selectTrack(internal.audioTrack)
            return extractor to internal
        } catch (e: Exception) {
            extractor.release()
            throw e
        }
    }

    /**
     * Pre-scan sample audio: hitung sample yang masuk rentang trim +
     * pts pertama/terakhir + monoton atau tidak, SEBELUM jalur dipilih.
     * Akhir file dikenali dari sampleTrackIndex<0 / advance() false;
     * sampleTime negatif (termasuk -1) adalah pts sah, bukan EOS.
     */
    private fun preScanAudio(
        context: Context,
        source: VideoSource,
        info: VideoInfo,
        trim: TrimRange,
        plan: AudioPlan,
        isCancelled: () -> Boolean,
    ): AudioContext {
        val (extractor, internal) = openAudioTrack(context, source)
        try {
            val audioFormat = internal.audioFormat
                ?: fail(VideoErrorKind.AUDIO_GAGAL, reason = "prescan_format_null")
            val aacConfig = if (info.audioMime == "audio/mp4a-latm") {
                csdBytes(audioFormat, "csd-0")?.let {
                    parseAacAudioSpecificConfig(it)
                }
            } else {
                null
            }
            val audioDurationUs = formatLong(
                audioFormat, MediaFormat.KEY_DURATION, 0,
            )
            val frameDurationUs = audioFrameDurationUs(
                info.audioMime, info.audioSampleRate,
            )
            val startUs = trim.startMs * 1000
            val endUs = trim.endMs * 1000
            // Array primitif: scan video panjang bisa ratusan ribu
            // sample, ArrayList<Long> membengkak karena boxing.
            var rawPtsArray = LongArray(4096)
            var rawPtsCount = 0
            var firstRawPtsUs: Long? = null
            var shiftUs = 0L
            var previousEffectiveUs: Long? = null
            var monotonicSoFar = true
            while (extractor.sampleTrackIndex >= 0) {
                // Pts mentah bisa negatif sah (priming/edit list) atau
                // tepat -1; hanya sampleTrackIndex yang menandai EOS.
                val rawPtsUs = extractor.sampleTime
                if (firstRawPtsUs == null) {
                    firstRawPtsUs = rawPtsUs
                    shiftUs = audioTimelineShiftUs(
                        rawPtsUs, audioDurationUs, info.durationMs * 1000,
                    )
                }
                if (rawPtsCount == rawPtsArray.size) {
                    rawPtsArray = rawPtsArray.copyOf(rawPtsArray.size * 2)
                }
                rawPtsArray[rawPtsCount++] = rawPtsUs
                val effectivePtsUs = rawPtsUs - shiftUs
                val previous = previousEffectiveUs
                if (previous != null && effectivePtsUs <= previous) {
                    monotonicSoFar = false
                }
                previousEffectiveUs = effectivePtsUs
                if (rawPtsCount % 4096 == 0 && isCancelled()) {
                    throw CancelledSignal()
                }
                if (rawPtsCount >= 2_000_000) {
                    DebugLog.log(
                        context, "video",
                        "audio prescan berhenti sebab=batas_scan " +
                            "terlihat=$rawPtsCount",
                    )
                    break
                }
                // Jauh sesudah akhir trim dan sejauh ini monoton: sample
                // berikutnya hanya makin jauh. Pts tidak monoton tetap
                // di-scan sampai EOS supaya gambarnya utuh.
                if (monotonicSoFar && effectivePtsUs > endUs + 2_000_000) break
                if (!extractor.advance()) break
            }
            val preScan = analyzeAudioPts(
                rawPtsArray, rawPtsCount, shiftUs, frameDurationUs,
                startUs, endUs,
            )
            DebugLog.log(
                context, "video",
                "audio prescan terlihat=${preScan.totalScanned} " +
                    "masukTrim=${preScan.includedCount} " +
                    "firstRawPtsUs=$firstRawPtsUs shiftUs=$shiftUs " +
                    "firstPtsUs=${preScan.firstIncludedPtsUs} " +
                    "lastPtsUs=${preScan.lastIncludedPtsUs} " +
                    "monoton=${preScan.monotonic} " +
                    "jedaAwalUs=${preScan.lateGapUs} " +
                    "perkiraanDurasiUs=${preScan.predictedDurationUs} " +
                    "frameUs=$frameDurationUs " +
                    "aacCore=${aacConfig?.coreSampleRate}x" +
                    "${aacConfig?.coreChannels} " +
                    "aacKeluaran=${aacConfig?.outputSampleRate}x" +
                    "${aacConfig?.outputChannels}",
            )
            return AudioContext(
                info, trim, plan, shiftUs, frameDurationUs,
                preScan, firstRawPtsUs, aacConfig,
            )
        } finally {
            extractor.release()
        }
    }

    private fun csdBytes(format: MediaFormat, key: String): ByteArray? = try {
        val buffer = format.getByteBuffer(key) ?: return null
        val copy = ByteArray(buffer.remaining())
        buffer.duplicate().get(copy)
        copy
    } catch (ignored: Exception) {
        null
    }

    /**
     * Remux sample audio rentang trim tanpa re-encode. Timestamp
     * keluaran = pts efektif - awal trim, di-clamp tidak negatif dan
     * wajib naik tegas. Format muxer memakai rate/kanal KELUARAN AAC
     * (HE-AAC core 22050 mono -> keluaran 44100 stereo) supaya
     * container hasil sama dengan aslinya; csd-0 asli disalin, yang
     * hilang disintesis dari profil/rate core/kanal core.
     */
    private fun remuxAudioAttempt(
        context: Context,
        source: VideoSource,
        audio: AudioContext,
        tmpFile: File,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
    ): AudioWriteResult {
        val (extractor, internal) = openAudioTrack(context, source)
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            val info = audio.info
            val trim = audio.trim
            val audioFormat = internal.audioFormat
                ?: fail(VideoErrorKind.AUDIO_GAGAL, reason = "remux_format_null")
            val outputFormat = when (audio.plan) {
                AudioPlan.REMUX_OPUS -> MediaMuxer.OutputFormat.MUXER_OUTPUT_OGG
                else -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            }
            muxer = MediaMuxer(tmpFile.absolutePath, outputFormat)
            val muxSampleRate = (audio.aacConfig?.outputSampleRate
                ?: info.audioSampleRate).coerceAtLeast(8000)
            val muxChannels = (audio.aacConfig?.outputChannels
                ?: info.audioChannels).coerceAtLeast(1)
            val muxFormat = MediaFormat.createAudioFormat(
                info.audioMime ?: "audio/mp4a-latm", muxSampleRate, muxChannels,
            )
            copyCsd(audioFormat, muxFormat)
            var csdState = if (hasCsd(audioFormat, "csd-0")) "ada" else "tidak_ada"
            if (info.audioMime == "audio/mp4a-latm") {
                val profile = audio.aacConfig?.objectType
                    ?: formatInt(audioFormat, MediaFormat.KEY_AAC_PROFILE, 2)
                        .let { if (it in 1..4) it else 2 }
                muxFormat.setInteger(MediaFormat.KEY_AAC_PROFILE, profile)
                if (!hasCsd(audioFormat, "csd-0")) {
                    val asc = aacAudioSpecificConfig(
                        profile.coerceIn(1, 4),
                        info.audioSampleRate,
                        info.audioChannels.coerceAtLeast(1),
                    )
                    if (asc != null) {
                        muxFormat.setByteBuffer("csd-0", ByteBuffer.wrap(asc))
                        csdState = "sintesis"
                    }
                }
            }
            if (info.audioBitRate > 0) {
                muxFormat.setInteger(MediaFormat.KEY_BIT_RATE, info.audioBitRate)
            }
            DebugLog.log(
                context, "video",
                "audio tahap=remux mulai plan=${audio.plan} " +
                    "mime=${info.audioMime} srCore=${info.audioSampleRate} " +
                    "kanalCore=${info.audioChannels} srMuxer=$muxSampleRate " +
                    "kanalMuxer=$muxChannels csd0=$csdState",
            )
            val trackIndex = muxer.addTrack(muxFormat)
            muxer.start()
            muxerStarted = true

            val startUs = trim.startMs * 1000
            val endUs = trim.endMs * 1000
            val buffer = ByteBuffer.allocate(512 * 1024)
            val bufferInfo = MediaCodec.BufferInfo()
            val remuxBaseUs = audioRemuxBaseUs(
                audio.preScan.firstIncludedPtsUs ?: startUs, startUs,
            )
            var written = 0
            var seen = 0
            var firstEffectiveUs: Long? = null
            var lastEffectiveUs: Long? = null
            var lastOutputPtsUs = -1L
            while (extractor.sampleTrackIndex >= 0) {
                if (isCancelled()) throw CancelledSignal()
                val rawPtsUs = extractor.sampleTime
                val effectivePtsUs = rawPtsUs - audio.shiftUs
                if (effectivePtsUs >= endUs) break
                seen++
                if (audioSampleOverlapsTrim(
                        effectivePtsUs, audio.frameDurationUs, startUs, endUs,
                    )
                ) {
                    if (extractor.sampleFlags and
                        MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0
                    ) {
                        fail(
                            VideoErrorKind.AUDIO_GAGAL,
                            reason = "remux_sample_encrypted tertulis=$written",
                        )
                    }
                    buffer.clear()
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) {
                        fail(
                            VideoErrorKind.AUDIO_GAGAL,
                            reason = "remux_sample_kosong tertulis=$written " +
                                "ptsUs=$effectivePtsUs",
                        )
                    }
                    val outputPtsUs = audioOutputPtsUs(effectivePtsUs, remuxBaseUs)
                    if (written > 0 && outputPtsUs <= lastOutputPtsUs) {
                        fail(
                            VideoErrorKind.AUDIO_GAGAL,
                            reason = "remux_pts_tidak_naik " +
                                "outputPtsUs=$outputPtsUs " +
                                "sebelumnya=$lastOutputPtsUs tertulis=$written",
                        )
                    }
                    bufferInfo.offset = 0
                    bufferInfo.size = size
                    bufferInfo.presentationTimeUs = outputPtsUs
                    bufferInfo.flags = if (extractor.sampleFlags and
                        MediaExtractor.SAMPLE_FLAG_SYNC != 0
                    ) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    muxer.writeSampleData(trackIndex, buffer, bufferInfo)
                    written++
                    lastOutputPtsUs = outputPtsUs
                    if (firstEffectiveUs == null) firstEffectiveUs = effectivePtsUs
                    lastEffectiveUs = effectivePtsUs
                    onProgress(
                        ((effectivePtsUs - startUs).coerceAtLeast(0) / 1000).toInt(),
                        trim.durationMs.toInt(),
                    )
                }
                if (!extractor.advance()) break
            }
            if (written == 0) {
                fail(
                    VideoErrorKind.AUDIO_GAGAL,
                    reason = "remux_no_samples terlihat=$seen tertulis=0 " +
                        "prescanMasuk=${audio.preScan.includedCount} " +
                        "firstRawPtsUs=${audio.firstRawPtsUs} " +
                        "shiftUs=${audio.shiftUs}",
                )
            }
            muxer.stop()
            muxerStarted = false
            onProgress(trim.durationMs.toInt(), trim.durationMs.toInt())
            val durationMs = ((lastEffectiveUs ?: remuxBaseUs) +
                audio.frameDurationUs - remuxBaseUs) / 1000
            DebugLog.log(
                context, "video",
                "audio tahap=remux selesai terlihat=$seen tertulis=$written " +
                    "firstPtsUs=$firstEffectiveUs lastPtsUs=$lastEffectiveUs " +
                    "durasiMs=$durationMs",
            )
            return AudioWriteResult(durationMs.coerceAtLeast(1), written)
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
     * Transcode audio rentang trim ke AAC mono 64kbps 44,1kHz .m4a.
     * Mode normal memakai pts keluaran decoder untuk memotong/mengisi
     * hening; mode sintesis ([synthetic]=true, lapis terakhir rantai)
     * mengabaikan pts container yang rusak/tidak monoton dan menyusun
     * PCM berurutan dari urutan sample container. Rate/kanal PCM aktual
     * dibaca dari output format decoder (HE-AAC core 22050 mono bisa
     * keluar 44100 stereo), bukan asumsi format input; tiap chunk
     * di-downmix + resample ke 44,1kHz saat dirakit ke timeline trim.
     */
    private fun transcodeAudioAttempt(
        context: Context,
        source: VideoSource,
        audio: AudioContext,
        tmpFile: File,
        synthetic: Boolean,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
    ): AudioWriteResult {
        val stage = if (synthetic) "transcode_sintesis" else "transcode"
        val pcm = decodeAudioToTimelinePcm(
            context, source, audio, synthetic, onProgress, isCancelled,
        )
        val targetRate = 44_100
        val capped = pcm.copyOf(
            minOf(pcm.size, capTranscodeSamples(audio.trim.durationMs, targetRate)),
        )
        if (capped.isEmpty()) {
            fail(VideoErrorKind.AUDIO_GAGAL, reason = "${stage}_pcm_kosong")
        }
        val written = encodeAacMono(capped, targetRate, tmpFile, isCancelled)
        onProgress(audio.trim.durationMs.toInt(), audio.trim.durationMs.toInt())
        return AudioWriteResult(capped.size.toLong() * 1000 / targetRate, written)
    }

    /**
     * Decode sample masuk trim (plus satu sample pre-roll sebelum trim
     * untuk priming decoder/SBR) menjadi PCM mono 44,1kHz yang sudah
     * sejajar timeline trim: bagian sebelum awal trim dibuang, jeda
     * hening di awal/tengah diisi senyap, akhir dipotong di akhir trim.
     */
    private fun decodeAudioToTimelinePcm(
        context: Context,
        source: VideoSource,
        audio: AudioContext,
        synthetic: Boolean,
        onProgress: (Int, Int) -> Unit,
        isCancelled: () -> Boolean,
    ): ShortArray {
        val stage = if (synthetic) "transcode_sintesis" else "transcode"
        val (extractor, internal) = openAudioTrack(context, source)
        var codec: MediaCodec? = null
        try {
            val info = audio.info
            val trim = audio.trim
            val audioFormat = internal.audioFormat
                ?: fail(VideoErrorKind.AUDIO_GAGAL, reason = "${stage}_format_null")
            val mime = info.audioMime
                ?: fail(VideoErrorKind.AUDIO_GAGAL, reason = "${stage}_mime_null")
            val decoder = try {
                MediaCodec.createDecoderByType(mime)
            } catch (e: Exception) {
                fail(
                    VideoErrorKind.AUDIO_GAGAL,
                    reason = "${stage}_decoder_create:${e.javaClass.simpleName}",
                )
            }
            codec = decoder
            // Format input decoder: rate/kanal CORE + csd-0 apa adanya.
            val format = MediaFormat.createAudioFormat(
                mime,
                info.audioSampleRate.coerceAtLeast(8000),
                info.audioChannels.coerceAtLeast(1),
            )
            copyCsd(audioFormat, format)
            var csdState = if (hasCsd(audioFormat, "csd-0")) "ada" else "tidak_ada"
            if (mime == "audio/mp4a-latm") {
                val profile = audio.aacConfig?.objectType
                    ?: formatInt(audioFormat, MediaFormat.KEY_AAC_PROFILE, 2)
                        .let { if (it in 1..4) it else 2 }
                format.setInteger(MediaFormat.KEY_AAC_PROFILE, profile)
                format.setInteger(MediaFormat.KEY_IS_ADTS, 0)
                if (!hasCsd(audioFormat, "csd-0")) {
                    val asc = aacAudioSpecificConfig(
                        profile.coerceIn(1, 4),
                        info.audioSampleRate,
                        info.audioChannels.coerceAtLeast(1),
                    )
                    if (asc != null) {
                        format.setByteBuffer("csd-0", ByteBuffer.wrap(asc))
                        csdState = "sintesis"
                    }
                }
            }
            DebugLog.log(
                context, "video",
                "audio tahap=$stage mulai mime=$mime " +
                    "srCore=${info.audioSampleRate} kanalCore=${info.audioChannels} " +
                    "csd0=$csdState sintesis=$synthetic",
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
                    reason = "${stage}_decoder_configure:${e.javaClass.simpleName}",
                )
            }

            val startUs = trim.startMs * 1000
            val endUs = trim.endMs * 1000
            val targetRate = 44_100
            val maxTargetSamples = (trim.durationMs * targetRate / 1000).toInt()
            val firstFeedIndex = (audio.preScan.firstIncludedIndex - 1)
                .coerceAtLeast(0)
            val lastFeedIndex = audio.preScan.lastIncludedIndex
            // Pts umpan digeser +1 detik relatif awal trim supaya tidak
            // pernah negatif (pts efektif bisa -161ms); pts keluaran
            // decoder dikembalikan ke timeline efektif dengan geseran
            // konstan yang sama.
            val feedOffsetUs = 1_000_000L - startUs

            var sampleIndex = -1
            var fed = 0
            var firstFedEffectiveUs: Long? = null
            var outputRate = info.audioSampleRate
            var outputChannels = info.audioChannels.coerceAtLeast(1)
            var pcmEncoding = android.media.AudioFormat.ENCODING_PCM_16BIT
            var outputChunks = 0
            var syntheticCursorUs: Long? = null
            val assembled = ArrayList<ShortArray>()
            var assembledSamples = 0
            var inputDone = false
            var outputDone = false
            var lastActivityMs = System.currentTimeMillis()
            val bufferInfo = MediaCodec.BufferInfo()
            while (!outputDone) {
                if (isCancelled()) throw CancelledSignal()
                if (System.currentTimeMillis() - lastActivityMs > 15_000) {
                    fail(
                        VideoErrorKind.AUDIO_GAGAL,
                        reason = "${stage}_decode_stall terumpan=$fed",
                    )
                }
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        lastActivityMs = System.currentTimeMillis()
                        val buffer = decoder.getInputBuffer(inputIndex)
                        // Maju ke sample berikutnya yang harus diumpan;
                        // EOS hanya dari sampleTrackIndex/advance().
                        var readyToFeed = false
                        var feedPtsUs = 0L
                        while (extractor.sampleTrackIndex >= 0) {
                            val nextIndex = sampleIndex + 1
                            if (nextIndex > lastFeedIndex) break
                            val rawPtsUs = extractor.sampleTime
                            val effectivePtsUs = rawPtsUs - audio.shiftUs
                            if (nextIndex < firstFeedIndex) {
                                sampleIndex = nextIndex
                                if (!extractor.advance()) break
                                continue
                            }
                            sampleIndex = nextIndex
                            if (firstFedEffectiveUs == null) {
                                firstFedEffectiveUs = effectivePtsUs
                            }
                            feedPtsUs = if (synthetic) {
                                syntheticAudioPtsUs(
                                    nextIndex - audio.preScan.firstIncludedIndex,
                                    audio.frameDurationUs,
                                    startUs,
                                ) + feedOffsetUs
                            } else {
                                effectivePtsUs + feedOffsetUs
                            }
                            readyToFeed = true
                            break
                        }
                        if (buffer == null || !readyToFeed) {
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
                                    inputIndex, 0, size, feedPtsUs, 0,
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
                        if (bufferInfo.size > 0 && outputRate > 0) {
                            val buffer = decoder.getOutputBuffer(outputIndex)
                            if (buffer != null) {
                                val mono = outputBufferToMono(
                                    buffer, bufferInfo, outputChannels, pcmEncoding,
                                )
                                if (mono.isNotEmpty()) {
                                    outputChunks++
                                    val chunkStartUs = if (synthetic) {
                                        val cursor = syntheticCursorUs
                                            ?: (firstFedEffectiveUs ?: startUs)
                                        syntheticCursorUs = cursor +
                                            mono.size.toLong() * 1_000_000 /
                                            outputRate
                                        cursor
                                    } else {
                                        bufferInfo.presentationTimeUs - feedOffsetUs
                                    }
                                    val assembledUntilUs =
                                        assembledSamples.toLong() * 1_000_000 /
                                            targetRate
                                    val segment = pcmSegmentOverlap(
                                        chunkStartUs, mono.size, outputRate,
                                        startUs, endUs, assembledUntilUs,
                                    )
                                    if (segment.padUs > 0 &&
                                        assembledSamples < maxTargetSamples
                                    ) {
                                        val padSamples = minOf(
                                            (segment.padUs * targetRate /
                                                1_000_000).toInt(),
                                            maxTargetSamples - assembledSamples,
                                        )
                                        if (padSamples > 0) {
                                            assembled.add(ShortArray(padSamples))
                                            assembledSamples += padSamples
                                        }
                                    }
                                    if (segment.takeFrames > 0 &&
                                        assembledSamples < maxTargetSamples
                                    ) {
                                        val piece = mono.copyOfRange(
                                            segment.skipFrames,
                                            segment.skipFrames + segment.takeFrames,
                                        )
                                        var resampled = resampleMono(
                                            piece, outputRate, targetRate,
                                        )
                                        val room = maxTargetSamples - assembledSamples
                                        if (resampled.size > room) {
                                            resampled = resampled.copyOf(room)
                                        }
                                        if (resampled.isNotEmpty()) {
                                            assembled.add(resampled)
                                            assembledSamples += resampled.size
                                            onProgress(
                                                (assembledSamples.toLong() * 1000 /
                                                    targetRate).toInt(),
                                                trim.durationMs.toInt(),
                                            )
                                        }
                                    }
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
                        val ch = formatInt(
                            outFormat, MediaFormat.KEY_CHANNEL_COUNT, 0,
                        )
                        val enc = formatInt(
                            outFormat, MediaFormat.KEY_PCM_ENCODING, 0,
                        )
                        if (sr > 0) outputRate = sr
                        if (ch > 0) outputChannels = ch
                        if (enc > 0) pcmEncoding = enc
                        DebugLog.log(
                            context, "video",
                            "audio tahap=$stage format_keluaran " +
                                "sr=$outputRate kanal=$outputChannels " +
                                "srCore=${info.audioSampleRate} " +
                                "kanalCore=${info.audioChannels}",
                        )
                    }
                }
            }
            if (assembledSamples == 0) {
                fail(
                    VideoErrorKind.AUDIO_GAGAL,
                    reason = "${stage}_no_pcm terumpan=$fed " +
                        "chunkKeluaran=$outputChunks srKeluaran=$outputRate " +
                        "prescanMasuk=${audio.preScan.includedCount} " +
                        "firstRawPtsUs=${audio.firstRawPtsUs} " +
                        "shiftUs=${audio.shiftUs}",
                )
            }
            val samples = ShortArray(assembledSamples)
            var offset = 0
            for (chunk in assembled) {
                chunk.copyInto(samples, offset)
                offset += chunk.size
            }
            DebugLog.log(
                context, "video",
                "audio tahap=$stage selesai terumpan=$fed " +
                    "chunkKeluaran=$outputChunks srKeluaran=$outputRate " +
                    "kanalKeluaran=$outputChannels sampel=$assembledSamples",
            )
            return samples
        } finally {
            releaseCodec(codec)
            extractor.release()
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
