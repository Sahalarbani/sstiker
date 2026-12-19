package com.arbdevai.sstiker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlin.math.sqrt

/**
 * Sesi satu video (v1.4.0 Bagian 3): dipertahankan di AppRoot,
 * bukan di layar VideoPrep, supaya sesudah satu stiker tersimpan
 * user bisa langsung membuat stiker berikutnya dari video yang
 * sama tanpa memilih file lagi. Jendela potong, fps, saklar suara,
 * zoom, strip thumbnail, gelombang suara, dan penanda potongan
 * yang sudah jadi semuanya hidup di sini selama sesi berjalan.
 */
class VideoSession(
    val uri: Uri,
    var packId: String,
    var createNewPack: Boolean,
) {
    var info by mutableStateOf<VideoInfo?>(null)
    var window by mutableStateOf(TrimWindow(0, TRIM_MAX_MS))
    var initialized by mutableStateOf(false)
    var fpsIndex by mutableIntStateOf(
        VIDEO_FPS_CHOICES.indexOf(12).coerceAtLeast(0),
    )
    var useSound by mutableStateOf(true)

    /** 0 = seluruh video, 1 = 60 detik, 2 = 30 detik. */
    var zoomIndex by mutableIntStateOf(0)

    /** Potongan yang sudah jadi stiker tersimpan di sesi ini. */
    val completed = mutableStateListOf<TrimRange>()

    /** Rentang yang sedang di editor; ditandai selesai hanya
     * sesudah simpan terbukti sukses di AppRoot. */
    var pendingRange: TrimRange? = null

    var thumbnails by mutableStateOf<List<Bitmap?>>(emptyList())
    var waveform by mutableStateOf<List<Float>>(emptyList())
    var stripTried by mutableStateOf(false)

    /**
     * Tandai rentang pending sebagai selesai dan majukan jendela
     * ke potongan berikutnya. True bila masih ada potongan
     * berikutnya yang layak; false bila video sudah habis.
     */
    fun markPendingCompleted(): Boolean {
        val range = pendingRange ?: return false
        pendingRange = null
        if (completed.none { it.startMs == range.startMs && it.durationMs == range.durationMs }) {
            completed.add(range)
        }
        val videoMs = info?.durationMs ?: return false
        val next = nextTrimWindow(
            TrimWindow(range.startMs, range.durationMs), videoMs,
        ) ?: return false
        window = next
        return true
    }
}

const val STRIP_THUMB_COUNT = 12
const val STRIP_WAVE_BUCKETS = 120

/**
 * Ambil strip thumbnail + gelombang suara ringan di background
 * (blocking, panggil dari Dispatchers.IO). Thumbnail: 12 frame
 * sampel kecil (lebar maks 96px) lewat MediaMetadataRetriever,
 * satu per satu, bitmap asli langsung diperkecil + di-recycle.
 * Gelombang: perkiraan aktivitas suara dari ukuran sample audio
 * terkompresi per bucket (tanpa decode PCM penuh) supaya video
 * menit panjang tetap ringan di Helio G35; bentuknya mengikuti
 * ramai/sepi suara, bukan amplitudo persis. Hasil di-cache di
 * sesi, jadi kembali untuk stiker berikutnya tidak decode ulang.
 * Gagal sebagian tidak fatal: slot kosong digambar polos.
 */
fun loadVideoStrip(
    context: Context,
    uri: Uri,
    info: VideoInfo,
): Pair<List<Bitmap?>, List<Float>> {
    val thumbs = loadThumbnails(context, uri, info)
    val wave = if (info.hasAudio) loadWaveform(context, uri, info) else emptyList()
    return thumbs to wave
}

private fun loadThumbnails(
    context: Context,
    uri: Uri,
    info: VideoInfo,
): List<Bitmap?> {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        val rotation = ((info.rotationDegrees % 360) + 360) % 360
        List(STRIP_THUMB_COUNT) { i ->
            try {
                val centerMs = info.durationMs * (2 * i + 1) / (2 * STRIP_THUMB_COUNT)
                val frame = retriever.getFrameAtTime(
                    centerMs * 1000,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                ) ?: return@List null
                val oriented = if (rotation == 0) {
                    frame
                } else {
                    val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
                    val rotated = Bitmap.createBitmap(
                        frame, 0, 0, frame.width, frame.height, matrix, true,
                    )
                    if (rotated !== frame) frame.recycle()
                    rotated
                }
                val targetW = 96
                val targetH = (oriented.height * targetW / oriented.width.coerceAtLeast(1))
                    .coerceIn(24, 96)
                val scaled = Bitmap.createScaledBitmap(oriented, targetW, targetH, true)
                if (scaled !== oriented) oriented.recycle()
                scaled
            } catch (e: Exception) {
                null
            }
        }
    } catch (e: Exception) {
        DebugLog.log(
            context, "video",
            "strip thumbnail gagal exception=${e.javaClass.simpleName}",
        )
        emptyList()
    } finally {
        try {
            retriever.release()
        } catch (e: Exception) {
            // Sudah dilepas.
        }
    }
}

