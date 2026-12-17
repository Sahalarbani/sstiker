package com.arbdevai.sstiker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.net.Uri
import java.io.File

/** Frame animasi terdecode, siap editor. Bitmap maks sisi 512. */
class AnimSource(
    val frames: List<Bitmap>,
    val durationsMs: List<Int>,
    val format: String,
) {
    val totalMs: Int get() = durationsMs.sum()
    val width: Int get() = frames.firstOrNull()?.width ?: 0
    val height: Int get() = frames.firstOrNull()?.height ?: 0
}

sealed interface ImportResult {
    data class Static(val bitmap: Bitmap) : ImportResult
    data class Animated(val source: AnimSource) : ImportResult
    data class Failure(val kind: DecodeErrorKind, val mime: String?) : ImportResult {
        val message: String get() = decodeErrorMessage(kind, mime)
    }
}

object AnimEngine {

    private const val MAX_FRAMES = 100
    private const val MAX_TOTAL_PIXELS = 48_000_000L

    /**
     * Import gambar/GIF/WebP dari picker. Animasi terdeteksi dari bytes
     * (header GIF + frame>1, chunk ANIM/ANMF WebP), bukan ekstensi/mime.
     * Sebelumnya (<=v1.0.1) GIF/WebP animasi hanya diambil frame pertama.
     */
    fun decodeImport(context: Context, uri: Uri): ImportResult {
        val mime = ImageOps.mimeOf(context, uri)
        val bytes: ByteArray = try {
            ImageOps.readUriBytes(context, uri)
        } catch (e: ImageOps.TooLargeException) {
            DebugLog.log(context, "import", "gagal mime=$mime sebab=terlalu_besar")
            return ImportResult.Failure(DecodeErrorKind.TERLALU_BESAR, mime)
        } catch (e: Exception) {
            val kind = classifyDecodeException(e.javaClass.name)
            DebugLog.log(
                context, "import",
                "gagal baca mime=$mime exception=${e.javaClass.simpleName} sebab=$kind",
            )
            return ImportResult.Failure(kind, mime)
        } catch (e: OutOfMemoryError) {
            return ImportResult.Failure(DecodeErrorKind.MEMORI_PENUH, mime)
        }
        return decodeImportBytes(context, bytes, mime)
    }

    fun decodeImportBytes(context: Context, bytes: ByteArray, mime: String?): ImportResult {
        if (bytes.isEmpty()) {
            return ImportResult.Failure(DecodeErrorKind.FILE_RUSAK, mime)
        }
        // GIF animasi
        if (GifDecoder.isGif(bytes)) {
            val gif = try {
                GifDecoder.decode(bytes, maxFrames = 400)
            } catch (e: OutOfMemoryError) {
                null
            }
            if (gif != null && gif.frames.size > 1) {
                val source = gifToSource(gif)
                DebugLog.log(
                    context, "import",
                    "ok mime=$mime ukuran=${bytes.size} animated=true format=gif " +
                        "frames=${gif.frames.size} tersimpan=${source.frames.size} " +
                        "durasiMs=${source.totalMs} bounds=${gif.width}x${gif.height}",
                )
                return ImportResult.Animated(source)
            }
            if (gif != null && gif.frames.size == 1) {
                DebugLog.log(
                    context, "import",
                    "ok mime=$mime ukuran=${bytes.size} animated=false format=gif frames=1",
                )
                return ImportResult.Static(frameBitmap(gif.frames[0].pixels, gif.width, gif.height))
            }
            // GIF rusak: jatuh ke decoder statis untuk pesan sebab yang tepat.
        }
        // WebP animasi
        val webpInfo = WebPAnim.parseInfo(bytes)
        if (webpInfo != null && webpInfo.frameCount > 1) {
            val source = try {
                webpToSource(bytes, webpInfo)
            } catch (e: OutOfMemoryError) {
                null
            }
            if (source != null && source.frames.size > 1) {
                DebugLog.log(
                    context, "import",
                    "ok mime=$mime ukuran=${bytes.size} animated=true format=webp " +
                        "frames=${webpInfo.frameCount} tersimpan=${source.frames.size} " +
                        "durasiMs=${source.totalMs} bounds=${webpInfo.width}x${webpInfo.height}",
                )
                return ImportResult.Animated(source)
            }
            DebugLog.log(
                context, "import",
                "webp animasi gagal decode frame mime=$mime ukuran=${bytes.size} " +
                    "frames=${webpInfo.frameCount}",
            )
            return ImportResult.Failure(DecodeErrorKind.FILE_RUSAK, mime)
        }
        // Statis
        return when (val r = ImageOps.decodeBytesResult(context, bytes, mime)) {
            is DecodeResult.Success -> {
                DebugLog.log(
                    context, "import",
                    "animated=false mime=$mime ukuran=${bytes.size}",
                )
                ImportResult.Static(r.bitmap)
            }
            is DecodeResult.Failure -> ImportResult.Failure(r.kind, r.mime)
        }
    }

