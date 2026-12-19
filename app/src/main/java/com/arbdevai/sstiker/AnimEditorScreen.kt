package com.arbdevai.sstiker

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.media.MediaPlayer
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val AnimPalette = listOf(
    0xFFFFFFFF, 0xFF000000, 0xFF25D366, 0xFFFFD60A, 0xFFFF9500,
    0xFFFF3B30, 0xFFFF2D92, 0xFF0A84FF, 0xFF8E8E93,
).map { it.toInt() }

private fun fmtSec(sec: Float): String = "%.1f".format(sec).replace('.', ',')

/**
 * Render satu frame animasi 512: fit, mask hapus BG, layer teks.
 * Sengaja ringan supaya preview per frame tidak lag (laporan user
 * v1.1.0); efek berat per frame tidak ditambah di jalur ini.
 */
fun renderAnimFrame(
    src: Bitmap,
    cover: Boolean,
    mask: BooleanArray?,
    texts: List<Layer>,
): Bitmap {
    var out = if (cover) ImageOps.fitToStickerCover(src) else ImageOps.fitToSticker(src)
    if (mask != null && mask.size == WaSpec.STICKER_PX * WaSpec.STICKER_PX) {
        val pixels = IntArray(mask.size)
        out.getPixels(pixels, 0, WaSpec.STICKER_PX, 0, 0, WaSpec.STICKER_PX, WaSpec.STICKER_PX)
        for (i in pixels.indices) if (mask[i]) pixels[i] = 0
        val erased = Bitmap.createBitmap(
            WaSpec.STICKER_PX, WaSpec.STICKER_PX, Bitmap.Config.ARGB_8888,
        )
        erased.setPixels(pixels, 0, WaSpec.STICKER_PX, 0, 0, WaSpec.STICKER_PX, WaSpec.STICKER_PX)
        out = erased
    }
    if (texts.isNotEmpty()) {
        val canvas = AndroidCanvas(out)
        texts.forEach { EditorEngine.drawLayer(canvas, it) }
    }
    return out
}

/**
 * Editor animasi. [soundFile] suara yang menempel (suara asli video hasil
 * ekstraksi, atau suara stiker lama saat edit ulang): pratinjau memutarnya
 * mulai bersamaan dari awal rentang, ulang tiap loop animasi, dan ikut
 * jeda. Sinkronnya sebatas itu (render frame bisa bergeser sedikit di HP
 * lambat), bukan sinkron per sampel. [lockTrimSpeed] untuk hasil video:
 * potongan + kecepatan dikunci dari layar video supaya durasi stiker tetap
 * sama dengan rentang suara aslinya.
 */
