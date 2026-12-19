package com.arbdevai.sstiker

import android.media.MediaPlayer
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Suara asli video hasil ekstraksi yang belum menempel ke stiker mana pun.
 * File staging di cacheDir/video_audio; baru disalin atomik ke folder paket
 * sebagai sound_<stickerId>.<ext> saat editor Simpan (lihat MainActivity).
 * Batal/gagal sebelum itu tidak meninggalkan stiker setengah jadi.
 */
class PendingVideoSound(val file: File, val info: SoundInfo)

private fun fmtDtk(sec: Float): String = "%.1f".format(sec).replace('.', ',')

/**
 * Layar persiapan video: pratinjau putar/jeda dengan bunyi asli
 * (VideoView bawaan Android, tanpa dependensi baru; rotasi metadata
 * diterapkan manual karena VideoView tidak melakukannya), garis
 * waktu trim v1.4.0 (strip thumbnail + gelombang suara, jendela
 * maks 10 detik digeser badannya/ditarik ujungnya, playhead,
 * tombol geser halus, zoom), pilihan fps, saklar suara asli.
 * Keadaan sesi (jendela, fps, suara, strip, potongan selesai)
 * hidup di [VideoSession] milik AppRoot supaya stiker berikutnya
 * dari video yang sama tidak memilih file lagi. Lanjut
 * mengekstrak frame (+audio rentang yang sama persis supaya
 * sinkron) di background dengan progres + batal yang
 * benar-benar menghentikan mesin.
 */