    /** Decode file stiker animasi tersimpan (WebP animasi) untuk edit ulang. */
    fun decodeAnimatedFile(file: File): AnimSource? {
        if (!file.exists() || file.length() == 0L) return null
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            return null
        }
        if (GifDecoder.isGif(bytes)) {
            val gif = GifDecoder.decode(bytes, maxFrames = 400) ?: return null
            if (gif.frames.size > 1) return gifToSource(gif)
            return null
        }
        val info = WebPAnim.parseInfo(bytes) ?: return null
        if (info.frameCount <= 1) return null
        return try {
            webpToSource(bytes, info)
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    private fun frameBitmap(pixels: IntArray, width: Int, height: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        return downscale(bmp, WaSpec.STICKER_PX)
    }

    private fun gifToSource(gif: GifImage): AnimSource {
        val stride = decodeStride(gif.frames.size, MAX_FRAMES)
        val frames = mutableListOf<Bitmap>()
        var i = 0
        while (i < gif.frames.size) {
            frames.add(frameBitmap(gif.frames[i].pixels, gif.width, gif.height))
            i += stride
        }
        val durations = sampledDurations(gif.frames.map { it.delayMs }, stride)
        return AnimSource(frames, durations, "gif")
    }

    /**
     * Compositing frame WebP animasi: tiap ANMF didecode sebagai WebP statis
     * (chunk ALPH+VP8/VP8L dibungkus ulang), digambar ke canvas mengikuti
     * rect + blending; disposal frame sebelumnya diterapkan sebelum frame
     * berikutnya. Snapshot hanya untuk frame yang disimpan (stride memori).
     */
    private fun webpToSource(bytes: ByteArray, info: WebPAnimInfo): AnimSource? {
        val chunks = WebPAnim.parseFrames(bytes) ?: return null
        if (chunks.isEmpty()) return null
        val canvasW = info.width.coerceAtLeast(1)
        val canvasH = info.height.coerceAtLeast(1)
        if (canvasW.toLong() * canvasH > MAX_TOTAL_PIXELS) return null
        val stride = decodeStride(chunks.size, MAX_FRAMES)
        val canvas = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)
        val draw = Canvas(canvas)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val clearPaint = Paint().apply {
            xfermode = android.graphics.PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        val frames = mutableListOf<Bitmap>()
        var prevDispose: Rect? = null
        for ((index, chunk) in chunks.withIndex()) {
            prevDispose?.let { draw.drawRect(it, clearPaint) }
            prevDispose = null
            val frameBmp = BitmapFactory.decodeByteArray(
                chunk.staticWebp, 0, chunk.staticWebp.size,
                BitmapFactory.Options().apply {
                    inMutable = true
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                },
            ) ?: return null
            val dest = Rect(
                chunk.x, chunk.y,
                chunk.x + chunk.width, chunk.y + chunk.height,
            )
            if (!chunk.blend) draw.drawRect(dest, clearPaint)
            draw.drawBitmap(frameBmp, null, dest, paint)
            if (chunk.disposeToBackground) prevDispose = dest
            if (index % stride == 0) {
                frames.add(downscale(canvas.copy(Bitmap.Config.ARGB_8888, true), WaSpec.STICKER_PX))
            }
        }
        if (frames.size < 2) return null
        val durations = sampledDurations(chunks.map { it.durationMs }, stride)
        return AnimSource(frames, durations, "webp")
    }

    private fun downscale(bitmap: Bitmap, maxSide: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxSide) return bitmap
        val scale = maxSide.toFloat() / longest
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    }

    data class AnimExportResult(
        val bytes: ByteArray,
        val quality: Int,
        val stride: Int,
        val frameCount: Int,
        val durationMs: Int,
    )

    /**
     * Encode frame 512x512 jadi animated WebP <=499.000 byte (target aman,
     * batas WA 500.000): loop kualitas lalu
     * frame-skip (durasi frame terlewat digabung). Hasil diverifikasi parse
     * ulang (canvas, frame, durasi <=10dtk). Null = gagal jujur.
     */
    fun encodeAnimated(
        frames512: List<Bitmap>,
        durationsMs: List<Int>,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): AnimExportResult? {
        if (frames512.size < 2 || frames512.size != durationsMs.size) return null
        val plan = frames512.indices.map { FramePlan(it, durationsMs[it]) }
        val attempts = encodeAttempts(frames512.size)
        for ((attemptIndex, attempt) in attempts.withIndex()) {
            onProgress(attemptIndex + 1, attempts.size)
            val selected = applyStride(plan, attempt.stride)
            val staticFrames = ArrayList<ByteArray>(selected.size)
            var failed = false
            for (p in selected) {
                val encoded = ImageOps.encodeStaticWebpBytes(frames512[p.index], attempt.quality)
                if (encoded == null) {
                    failed = true
                    break
                }
                staticFrames.add(encoded)
            }
            if (failed) continue
            val muxed = WebPAnim.mux(
                WaSpec.STICKER_PX, WaSpec.STICKER_PX,
                staticFrames, selected.map { it.durationMs }, loopCount = 0,
            ) ?: continue
            if (!fitsAnimLimit(muxed.size)) continue
            val info = WebPAnim.parseInfo(muxed) ?: continue
            if (info.width != WaSpec.STICKER_PX || info.height != WaSpec.STICKER_PX) continue
            if (info.frameCount != selected.size) continue
            if (info.totalDurationMs > WaSpec.ANIM_MAX_MS) continue
            if (info.durationsMs.any { it < WaSpec.ANIM_MIN_FRAME_MS }) continue
            return AnimExportResult(
                bytes = muxed,
                quality = attempt.quality,
                stride = attempt.stride,
                frameCount = info.frameCount,
                durationMs = info.totalDurationMs,
            )
        }
        return null
    }
}
