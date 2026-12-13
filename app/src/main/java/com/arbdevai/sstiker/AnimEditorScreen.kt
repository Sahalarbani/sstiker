package com.arbdevai.sstiker

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val AnimPalette = listOf(
    0xFFFFFFFF, 0xFF000000, 0xFF25D366, 0xFFFFD60A, 0xFFFF9500,
    0xFFFF3B30, 0xFFFF2D92, 0xFF0A84FF, 0xFF8E8E93,
).map { it.toInt() }

/** Render satu frame animasi 512: fit, mask hapus BG, outline, layer teks. */
fun renderAnimFrame(
    src: Bitmap,
    cover: Boolean,
    mask: BooleanArray?,
    outlineOn: Boolean,
    outlineThickness: Float,
    outlineColor: Int,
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
    if (outlineOn && outlineThickness > 0f) {
        out = EditorEngine.outline(out, outlineThickness, outlineColor)
    }
    if (texts.isNotEmpty()) {
        val canvas = AndroidCanvas(out)
        texts.forEach { EditorEngine.drawLayer(canvas, it) }
    }
    return out
}

@Composable
fun AnimEditorScreen(
    source: AnimSource,
    title: String,
    onBack: () -> Unit,
    onSave: (AnimEngine.AnimExportResult) -> Unit,
    toast: (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val totalSec = (source.totalMs / 1000f).coerceAtLeast(0.1f)
    var playing by remember { mutableStateOf(true) }
    var planIndex by remember { mutableIntStateOf(0) }
    var trimStart by remember { mutableFloatStateOf(0f) }
    var trimEnd by remember { mutableFloatStateOf(totalSec) }
    var speed by remember { mutableFloatStateOf(1f) }
    var cover by remember { mutableStateOf(false) }
    var outlineOn by remember { mutableStateOf(true) }
    var outlineThickness by remember { mutableFloatStateOf(8f) }
    var outlineColor by remember { mutableIntStateOf(AnimPalette[0]) }
    var wandMode by remember { mutableStateOf(false) }
    var tolerance by remember { mutableFloatStateOf(36f) }
    var mask by remember { mutableStateOf<BooleanArray?>(null) }
    var maskTick by remember { mutableIntStateOf(0) }
    val texts = remember { mutableStateListOf<Layer>() }
    var selectedTextId by remember { mutableStateOf<String?>(null) }
    var newText by remember { mutableStateOf("") }
    var textTick by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }
    var saveProgress by remember { mutableStateOf("") }
    var estimateBytes by remember { mutableStateOf<Long?>(null) }
    var canvasPx by remember { mutableIntStateOf(1) }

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

    LaunchedEffect(playing, plan) {
        if (!playing || plan.isEmpty()) return@LaunchedEffect
        while (true) {
            val dur = plan[planIndex.coerceIn(0, plan.lastIndex)].durationMs
            delay(dur.toLong().coerceAtLeast(16L))
            planIndex = (planIndex + 1) % plan.size
        }
    }
    LaunchedEffect(plan, cover, outlineOn, outlineThickness, outlineColor, maskTick, textTick) {
        if (planIndex >= plan.size) planIndex = 0
        estimateBytes = withContext(Dispatchers.IO) {
            val first = renderAnimFrame(
                source.frames[plan.firstOrNull()?.index ?: 0],
                cover, mask, outlineOn, outlineThickness, outlineColor, texts,
            )
            val one = ImageOps.encodeStaticWebpBytes(first, 50)?.size ?: return@withContext null
            (one.toLong() * plan.size).coerceAtMost(10L * 1024 * 1024)
        }
    }

    val preview = remember(
        currentFrame, cover, outlineOn, outlineThickness, outlineColor, maskTick, textTick,
    ) {
        renderAnimFrame(
            source.frames[currentFrame], cover, mask,
            outlineOn, outlineThickness, outlineColor, texts,
        )
    }
    val selectedText = texts.firstOrNull { it.id == selectedTextId }

    Column(
        Modifier.fillMaxSize().background(Tok.Bg)
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Kembali", tint = Tok.Text)
            }
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = Tok.Text)
                Text(
                    "${source.format.uppercase()} ${source.frames.size} frame, " +
                        "${"%.1f".format(totalSec)} detik, hasil ${plan.size} frame " +
                        "${"%.1f".format(plan.sumOf { it.durationMs } / 1000f)} detik" +
                        (estimateBytes?.let { ", perkiraan ${formatBytes(it)}" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                )
            }
            Button(
                onClick = {
                    if (saving) return@Button
                    saving = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            val rendered = plan.map { p ->
                                renderAnimFrame(
                                    source.frames[p.index], cover, mask,
                                    outlineOn, outlineThickness, outlineColor, texts,
                                )
                            }
                            AnimEngine.encodeAnimated(
                                rendered, plan.map { it.durationMs },
                            ) { attempt, total ->
                                saveProgress = "Mengencode percobaan $attempt/$total..."
                            }
                        }
                        saving = false
                        saveProgress = ""
                        if (result == null) {
                            toast(
                                "Gagal: animasi tidak bisa dikompres ke <=500 KB. " +
                                    "Pendekkan trim, kurangi detail, lalu Simpan lagi. " +
                                    "Hasil edit tetap di editor."
                            )
                        } else {
                            onSave(result)
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = Tok.Accent, contentColor = Tok.OnAccent,
                ),
                shape = RoundedCornerShape(Tok.RadiusS),
            ) {
                Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(if (saving) " Menyimpan..." else " Simpan")
            }
        }
        if (saveProgress.isNotEmpty()) {
            Text(saveProgress, style = MaterialTheme.typography.bodySmall, color = Tok.Accent)
        }

        Box(
            Modifier.fillMaxWidth().aspectRatio(1f)
                .clip(RoundedCornerShape(Tok.Radius))
                .onSizeChanged { canvasPx = it.width.coerceAtLeast(1) }
                .pointerInput(wandMode, cover, tolerance) {
                    if (wandMode) {
                        detectTapGestures { offset ->
                            val x = (offset.x / canvasPx * WaSpec.STICKER_PX).toInt()
                                .coerceIn(0, WaSpec.STICKER_PX - 1)
                            val y = (offset.y / canvasPx * WaSpec.STICKER_PX).toInt()
                                .coerceIn(0, WaSpec.STICKER_PX - 1)
                            val first = if (cover) {
                                ImageOps.fitToStickerCover(source.frames.first())
                            } else {
                                ImageOps.fitToSticker(source.frames.first())
                            }
                            val pixels = IntArray(WaSpec.STICKER_PX * WaSpec.STICKER_PX)
                            first.getPixels(
                                pixels, 0, WaSpec.STICKER_PX,
                                0, 0, WaSpec.STICKER_PX, WaSpec.STICKER_PX,
                            )
                            mask = floodFillMask(
                                pixels, WaSpec.STICKER_PX, WaSpec.STICKER_PX,
                                x, y, tolerance.toInt(),
                            )
                            maskTick++
                            wandMode = false
                            toast("Background dihapus dengan mask yang sama untuk semua frame.")
                        }
                    }
                },
        ) {
            Checkerboard(Modifier.fillMaxSize())
            Image(
                preview.asImageBitmap(), contentDescription = "Pratinjau animasi",
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
            )
        }
        if (wandMode) {
            Text(
                "Ketuk area background pada frame pertama. Mask yang sama dipakai ke semua frame.",
                style = MaterialTheme.typography.bodySmall, color = Tok.Accent,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
        ) {
            IconButton(onClick = { playing = !playing }) {
                Icon(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = if (playing) "Jeda" else "Putar",
                    tint = Tok.Accent,
                )
            }
            Text(
                "Frame ${safeIndex + 1}/${plan.size}",
                style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
            )
            FilterChip(
                selected = !cover, onClick = { cover = false },
                label = { Text("Pas penuh") }, colors = animChipColors(),
            )
            FilterChip(
                selected = cover, onClick = { cover = true },
                label = { Text("Penuhi") }, colors = animChipColors(),
            )
        }

        AnimSliderRow(
            "Mulai ${"%.1f".format(trimStart)} dtk", trimStart, 0f, totalSec,
        ) { trimStart = it.coerceAtMost(trimEnd) }
        AnimSliderRow(
            "Akhir ${"%.1f".format(trimEnd)} dtk", trimEnd, 0f, totalSec,
        ) { trimEnd = it.coerceAtLeast(trimStart) }
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Kecepatan", style = MaterialTheme.typography.bodySmall, color = Tok.Muted)
            for (s in listOf(0.5f, 0.75f, 1f, 1.5f, 2f)) {
                FilterChip(
                    selected = speed == s, onClick = { speed = s },
                    label = { Text("${s}x") }, colors = animChipColors(),
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
        ) {
            Text(
                "Garis luar semua frame",
                style = MaterialTheme.typography.bodySmall, color = Tok.Text,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = outlineOn, onCheckedChange = { outlineOn = it },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Tok.OnAccent, checkedTrackColor = Tok.Accent,
                    uncheckedThumbColor = Tok.Muted, uncheckedTrackColor = Tok.Surface2,
                ),
            )
        }
        if (outlineOn) {
            AnimSliderRow(
                "Ketebalan ${outlineThickness.toInt()}px", outlineThickness, 2f, 24f,
            ) { outlineThickness = it }
            AnimPaletteRow(outlineColor) { outlineColor = it }
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(
                onClick = { wandMode = !wandMode },
                shape = RoundedCornerShape(Tok.RadiusS),
            ) {
                Icon(Icons.Filled.ContentCut, contentDescription = null, tint = Tok.Accent)
                Text(if (wandMode) "  Batal tongkat" else "  Hapus BG (tongkat)", color = Tok.Accent)
            }
            if (mask != null) {
                OutlinedButton(
                    onClick = { mask = null; maskTick++ },
                    shape = RoundedCornerShape(Tok.RadiusS),
                ) { Text("Pulihkan BG", color = Tok.Accent) }
            }
        }
        AnimSliderRow("Toleransi tongkat ${tolerance.toInt()}", tolerance, 4f, 120f) {
            tolerance = it
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
        ) {
            Icon(Icons.Filled.TextFields, contentDescription = null, tint = Tok.Accent)
            Text(
                "Teks/emoji di semua frame",
                style = MaterialTheme.typography.titleSmall, color = Tok.Text,
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = newText, onValueChange = { newText = it },
                label = { Text("Teks atau emoji") }, singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    if (newText.isBlank()) return@Button
                    val layer = Layer(
                        type = LayerType.TEXT, text = newText.trim(),
                        y = 420f, textSize = 64f,
                    )
                    texts.add(layer)
                    selectedTextId = layer.id
                    newText = ""
                    textTick++
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = Tok.Accent, contentColor = Tok.OnAccent,
                ),
                shape = RoundedCornerShape(Tok.RadiusS),
            ) { Text("Tambah") }
        }
        if (texts.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
            ) {
                for (layer in texts) {
                    FilterChip(
                        selected = layer.id == selectedTextId,
                        onClick = { selectedTextId = layer.id },
                        label = { Text(layer.label()) }, colors = animChipColors(),
                    )
                }
            }
        }
        selectedText?.let { layer ->
            AnimSliderRow("Ukuran teks ${layer.textSize.toInt()}", layer.textSize, 24f, 140f) { v ->
                layer.textSize = v; textTick++
            }
            AnimSliderRow("Posisi X", layer.x, 0f, 512f) { v -> layer.x = v; textTick++ }
            AnimSliderRow("Posisi Y", layer.y, 0f, 512f) { v -> layer.y = v; textTick++ }
            AnimPaletteRow(layer.color) { c -> layer.color = c; textTick++ }
            OutlinedButton(
                onClick = {
                    texts.removeAll { t -> t.id == layer.id }
                    selectedTextId = null
                    textTick++
                },
                shape = RoundedCornerShape(Tok.RadiusS),
            ) { Text("Hapus teks ini", color = Tok.Danger) }
        }
        Text(
            "Batas WhatsApp: animated WebP 512x512 maks 500 KB, maks 10 detik. " +
                "Kalau terlalu besar, Sstiker menurunkan kualitas lalu melewati frame " +
                "secara otomatis saat Simpan.",
            style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
        )
    }
}

@Composable
private fun animChipColors() = FilterChipDefaults.filterChipColors(
    selectedContainerColor = Tok.Accent,
    selectedLabelColor = Tok.OnAccent,
    containerColor = Tok.Surface,
    labelColor = Tok.Text,
)

@Composable
private fun AnimSliderRow(
    label: String, value: Float, min: Float, max: Float,
    onChange: (Float) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            label, style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
            modifier = Modifier.weight(0.42f),
        )
        Slider(
            value = value.coerceIn(min, max), onValueChange = onChange,
            valueRange = min..max, modifier = Modifier.weight(0.58f),
            colors = SliderDefaults.colors(
                thumbColor = Tok.Accent, activeTrackColor = Tok.Accent,
                inactiveTrackColor = Tok.Surface2,
            ),
        )
    }
}

@Composable
private fun AnimPaletteRow(selected: Int, onPick: (Int) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
    ) {
        for (color in AnimPalette) {
            Box(
                Modifier.size(32.dp).clip(CircleShape)
                    .background(Color(color))
                    .border(
                        if (color == selected) 3.dp else 1.dp,
                        if (color == selected) Tok.Accent else Tok.Outline,
                        CircleShape,
                    )
                    .clickable { onPick(color) },
            )
        }
    }
}