private fun loadWaveform(
    context: Context,
    uri: Uri,
    info: VideoInfo,
): List<Float> {
    val extractor = MediaExtractor()
    return try {
        extractor.setDataSource(context, uri, null)
        var audioTrack = -1
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i)
                .getString(android.media.MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                audioTrack = i
                break
            }
        }
        if (audioTrack < 0 || info.durationMs <= 0) return emptyList()
        extractor.selectTrack(audioTrack)
        val peaks = FloatArray(STRIP_WAVE_BUCKETS)
        var scanned = 0
        // Batas keras iterasi: video sangat panjang tidak boleh
        // membuat strip menggantung; bucket yang belum terisi
        // tetap 0 dan digambar sebagai garis tipis.
        while (extractor.sampleTrackIndex >= 0 && scanned < 300_000) {
            val timeUs = extractor.sampleTime
            val size = extractor.sampleSize
            if (timeUs >= 0 && size > 0) {
                val bucket = (timeUs / 1000 * STRIP_WAVE_BUCKETS / info.durationMs)
                    .toInt().coerceIn(0, STRIP_WAVE_BUCKETS - 1)
                if (size.toFloat() > peaks[bucket]) peaks[bucket] = size.toFloat()
            }
            scanned++
            if (!extractor.advance()) break
        }
        val max = peaks.maxOrNull() ?: 0f
        if (max <= 0f) return emptyList()
        // Akar kuadrat: beda ramai/sepi terlihat tanpa bucket
        // terbesar menenggelamkan sisanya.
        peaks.map { sqrt(it / max) }
    } catch (e: Exception) {
        DebugLog.log(
            context, "video",
            "strip gelombang gagal exception=${e.javaClass.simpleName}",
        )
        emptyList()
    } finally {
        extractor.release()
    }
}

/**
 * Garis waktu trim: strip thumbnail di atas, gelombang suara di
 * bawah, jendela potong maks 10 detik yang badannya bisa digeser
 * dan kedua ujungnya ditarik, playhead di dalam jendela, potongan
 * yang sudah jadi ditandai hijau. Gestur horizontal dikunci area
 * ini (detectHorizontalDragGestures + consume) supaya tidak
 * rebutan dengan scroll vertikal halaman; geser vertikal tetap
 * menggulung halaman.
 */