@Composable
fun VideoPrepScreen(
    session: VideoSession,
    onBack: () -> Unit,
    onReady: (AnimSource, PendingVideoSound?, String?, TrimRange) -> Unit,
    toast: (String) -> Unit,
) {
    val uri = session.uri
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var probeError by remember(uri) { mutableStateOf<String?>(null) }
    val info = session.info
    val startSec = session.window.startMs / 1000f
    val durationSec = session.window.durationMs / 1000f
    var fpsIndex by remember(uri) { mutableIntStateOf(session.fpsIndex) }
    var useSound by remember(uri) { mutableStateOf(session.useSound) }
    var playing by remember(uri) { mutableStateOf(false) }
    var positionMs by remember(uri) { mutableIntStateOf(0) }
    var previewError by remember(uri) { mutableStateOf(false) }
    var videoView by remember(uri) { mutableStateOf<VideoView?>(null) }
    var preparedPlayer by remember(uri) { mutableStateOf<MediaPlayer?>(null) }
    var extracting by remember(uri) { mutableStateOf(false) }
    var stage by remember(uri) { mutableStateOf("") }
    var stageDetail by remember(uri) { mutableStateOf("") }
    var progress by remember(uri) { mutableFloatStateOf(0f) }
    var audioFail by remember(uri) { mutableStateOf<Pair<AnimSource, String>?>(null) }
    val cancelFlag = remember(uri) { AtomicBoolean(false) }

    LaunchedEffect(uri) {
        if (session.info == null) {
            when (val result = withContext(Dispatchers.IO) {
                VideoEngine.probe(context, uri)
            }) {
                is VideoProbeResult.Success -> {
                    session.info = result.info
                    if (!session.initialized) {
                        session.window = normalizeTrimWindow(
                            result.info.durationMs, 0, TRIM_MAX_MS,
                        )
                        session.useSound = result.info.hasAudio
                        useSound = result.info.hasAudio
                        session.initialized = true
                    }
                }
                is VideoProbeResult.Failure -> probeError = result.error.message
            }
        }
        // Strip thumbnail + gelombang: background, sekali per sesi,
        // di-cache di sesi untuk stiker berikutnya.
        val inf0 = session.info
        if (inf0 != null && !session.stripTried) {
            session.stripTried = true
            val (thumbs, wave) = withContext(Dispatchers.IO) {
                loadVideoStrip(context, uri, inf0)
            }
            session.thumbnails = thumbs
            session.waveform = wave
        }
    }
    // Pilihan fps/suara ditulis balik ke sesi tiap berubah.
    LaunchedEffect(fpsIndex) { session.fpsIndex = fpsIndex }
    LaunchedEffect(useSound) { session.useSound = useSound }

    val inf = info
    val videoDurSec = (inf?.durationMs ?: 0L) / 1000f
    val startMs = (startSec * 1000).roundToInt().toLong()
    val durationMs = (durationSec * 1000).roundToInt().toLong()
    val endMs = startMs + durationMs

    // Saklar mati = pratinjau ikut bisu, mencerminkan hasil stikernya.
    LaunchedEffect(useSound, preparedPlayer) {
        try {
            preparedPlayer?.setVolume(if (useSound) 1f else 0f, if (useSound) 1f else 0f)
        } catch (e: Exception) {
            // Player sudah dilepas; pratinjau berikutnya menyiapkan ulang.
        }
    }
    // Jendela digeser: pratinjau + playhead melompat ke awalnya.
    LaunchedEffect(startMs) {
        positionMs = startMs.toInt()
        if (inf != null) videoView?.seekTo(startMs.toInt())
    }
    // Putar hanya di dalam rentang potongan, lalu ulang dari awal rentang.
    LaunchedEffect(playing, startMs, endMs) {
        while (playing) {
            delay(200)
            val vv = videoView ?: continue
            val pos = vv.currentPosition
            positionMs = pos
            if (pos >= endMs - 100 || pos < startMs - 500) {
                vv.seekTo(startMs.toInt())
            }
        }
    }
    DisposableEffect(uri) {
        onDispose {
            try {
                videoView?.stopPlayback()
            } catch (e: Exception) {
                // Sudah berhenti.
            }
        }
    }
    BackHandler {
        if (extracting) cancelFlag.set(true) else onBack()
    }

    // Pindah aplikasi/kunci layar: pratinjau video+suara jeda dan
    // tidak lanjut sendiri (v1.3.9). Ekstraksi sudah menjeda di
    // startExtract().
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        if (playing) {
            playing = false
            try {
                videoView?.pause()
            } catch (e: Exception) {
                // VideoView sudah dilepas.
            }
        }
    }

    fun togglePlay() {
        val vv = videoView ?: return
        if (playing) {
            vv.pause()
            playing = false
        } else {
            val pos = vv.currentPosition
            if (pos < startMs || pos >= endMs) vv.seekTo(startMs.toInt())
            vv.start()
            playing = true
        }
    }

    fun startExtract() {
        val current = info ?: return
        if (extracting) return
        val fps = VIDEO_FPS_CHOICES[fpsIndex]
        val wantSound = useSound && current.hasAudio
        extracting = true
        cancelFlag.set(false)
        playing = false
        videoView?.pause()
        stage = "Menyalin video"
        stageDetail = ""
        progress = 0f
        scope.launch {
            // Salin ke cache lokal dulu: ekstraksi frame+audio dari file
            // lokal konsisten, tidak tergantung provider Uri. File lokal
            // dihapus di finally apa pun hasil ekstraksinya.
            val copyResult = withContext(Dispatchers.IO) {
                VideoEngine.copyToCache(
                    context, uri,
                    onProgress = { copied, total ->
                        stageDetail = if (total != null && total > 0) {
                            "${formatBytes(copied)} dari ${formatBytes(total)}"
                        } else {
                            "${formatBytes(copied)} tersalin"
                        }
                        if (total != null && total > 0) {
                            progress = stageFraction(
                                0f, 0.1f, copied.toInt(), total.toInt(),
                            )
                        }
                    },
                    isCancelled = { cancelFlag.get() },
                )
            }
            val localFile = when (copyResult) {
                is VideoCopyResult.Success -> copyResult.file
                is VideoCopyResult.Cancelled -> {
                    extracting = false
                    toast("Pembuatan stiker video dibatalkan.")
                    return@launch
                }
                is VideoCopyResult.Failure -> {
                    extracting = false
                    toast(copyResult.error.message)
                    return@launch
                }
            }
            try {
                stage = "Mengambil frame video"
                val framesResult = withContext(Dispatchers.IO) {
                    VideoEngine.extractFrames(
                        context, localFile, startMs, durationMs, fps,
                        onProgress = { done, total ->
                            stageDetail = "Frame $done dari $total"
                            progress = if (wantSound) {
                                stageFraction(0.1f, 0.7f, done, total)
                            } else {
                                stageFraction(0.1f, 1f, done, total)
                            }
                        },
                        isCancelled = { cancelFlag.get() },
                    )
                }
                when (framesResult) {
                    is VideoFramesResult.Cancelled -> {
                        extracting = false
                        toast("Pembuatan stiker video dibatalkan.")
                    }
                    is VideoFramesResult.Failure -> {
                        extracting = false
                        toast(framesResult.error.message)
                    }
                    is VideoFramesResult.Success -> {
                        val source = framesResult.source
                        if (!wantSound) {
                            extracting = false
                            onReady(
                                source, null,
                                if (!current.hasAudio) {
                                    "Video ini tidak punya suara, stiker dibuat tanpa suara."
                                } else {
                                    "Stiker dibuat tanpa suara sesuai pilihanmu."
                                },
                                TrimRange(startMs, durationMs),
                            )
                            return@launch
                        }
                        stage = "Mengekstrak suara asli"
                        val stagingBase = File(
                            File(context.cacheDir, "video_audio").apply { mkdirs() },
                            "sound_" + newId(),
                        )
                        // Rentang yang sama persis dengan frame (trim hasil
                        // clamp mesin) supaya gambar dan suara sinkron.
                        val audioResult = withContext(Dispatchers.IO) {
                            VideoEngine.extractAudio(
                                context, localFile,
                                framesResult.trim.startMs, framesResult.trim.durationMs,
                                stagingBase,
                                onProgress = { done, total ->
                                    stageDetail = "Suara ${fmtDtk(done / 1000f)} " +
                                        "dari ${fmtDtk(total / 1000f)} dtk"
                                    progress = stageFraction(0.7f, 1f, done, total)
                                },
                                isCancelled = { cancelFlag.get() },
                            )
                        }
                        extracting = false
                        when (audioResult) {
                            is VideoAudioResult.Success -> onReady(
                                source,
                                PendingVideoSound(audioResult.file, audioResult.info),
                                null,
                                TrimRange(startMs, durationMs),
                            )
                            is VideoAudioResult.NoAudio -> onReady(
                                source, null,
                                "Video ini tidak punya track suara, stiker dibuat tanpa suara.",
                                TrimRange(startMs, durationMs),
                            )
                            is VideoAudioResult.Cancelled ->
                                toast("Pembuatan stiker video dibatalkan.")
                            is VideoAudioResult.Failure ->
                                audioFail = source to audioResult.error.message
                        }
                    }
                }
            } finally {
                localFile.delete()
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().background(Tok.Bg)
            .padding(horizontal = Tok.Margin, vertical = Tok.Space12),
        verticalArrangement = Arrangement.spacedBy(Tok.Gap),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
        ) {
            AppIconButton(
                icon = Icons.Filled.ArrowBack,
                contentDescription = "Kembali",
                onClick = { if (extracting) cancelFlag.set(true) else onBack() },
                tint = Tok.Text,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    "Stiker dari video",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    when {
                        inf != null ->
                            "Video ${fmtDtk(videoDurSec)} dtk · " +
                                "${inf.displayWidth}x${inf.displayHeight} · " +
                                if (inf.hasAudio) "ada suara" else "tanpa suara"
                        probeError != null -> "Video tidak bisa dipakai"
                        else -> "Membaca video..."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Tok.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        when {
            probeError != null -> {
                Column(
                    Modifier.fillMaxWidth().weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        probeError ?: "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Tok.Text,
                    )
                    NeutralButton(
                        text = "Kembali",
                        onClick = onBack,
                        modifier = Modifier.padding(top = Tok.Space16),
                    )
                }
            }
            inf == null -> {
                Column(
                    Modifier.fillMaxWidth().weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(color = Tok.Accent)
                    Text(
                        "Membaca video...",
                        style = MaterialTheme.typography.bodySmall,
                        color = Tok.Muted,
                        modifier = Modifier.padding(top = Tok.Gap),
                    )
                }
            }
            else -> {
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(Tok.Gap),
                ) {
                    // Pratinjau: kotak maks setinggi 8*32dp, video pas di
                    // dalamnya mengikuti aspek tampil (rotasi diterapkan).
                    BoxWithConstraints(
                        Modifier.fillMaxWidth().height(Tok.Space32 * 8)
                            .clip(RoundedCornerShape(Tok.Radius))
                            .background(Tok.Surface)
                            .border(
                                Tok.BorderWidth, Tok.Border,
                                RoundedCornerShape(Tok.Radius),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        val aspect = inf.displayWidth.toFloat() /
                            inf.displayHeight.coerceAtLeast(1)
                        val fitW: androidx.compose.ui.unit.Dp
                        val fitH: androidx.compose.ui.unit.Dp
                        if (maxWidth / maxHeight > aspect) {
                            fitH = maxHeight
                            fitW = maxHeight * aspect
                        } else {
                            fitW = maxWidth
                            fitH = maxWidth / aspect
                        }
                        val rotation = ((inf.rotationDegrees % 360) + 360) % 360
                        val swapped = rotation == 90 || rotation == 270
                        AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    videoView = this
                                    setVideoURI(uri)
                                    setOnPreparedListener { mp ->
                                        preparedPlayer = mp
                                        try {
                                            mp.setVolume(
                                                if (useSound) 1f else 0f,
                                                if (useSound) 1f else 0f,
                                            )
                                        } catch (e: Exception) {
                                            // Volume pratinjau saja.
                                        }
                                        seekTo(startMs.toInt())
                                    }
                                    setOnErrorListener { _, _, _ ->
                                        previewError = true
                                        playing = false
                                        true
                                    }
                                }
                            },
                            modifier = Modifier
                                .size(
                                    width = if (swapped) fitH else fitW,
                                    height = if (swapped) fitW else fitH,
                                )
                                .graphicsLayer { rotationZ = rotation.toFloat() },
                        )
                        if (previewError) {
                            Text(
                                "Pratinjau tidak bisa diputar di perangkat ini, " +
                                    "tapi potongan tetap bisa dibuat.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Tok.Muted,
                                modifier = Modifier.padding(Tok.Space16),
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
                    ) {
                        Box(
                            Modifier.size(Tok.ToolBtn).clip(CircleShape)
                                .background(Tok.Accent)
                                .clickable(enabled = !extracting) { togglePlay() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (playing) Icons.Filled.Pause
                                else Icons.Filled.PlayArrow,
                                contentDescription = if (playing) "Jeda" else "Putar",
                                tint = Tok.OnAccent,
                                modifier = Modifier.size(Tok.Icon),
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Potongan ${fmtDtk(startSec)}-" +
                                    "${fmtDtk(startSec + durationSec)} dtk",
                                style = MaterialTheme.typography.titleSmall,
                                color = Tok.Text,
                                maxLines = 1,
                            )
                            Text(
                                "Posisi ${fmtDtk(positionMs / 1000f)} dari " +
                                    "${fmtDtk(videoDurSec)} dtk" +
                                    if (inf.hasAudio) " · bunyi asli video" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = Tok.Muted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        SmallBadge(if (inf.hasAudio) "Ada suara" else "Tanpa suara")
                    }

                    VideoPanel("Potongan (maks 10 detik)") {
                        // Angka presisi 0,1 detik: mulai-akhir-durasi.
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
                        ) {
                            Text(
                                "${fmtDtk(startSec)} - " +
                                    "${fmtDtk(startSec + durationSec)} dtk",
                                style = MaterialTheme.typography.titleMedium,
                                color = Tok.Text,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
                            SmallBadge("Durasi ${fmtDtk(durationSec)} dtk")
                            if (session.completed.isNotEmpty()) {
                                SmallBadge("${session.completed.size} sudah jadi")
                            }
                        }
                        // Zoom garis waktu untuk video menit panjang:
                        // 10 detik tidak jadi seujung kuku.
                        val zoomSpans = when {
                            inf.durationMs > 60_000 -> listOf(0L, 60_000L, 30_000L)
                            inf.durationMs > 30_000 -> listOf(0L, 30_000L)
                            else -> listOf(0L)
                        }
                        val zoomIndex = session.zoomIndex
                            .coerceIn(0, zoomSpans.lastIndex)
                        if (zoomSpans.size > 1) {
                            SegmentedControl(
                                options = zoomSpans.map {
                                    if (it == 0L) "Semua" else "${it / 1000} dtk"
                                },
                                selectedIndex = zoomIndex,
                                onSelect = {
                                    if (!extracting) session.zoomIndex = it
                                },
                            )
                        }
                        var prevRange by remember(uri) {
                            mutableStateOf<VisibleRange?>(null)
                        }
                        val visibleRange = visibleRangeFor(
                            inf.durationMs, session.window,
                            zoomSpans[zoomIndex], prevRange,
                        )
                        LaunchedEffect(visibleRange) { prevRange = visibleRange }
                        VideoTimeline(
                            window = session.window,
                            videoDurationMs = inf.durationMs,
                            range = visibleRange,
                            completed = session.completed.toList(),
                            thumbnails = session.thumbnails,
                            waveform = session.waveform,
                            playheadMs = positionMs.toLong(),
                            enabled = !extracting,
                            onWindowChange = { session.window = it },
                        )
                        Text(
                            "Geser badan jendela untuk pindah, tarik " +
                                "ujungnya untuk mengubah durasi. Ketuk " +
                                "jauh di garis waktu untuk melompat ke sana." +
                                if (session.completed.isNotEmpty()) {
                                    " Hijau tembus pandang = potongan " +
                                        "yang sudah jadi stiker."
                                } else {
                                    ""
                                } +
                                if (!session.stripTried ||
                                    (session.thumbnails.isEmpty() &&
                                        session.waveform.isEmpty())
                                ) {
                                    " Strip gambar + gelombang suara " +
                                        "sedang dimuat di latar."
                                } else {
                                    ""
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = Tok.Muted,
                        )
                        // Geser halus presisi 0,1 detik.
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
                        ) {
                            listOf(-1000L, -100L, 100L, 1000L).forEach { delta ->
                                NeutralButton(
                                    text = when (delta) {
                                        -1000L -> "-1 dtk"
                                        -100L -> "-0,1"
                                        100L -> "+0,1"
                                        else -> "+1 dtk"
                                    },
                                    height = Tok.ButtonHeightS,
                                    enabled = !extracting,
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        session.window = moveTrimWindow(
                                            session.window, delta,
                                            inf.durationMs,
                                        )
                                    },
                                )
                            }
                        }
                        SectionTitle("Kehalusan gerak")
                        Box(Modifier.alpha(if (extracting) 0.4f else 1f)) {
                            SegmentedControl(
                                options = VIDEO_FPS_CHOICES.map { "$it fps" },
                                selectedIndex = fpsIndex,
                                onSelect = { if (!extracting) fpsIndex = it },
                            )
                        }
                        val trim = clampTrim(inf.durationMs, startMs, durationMs)
                        val fps = VIDEO_FPS_CHOICES[fpsIndex]
                        val estimate = trim?.let {
                            val (w, h) = scaledVideoDimensions(
                                inf.width, inf.height, inf.rotationDegrees,
                            )
                            planVideoFrames(it, fps, w, h).sampleTimesMs.size
                        } ?: 0
                        val desired = ceil(durationSec * fps).toInt()
                        Text(
                            "Perkiraan $estimate frame · durasi " +
                                "${fmtDtk(durationSec)} dtk" +
                                if (desired > estimate) {
                                    " (frame digabung, maks $VIDEO_MAX_FRAMES frame)"
                                } else {
                                    ""
                                } +
                                ". Hasil akhir animated WebP maks ${WaSpec.ANIM_MAX_BYTES} byte; " +
                                "kualitas diturunkan otomatis bila terlalu besar.",
                            style = MaterialTheme.typography.bodySmall,
                            color = Tok.Muted,
                        )
                    }

                    VideoPanel("Suara") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
                        ) {
                            Icon(
                                Icons.Filled.VolumeUp,
                                contentDescription = null,
                                tint = Tok.Muted,
                                modifier = Modifier.size(Tok.Icon),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Pakai suara asli video",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = Tok.Text,
                                )
                                Text(
                                    if (inf.hasAudio) {
                                        "Suara rentang potongan yang sama, diubah ke Opus mono, " +
                                            "maks ${WaSpec.SOUND_MAX_BYTES} byte. " +
                                            "Mati = stiker tanpa suara."
                                    } else {
                                        "Video ini tidak punya track suara, " +
                                            "stiker dibuat tanpa suara."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Tok.Muted,
                                )
                            }
                            Switch(
                                checked = useSound && inf.hasAudio,
                                onCheckedChange = { useSound = it },
                                enabled = inf.hasAudio && !extracting,
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = Tok.OnAccent,
                                    checkedTrackColor = Tok.Accent,
                                    uncheckedThumbColor = Tok.Muted,
                                    uncheckedTrackColor = Tok.Surface2,
                                    uncheckedBorderColor = Tok.Border,
                                ),
                            )
                        }
                    }
                }

                PrimaryButton(
                    text = "Lanjut ke editor",
                    icon = Icons.Filled.Check,
                    onClick = { startExtract() },
                    enabled = !extracting,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    if (extracting) {
        ProcessingOverlay(
            stage = stage,
            detail = stageDetail,
            fraction = progress,
            onCancel = { cancelFlag.set(true) },
        )
    }
    }

    audioFail?.let { (source, message) ->
        AlertDialog(
            onDismissRequest = { audioFail = null },
            shape = RoundedCornerShape(Tok.Radius),
            title = {
                Text(
                    "Suara gagal diambil",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                )
            },
            text = {
                Text(
                    "$message Stiker tetap bisa dibuat tanpa suara, atau batal " +
                        "dan coba rentang/video lain.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Tok.Muted,
                )
            },
            confirmButton = {
                PrimaryButton(
                    text = "Lanjut tanpa suara",
                    height = Tok.ButtonHeightS,
                    onClick = {
                        audioFail = null
                        onReady(
                            source, null,
                            "Suara gagal diambil, stiker dibuat tanpa suara. " +
                                "Suara bisa ditambah lewat menu Suara.",
                            TrimRange(startMs, durationMs),
                        )
                    },
                )
            },
            dismissButton = {
                NeutralButton(
                    text = "Batal",
                    height = Tok.ButtonHeightS,
                    onClick = { audioFail = null },
                )
            },
            containerColor = Tok.Surface,
        )
    }
}

@Composable
private fun VideoPanel(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(Tok.Radius))
            .background(Tok.Surface)
            .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.Radius))
            .padding(Tok.Space16),
        verticalArrangement = Arrangement.spacedBy(Tok.Gap),
    ) {
        SectionTitle(title)
        content()
    }
}