@Composable
fun AnimEditorScreen(
    source: AnimSource,
    title: String,
    onBack: () -> Unit,
    onSave: (AnimEngine.AnimExportResult) -> Unit,
    toast: (String) -> Unit = {},
    soundFile: File? = null,
    soundLabel: String? = null,
    lockTrimSpeed: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val totalSec = (source.totalMs / 1000f).coerceAtLeast(0.1f)
    var playing by remember { mutableStateOf(true) }
    // Ingatan jeda lifecycle: ON_PAUSE menjeda audio+animasi,
    // ON_RESUME melanjutkan hanya bila sebelumnya berputar dan
    // tidak sedang export (previewShouldResume).
    var resumeAfterPause by remember { mutableStateOf(false) }
    var planIndex by remember { mutableIntStateOf(0) }
    var trimStart by remember { mutableFloatStateOf(0f) }
    var trimEnd by remember { mutableFloatStateOf(totalSec) }
    var speed by remember { mutableFloatStateOf(1f) }
    var cover by remember { mutableStateOf(false) }
    var wandMode by remember { mutableStateOf(false) }
    var tolerance by remember { mutableFloatStateOf(36f) }
    var mask by remember { mutableStateOf<BooleanArray?>(null) }
    var maskTick by remember { mutableIntStateOf(0) }
    val texts = remember { mutableStateListOf<Layer>() }
    var selectedTextId by remember { mutableStateOf<String?>(null) }
    var newText by remember { mutableStateOf("") }
    var textTick by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var saveStage by remember { mutableStateOf("") }
    var saveDetail by remember { mutableStateOf("") }
    var saveFraction by remember { mutableFloatStateOf(0f) }
    var estimateBytes by remember { mutableStateOf<Long?>(null) }
    var canvasPx by remember { mutableIntStateOf(1) }
    // Preview dirender di Dispatchers.Default; frame sebelumnya tetap
    // tampil selagi render berikutnya jalan, jadi UI tidak macet dan
    // tidak ada cache bitmap besar (aman RAM Helio G35 4GB).
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var soundPlayer by remember(soundFile) { mutableStateOf<MediaPlayer?>(null) }
    var soundReady by remember(soundFile) { mutableStateOf(false) }
    var soundError by remember(soundFile) { mutableStateOf(false) }

    // Lapisan kembali (v1.3.8): mode tongkat/pilihan teks ditutup
    // dulu, baru layar mundur ke detail paket.
    BackHandler {
        when {
            wandMode -> wandMode = false
            selectedTextId != null -> selectedTextId = null
            saving -> toast("Sedang menyimpan, tunggu sebentar.")
            else -> onBack()
        }
    }

    // Pindah aplikasi/kunci layar: audio pratinjau + animasi jeda
    // (v1.3.9). Lanjut lagi hanya bila tadi memang berputar.
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        if (playing) {
            resumeAfterPause = true
            playing = false
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (previewShouldResume(resumeAfterPause, saving)) {
            playing = true
        }
        resumeAfterPause = false
    }

    val plan = remember(source, trimStart, trimEnd, speed) {
        planFrames(
            source.durationsMs,
            (trimStart * 1000).toInt(),
            (trimEnd * 1000).toInt(),
            speed,
        )
    }
    val safeIndex = planIndex.coerceIn(0, (plan.size - 1).coerceAtLeast(0))
    val currentFrame = plan.getOrNull(safeIndex)?.index ?: 0
    val resultSec = plan.sumOf { it.durationMs } / 1000f

    LaunchedEffect(playing, plan) {
        if (!playing || plan.isEmpty()) return@LaunchedEffect
        while (true) {
            val dur = plan[planIndex.coerceIn(0, plan.lastIndex)].durationMs
            delay(dur.toLong().coerceAtLeast(16L))
            planIndex = (planIndex + 1) % plan.size
        }
    }
    DisposableEffect(soundFile) {
        val file = soundFile
        var mp: MediaPlayer? = null
        if (file != null && file.exists()) {
            try {
                mp = MediaPlayer().apply {
                    setDataSource(file.absolutePath)
                    setOnPreparedListener { soundReady = true }
                    setOnErrorListener { _, _, _ -> soundError = true; true }
                    prepareAsync()
                }
                soundPlayer = mp
            } catch (e: Exception) {
                soundError = true
            }
        }
        onDispose {
            try {
                mp?.release()
            } catch (e: Exception) {
                // Sudah dilepas.
            }
        }
    }
    // Audio pratinjau: mulai dari awal rentang saat putar/loop ulang,
    // ikut berhenti saat jeda. Frame dirender async, jadi ini sinkron
    // sebisa mungkin dari awal rentang, bukan per sampel.
    LaunchedEffect(playing, soundReady) {
        val mp = soundPlayer ?: return@LaunchedEffect
        if (!soundReady || soundError) return@LaunchedEffect
        try {
            if (playing) {
                if (planIndex == 0) mp.seekTo(0)
                mp.start()
            } else if (mp.isPlaying) {
                mp.pause()
            }
        } catch (e: Exception) {
            soundError = true
        }
    }
    LaunchedEffect(planIndex) {
        val mp = soundPlayer ?: return@LaunchedEffect
        if (playing && soundReady && !soundError && planIndex == 0) {
            try {
                mp.seekTo(0)
                mp.start()
            } catch (e: Exception) {
                soundError = true
            }
        }
    }
    LaunchedEffect(currentFrame, cover, maskTick, textTick) {
        val frame = source.frames.getOrNull(currentFrame) ?: return@LaunchedEffect
        val rendered = withContext(Dispatchers.Default) {
            renderAnimFrame(frame, cover, mask, texts)
        }
        preview = rendered
    }
    LaunchedEffect(plan, cover, maskTick, textTick) {
        if (planIndex >= plan.size) planIndex = 0
        estimateBytes = withContext(Dispatchers.IO) {
            val first = renderAnimFrame(
                source.frames[plan.firstOrNull()?.index ?: 0],
                cover, mask, texts,
            )
            val one = ImageOps.encodeStaticWebpBytes(first, 50)?.size ?: return@withContext null
            (one.toLong() * plan.size).coerceAtMost(10L * 1024 * 1024)
        }
    }

    val selectedText = texts.firstOrNull { it.id == selectedTextId }

    fun save() {
        if (saving) {
            DebugLog.log(context, "simpan", "animasi dobel diabaikan")
            return
        }
        // Audio pratinjau berhenti SEBELUM overlay export tampil
        // (v1.3.9) dan tidak lanjut otomatis sesudah gagal: user
        // tekan play lagi bila mau.
        playing = false
        resumeAfterPause = false
        saving = true
        saveStage = "Menyiapkan frame"
        saveDetail = "Frame 0 dari ${plan.size} · target maks " +
            "${WaSpec.ANIM_MAX_BYTES} byte"
        saveFraction = 0f
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val rendered = plan.mapIndexed { i, p ->
                    saveDetail = "Frame ${i + 1} dari ${plan.size} · target " +
                        "maks ${WaSpec.ANIM_MAX_BYTES} byte"
                    saveFraction = renderSaveFraction(i, plan.size)
                    renderAnimFrame(source.frames[p.index], cover, mask, texts)
                }
                saveFraction = renderSaveFraction(plan.size, plan.size)
                AnimEngine.encodeAnimated(
                    rendered, plan.map { it.durationMs },
                ) { attempt, total ->
                    saveStage = "Mengencode stiker animasi"
                    saveDetail = "Percobaan $attempt dari $total · target " +
                        "maks ${WaSpec.ANIM_MAX_BYTES} byte"
                    saveFraction = encodeSaveFraction(attempt, total)
                }
            }
            saving = false
            saveStage = ""
            saveDetail = ""
            saveFraction = 0f
            if (result == null) {
                toast(
                    "Gagal: animasi tidak bisa dikompres ke <=${WaSpec.ANIM_ENCODE_MAX_BYTES} byte. " +
                        "Pendekkan trim, kurangi detail, lalu Simpan lagi. " +
                        "Hasil edit tetap di editor."
                )
            } else {
                onSave(result)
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
                onClick = {
                    if (saving) {
                        toast("Sedang menyimpan, tunggu sebentar.")
                    } else {
                        onBack()
                    }
                },
                tint = Tok.Text,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${source.format.uppercase()} · ${source.frames.size} frame · " +
                        "${fmtSec(totalSec)} dtk",
                    style = MaterialTheme.typography.bodySmall,
                    color = Tok.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            PrimaryButton(
                text = "Simpan",
                onClick = { save() },
                icon = Icons.Filled.Check,
                enabled = !saving,
                height = Tok.ButtonHeightS,
            )
        }

        BoxWithConstraints(
            Modifier.fillMaxWidth().weight(1.15f),
            contentAlignment = Alignment.Center,
        ) {
            val side = minOf(maxWidth, maxHeight)
            Box(
                Modifier.size(side)
                    .clip(RoundedCornerShape(Tok.Radius))
                    .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.Radius))
                    .onSizeChanged { canvasPx = it.width.coerceAtLeast(1) }
                    .pointerInput(wandMode, cover, tolerance) {
                        if (wandMode) {
                            detectTapGestures { offset ->
                                val x = (offset.x / canvasPx * WaSpec.STICKER_PX).toInt()
                                    .coerceIn(0, WaSpec.STICKER_PX - 1)
                                val y = (offset.y / canvasPx * WaSpec.STICKER_PX).toInt()
                                    .coerceIn(0, WaSpec.STICKER_PX - 1)
                                val tol = tolerance.toInt()
                                val useCover = cover
                                scope.launch {
                                    val newMask = withContext(Dispatchers.Default) {
                                        val first = if (useCover) {
                                            ImageOps.fitToStickerCover(source.frames.first())
                                        } else {
                                            ImageOps.fitToSticker(source.frames.first())
                                        }
                                        val pixels = IntArray(
                                            WaSpec.STICKER_PX * WaSpec.STICKER_PX,
                                        )
                                        first.getPixels(
                                            pixels, 0, WaSpec.STICKER_PX,
                                            0, 0, WaSpec.STICKER_PX, WaSpec.STICKER_PX,
                                        )
                                        floodFillMask(
                                            pixels, WaSpec.STICKER_PX, WaSpec.STICKER_PX,
                                            x, y, tol,
                                        )
                                    }
                                    mask = newMask
                                    maskTick++
                                    wandMode = false
                                    toast(
                                        "Background dihapus dengan mask yang sama " +
                                            "untuk semua frame."
                                    )
                                }
                            }
                        }
                    },
            ) {
                Checkerboard(Modifier.fillMaxSize())
                preview?.let { bmp ->
                    Image(
                        bmp.asImageBitmap(), contentDescription = "Pratinjau animasi",
                        modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
                    )
                }
            }
        }
        if (wandMode) {
            Text(
                "Ketuk area background pada frame pertama. Mask yang sama dipakai ke semua frame.",
                style = MaterialTheme.typography.bodySmall, color = Tok.Accent,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
        ) {
            Box(
                Modifier.size(Tok.ToolBtn).clip(CircleShape).background(Tok.Accent)
                    .clickable {
                        if (!saving) {
                            resumeAfterPause = false
                            playing = !playing
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (playing) "Jeda" else "Putar",
                    tint = Tok.OnAccent,
                    modifier = Modifier.size(Tok.Icon),
                )
            }
            Column(Modifier.weight(1f)) {
                Text(
                    "Frame ${safeIndex + 1}/${plan.size}",
                    style = MaterialTheme.typography.titleSmall, color = Tok.Text,
                    maxLines = 1,
                )
                Text(
                    "Hasil ${fmtSec(resultSec)} dtk" +
                        (estimateBytes?.let { " · perkiraan ${formatBytes(it)}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (soundFile != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
            ) {
                Icon(
                    Icons.Filled.VolumeUp,
                    contentDescription = null,
                    tint = Tok.Muted,
                    modifier = Modifier.size(Tok.IconS),
                )
                Text(
                    when {
                        soundError ->
                            "Suara terpasang, tapi tidak bisa diputar di perangkat ini."
                        soundLabel != null -> soundLabel
                        else -> "Suara stiker terpasang, ikut putar/jeda pratinjau."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Tok.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        SegmentedControl(
            options = listOf("Pas penuh", "Penuhi"),
            selectedIndex = if (cover) 1 else 0,
            onSelect = { cover = it == 1 },
        )

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Tok.Gap),
        ) {
            if (lockTrimSpeed) {
                AnimPanel("Potongan video") {
                    Text(
                        "Potongan dan kecepatan dikunci dari layar video " +
                            "supaya gambar dan suara asli tetap sinkron " +
                            "(${fmtSec(resultSec)} dtk). Untuk rentang lain, " +
                            "kembali dan pilih video lagi.",
                        style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                    )
                }
            } else {
            AnimPanel("Potong") {
                CompactSlider(
                    label = "Mulai",
                    valueText = "${fmtSec(trimStart)} dtk",
                    value = trimStart,
                    onValueChange = { trimStart = it.coerceAtMost(trimEnd) },
                    valueRange = 0f..totalSec,
                )
                CompactSlider(
                    label = "Akhir",
                    valueText = "${fmtSec(trimEnd)} dtk",
                    value = trimEnd,
                    onValueChange = { trimEnd = it.coerceAtLeast(trimStart) },
                    valueRange = 0f..totalSec,
                )
            }
            AnimPanel("Kecepatan") {
                val speeds = listOf(0.5f, 0.75f, 1f, 1.5f, 2f)
                SegmentedControl(
                    options = speeds.map { "${it}x" },
                    selectedIndex = speeds.indexOf(speed).coerceAtLeast(0),
                    onSelect = { speed = speeds[it] },
                )
            }
            }
            AnimPanel("Hapus background") {
                Row(horizontalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                    NeutralButton(
                        text = if (wandMode) "Batal tongkat" else "Hapus BG (tongkat)",
                        onClick = { wandMode = !wandMode },
                        modifier = Modifier.weight(1f),
                        icon = Icons.Filled.ContentCut,
                        height = Tok.ButtonHeightS,
                    )
                    if (mask != null) {
                        NeutralButton(
                            text = "Pulihkan BG",
                            onClick = { mask = null; maskTick++ },
                            height = Tok.ButtonHeightS,
                        )
                    }
                }
                CompactSlider(
                    label = "Toleransi tongkat",
                    valueText = tolerance.toInt().toString(),
                    value = tolerance,
                    onValueChange = { tolerance = it },
                    valueRange = 4f..120f,
                )
                Text(
                    "Ketuk tongkat, lalu ketuk area background di pratinjau. " +
                        "Mask dari frame pertama dipakai ke semua frame.",
                    style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                )
            }
            AnimPanel("Teks/emoji") {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = newText, onValueChange = { newText = it },
                        label = { Text("Teks atau emoji") }, singleLine = true,
                        shape = RoundedCornerShape(Tok.RadiusS),
                        colors = animFieldColors(),
                        modifier = Modifier.weight(1f),
                    )
                    NeutralButton(
                        text = "Tambah",
                        onClick = {
                            if (newText.isBlank()) return@NeutralButton
                            val layer = Layer(
                                type = LayerType.TEXT, text = newText.trim(),
                                y = 420f, textSize = 64f,
                            )
                            texts.add(layer)
                            selectedTextId = layer.id
                            newText = ""
                            textTick++
                        },
                    )
                }
                if (texts.isNotEmpty()) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
                    ) {
                        for (layer in texts) {
                            AnimChip(
                                text = layer.label(),
                                selected = layer.id == selectedTextId,
                                onClick = { selectedTextId = layer.id },
                            )
                        }
                    }
                }
                selectedText?.let { layer ->
                    CompactSlider(
                        label = "Ukuran teks",
                        valueText = layer.textSize.toInt().toString(),
                        value = layer.textSize,
                        onValueChange = { v -> layer.textSize = v; textTick++ },
                        valueRange = 24f..140f,
                    )
                    CompactSlider(
                        label = "Posisi X",
                        valueText = layer.x.toInt().toString(),
                        value = layer.x,
                        onValueChange = { v -> layer.x = v; textTick++ },
                        valueRange = 0f..512f,
                    )
                    CompactSlider(
                        label = "Posisi Y",
                        valueText = layer.y.toInt().toString(),
                        value = layer.y,
                        onValueChange = { v -> layer.y = v; textTick++ },
                        valueRange = 0f..512f,
                    )
                    AnimPaletteRow(layer.color) { c -> layer.color = c; textTick++ }
                    NeutralButton(
                        text = "Hapus teks ini",
                        onClick = {
                            texts.removeAll { t -> t.id == layer.id }
                            selectedTextId = null
                            textTick++
                        },
                        icon = Icons.Filled.Delete,
                        height = Tok.ButtonHeightS,
                        contentColor = Tok.Danger,
                    )
                }
            }
            Text(
                "Batas WhatsApp: animated WebP 512x512 maks ${WaSpec.ANIM_MAX_BYTES} byte, maks 10 detik. " +
                    "Kalau terlalu besar, kualitas diturunkan lalu frame dilewati " +
                    "otomatis saat Simpan.",
                style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(Tok.GapS)) {
            PrimaryButton(
                text = if (saving) "Menyimpan..." else "Simpan stiker animasi",
                onClick = { save() },
                modifier = Modifier.fillMaxWidth(),
                icon = Icons.Filled.Check,
                enabled = !saving,
            )
        }
    }
    if (saving) {
        ProcessingOverlay(
            stage = saveStage,
            detail = saveDetail,
            fraction = saveFraction,
            onCancel = null,
        )
    }
    }
}

@Composable
private fun AnimPanel(title: String, content: @Composable () -> Unit) {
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

@Composable
private fun AnimChip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(Tok.ChipHeight).clip(CircleShape)
            .background(if (selected) Tok.Accent else Tok.Surface2)
            .clickable { onClick() }
            .padding(horizontal = Tok.Space12),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = if (selected) Tok.OnAccent else Tok.Muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun animFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Tok.Accent,
    unfocusedBorderColor = Tok.Border,
    focusedLabelColor = Tok.Muted,
    unfocusedLabelColor = Tok.Muted,
    cursorColor = Tok.Accent,
    focusedContainerColor = Tok.Surface2,
    unfocusedContainerColor = Tok.Surface2,
    focusedTextColor = Tok.Text,
    unfocusedTextColor = Tok.Text,
)

@Composable
private fun AnimPaletteRow(selected: Int, onPick: (Int) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
    ) {
        for (color in AnimPalette) {
            Box(
                Modifier.size(Tok.ChipHeight).clip(CircleShape)
                    .background(Color(color))
                    .border(
                        if (color == selected) Tok.Space4 else Tok.BorderWidth,
                        if (color == selected) Tok.Accent else Tok.Border,
                        CircleShape,
                    )
                    .clickable { onPick(color) },
            )
        }
    }
}