@Composable
fun VideoTimeline(
    window: TrimWindow,
    videoDurationMs: Long,
    range: VisibleRange,
    completed: List<TrimRange>,
    thumbnails: List<Bitmap?>,
    waveform: List<Float>,
    playheadMs: Long,
    enabled: Boolean,
    onWindowChange: (TrimWindow) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentWindow by rememberUpdatedState(window)
    val currentRange by rememberUpdatedState(range)
    val currentOnChange by rememberUpdatedState(onWindowChange)
    val currentEnabled by rememberUpdatedState(enabled)

    BoxWithConstraints(
        modifier.fillMaxWidth().height(Tok.Space32 * 3)
            .clip(RoundedCornerShape(Tok.RadiusS))
            .background(Tok.Surface2)
            .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.RadiusS))
            .pointerInput(videoDurationMs) {
                var mode = TrimDragMode.BODY
                var origin = currentWindow
                var anchorMs = 0L
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        if (!currentEnabled) return@detectHorizontalDragGestures
                        origin = currentWindow
                        anchorMs = timelineMsForX(
                            offset.x, currentRange, size.width.toFloat(),
                        )
                        mode = trimDragModeAt(
                            offset.x, origin, currentRange,
                            size.width.toFloat(), handlePx = 28.dp.toPx(),
                        )
                        // Sentuhan di luar jendela: jendela langsung
                        // melompat ke sentuhan, tidak menunggu seret.
                        currentOnChange(
                            applyTrimDrag(
                                mode, origin, anchorMs, anchorMs,
                                videoDurationMs,
                            ),
                        )
                    },
                    onHorizontalDrag = { change, _ ->
                        if (!currentEnabled) return@detectHorizontalDragGestures
                        change.consume()
                        val currentMs = timelineMsForX(
                            change.position.x, currentRange,
                            size.width.toFloat(),
                        )
                        currentOnChange(
                            applyTrimDrag(
                                mode, origin, anchorMs, currentMs,
                                videoDurationMs,
                            ),
                        )
                    },
                )
            },
    ) {
        val widthDp = maxWidth
        // Strip thumbnail seluruh video, digeser/diskala mengikuti
        // rentang zoom yang terlihat.
        if (thumbnails.isNotEmpty() && videoDurationMs > 0) {
            val stripWidth = widthDp * (videoDurationMs.toFloat() / range.spanMs)
            val stripOffset = widthDp * (-range.startMs.toFloat() / range.spanMs)
            Row(
                Modifier.requiredWidth(stripWidth).fillMaxHeight()
                    .offset(x = stripOffset),
            ) {
                thumbnails.forEach { bmp ->
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val waveTop = h * 0.62f
            val waveHeight = h - waveTop
            // Latar gelombang.
            drawRect(
                color = Color.Black.copy(alpha = 0.45f),
                topLeft = Offset(0f, waveTop),
                size = Size(w, waveHeight),
            )
            // Batang gelombang suara.
            if (waveform.isNotEmpty() && videoDurationMs > 0) {
                val bucketMs = videoDurationMs.toFloat() / waveform.size
                waveform.forEachIndexed { i, level ->
                    val centerMs = ((i + 0.5f) * bucketMs).toLong()
                    if (centerMs < range.startMs || centerMs > range.endMs) {
                        return@forEachIndexed
                    }
                    val x = timelineXForMs(centerMs, range, w)
                    val barH = (level.coerceIn(0.04f, 1f) * waveHeight * 0.86f)
                    val inside = centerMs in window.startMs until window.endMs
                    drawLine(
                        color = if (inside) Tok.Accent else Tok.Muted,
                        start = Offset(x, waveTop + (waveHeight - barH) / 2),
                        end = Offset(x, waveTop + (waveHeight + barH) / 2),
                        strokeWidth = 2.dp.toPx(),
                    )
                }
            }
            // Potongan yang sudah jadi: hijau tembus pandang.
            completed.forEach { done ->
                val x1 = timelineXForMs(done.startMs, range, w)
                val x2 = timelineXForMs(done.endMs, range, w)
                if (x2 > 0f && x1 < w) {
                    drawRect(
                        color = Tok.Accent.copy(alpha = 0.38f),
                        topLeft = Offset(x1.coerceAtLeast(0f), 0f),
                        size = Size(
                            (x2 - x1).coerceAtLeast(2.dp.toPx()), h * 0.62f,
                        ),
                    )
                }
            }
            val startX = timelineXForMs(window.startMs, range, w)
            val endX = timelineXForMs(window.endMs, range, w)
            // Redupkan area di luar jendela.
            drawRect(
                color = Color.Black.copy(alpha = 0.55f),
                topLeft = Offset(0f, 0f),
                size = Size(startX.coerceAtLeast(0f), h),
            )
            drawRect(
                color = Color.Black.copy(alpha = 0.55f),
                topLeft = Offset(endX, 0f),
                size = Size((w - endX).coerceAtLeast(0f), h),
            )
            // Bingkai jendela.
            drawRect(
                color = Tok.Accent,
                topLeft = Offset(startX, 1.dp.toPx()),
                size = Size(
                    (endX - startX).coerceAtLeast(2.dp.toPx()),
                    h - 2.dp.toPx(),
                ),
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = 2.dp.toPx(),
                ),
            )
            // Pegangan ujung kiri/kanan dengan garis grip.
            listOf(startX, endX).forEach { edgeX ->
                val handleW = 14.dp.toPx()
                val left = (edgeX - handleW / 2).coerceIn(0f, w - handleW)
                drawRoundRect(
                    color = Tok.Accent,
                    topLeft = Offset(left, h * 0.22f),
                    size = Size(handleW, h * 0.56f),
                    cornerRadius = CornerRadius(handleW / 2, handleW / 2),
                )
                listOf(-3.dp.toPx(), 0f, 3.dp.toPx()).forEach { dx ->
                    drawLine(
                        color = Tok.OnAccent,
                        start = Offset(left + handleW / 2 + dx, h * 0.38f),
                        end = Offset(left + handleW / 2 + dx, h * 0.62f),
                        strokeWidth = 1.5.dp.toPx(),
                    )
                }
            }
            // Playhead di dalam jendela.
            if (playheadMs in range.startMs..range.endMs) {
                val x = timelineXForMs(playheadMs, range, w)
                drawLine(
                    color = Tok.Text,
                    start = Offset(x, 0f),
                    end = Offset(x, h),
                    strokeWidth = 2.dp.toPx(),
                )
                drawCircle(
                    color = Tok.Text,
                    radius = 4.dp.toPx(),
                    center = Offset(x, 6.dp.toPx()),
                )
            }
        }
    }
}
