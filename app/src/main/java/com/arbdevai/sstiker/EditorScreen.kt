package com.arbdevai.sstiker

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Redo
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot

/** Render bitmap dasar 512 dengan transform geser/zoom/putar. */
fun renderEditorBitmap(
    base: Bitmap,
    offsetX: Float, offsetY: Float, scale: Float, rotationDeg: Float,
): Bitmap {
    val out = Bitmap.createBitmap(WaSpec.STICKER_PX, WaSpec.STICKER_PX, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(out)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    canvas.save()
    canvas.translate(WaSpec.STICKER_PX / 2f + offsetX, WaSpec.STICKER_PX / 2f + offsetY)
    canvas.rotate(rotationDeg)
    canvas.scale(scale, scale)
    canvas.drawBitmap(base, -WaSpec.STICKER_PX / 2f, -WaSpec.STICKER_PX / 2f, paint)
    canvas.restore()
    return out
}

@Composable
fun Checkerboard(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val cell = size.width / 16f
        val light = Color(0xFF3A3A3A)
        val dark = Color(0xFF2A2A2A)
        var y = 0f
        var row = 0
        while (y < size.height) {
            var x = 0f
            var col = 0
            while (x < size.width) {
                drawRect(
                    color = if ((row + col) % 2 == 0) light else dark,
                    topLeft = Offset(x, y),
                    size = androidx.compose.ui.geometry.Size(cell + 1f, cell + 1f),
                )
                x += cell; col++
            }
            y += cell; row++
        }
    }
}

private enum class Tool(val label: String) {
    GESER("Geser"), TEKS("Teks"), HAPUS_BG("Hapus BG"), OUTLINE("Garis luar"),
    GAMBAR("Gambar"), BENTUK("Bentuk"), TEMPEL("Tempel"), FILTER("Filter"),
}

private enum class BgMode { TONGKAT, KUAS_HAPUS, PULIHKAN }
private enum class DrawMode { KUAS, PENGHAPUS }

private class Snapshot(
    val base: Bitmap,
    val original: Bitmap,
    val layers: List<Layer>,
    val offX: Float, val offY: Float, val scale: Float, val rotation: Float,
    val selectedId: String?,
)

private val Palette = listOf(
    0xFFFFFFFF, 0xFF000000, 0xFF25D366, 0xFF128C4B, 0xFFFFD60A, 0xFFFF9500,
    0xFFFF3B30, 0xFFFF2D92, 0xFFBF5AF2, 0xFF0A84FF, 0xFF64D2FF, 0xFF8E8E93,
).map { it.toInt() }

@Composable
fun EditorScreen(
    initial: Bitmap,
    title: String,
    onBack: () -> Unit,
    onSave: (Bitmap) -> Unit,
    toast: (String) -> Unit = {},
    // Guard dobel simpan dipegang AppRoot (v1.3.9) supaya dibuka
    // lagi di semua jalur keluar: encode gagal, dialog duplikat
    // batal, simpan gagal/sukses. Dulu state lokal tidak pernah
    // dibuka lagi sesudah gagal/batal.
    saving: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var base by remember { mutableStateOf(initial.copy(Bitmap.Config.ARGB_8888, true)) }
    var original by remember { mutableStateOf(initial.copy(Bitmap.Config.ARGB_8888, true)) }
    var offX by remember { mutableFloatStateOf(0f) }
    var offY by remember { mutableFloatStateOf(0f) }
    var baseScale by remember { mutableFloatStateOf(1f) }
    var baseRotation by remember { mutableFloatStateOf(0f) }
    val layers = remember { mutableStateListOf<Layer>() }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var tool by remember { mutableStateOf(Tool.GESER) }

    // Lapisan kembali (v1.3.8): panel alat terbuka ditutup dulu,
    // lalu pilihan layer dilepas, baru layar mundur ke detail paket.
    BackHandler {
        when {
            tool != Tool.GESER -> tool = Tool.GESER
            selectedId != null -> selectedId = null
            saving -> toast("Sedang menyimpan, tunggu sebentar.")
            else -> onBack()
        }
    }

    val undoStack = remember { mutableStateListOf<Snapshot>() }
    val redoStack = remember { mutableStateListOf<Snapshot>() }
    var lastUndoKey by remember { mutableStateOf("") }
    var lastUndoAt by remember { mutableStateOf(0L) }

    fun snapshot() = Snapshot(
        base.copy(Bitmap.Config.ARGB_8888, true),
        original.copy(Bitmap.Config.ARGB_8888, true),
        layers.map { it.copyLayer() },
        offX, offY, baseScale, baseRotation, selectedId,
    )

    fun restore(s: Snapshot) {
        base = s.base.copy(Bitmap.Config.ARGB_8888, true)
        original = s.original.copy(Bitmap.Config.ARGB_8888, true)
        layers.clear(); layers.addAll(s.layers.map { it.copyLayer() })
        offX = s.offX; offY = s.offY; baseScale = s.scale; baseRotation = s.rotation
        selectedId = s.selectedId
        tick++
    }

    fun pushUndo(key: String = "") {
        val now = System.currentTimeMillis()
        if (key.isNotEmpty() && key == lastUndoKey && now - lastUndoAt < 1500) return
        lastUndoKey = key; lastUndoAt = now
        undoStack.add(snapshot())
        while (undoStack.size > 15) undoStack.removeAt(0)
        redoStack.clear()
    }

    fun bakeBase() {
        if (offX != 0f || offY != 0f || baseScale != 1f || baseRotation != 0f) {
            base = renderEditorBitmap(base, offX, offY, baseScale, baseRotation)
            original = renderEditorBitmap(original, offX, offY, baseScale, baseRotation)
            offX = 0f; offY = 0f; baseScale = 1f; baseRotation = 0f
        }
    }

    fun renderComposite(): Bitmap {
        val out = renderEditorBitmap(base, offX, offY, baseScale, baseRotation)
        val canvas = AndroidCanvas(out)
        layers.forEach { EditorEngine.drawLayer(canvas, it) }
        return out
    }

    val selected = layers.firstOrNull { it.id == selectedId }

    // Keadaan tool
    var bgMode by remember { mutableStateOf(BgMode.TONGKAT) }
    var tolerance by remember { mutableFloatStateOf(36f) }
    var drawMode by remember { mutableStateOf(DrawMode.KUAS) }
    var brushColor by remember { mutableIntStateOf(Palette[2]) }
    var brushSize by remember { mutableFloatStateOf(24f) }
    var brushAlpha by remember { mutableFloatStateOf(1f) }
    var outlineThickness by remember { mutableFloatStateOf(8f) }
    var outlineColor by remember { mutableIntStateOf(Palette[0]) }
    var shapeKind by remember { mutableStateOf(ShapeKind.CIRCLE) }
    var shapeColor by remember { mutableIntStateOf(Palette[2]) }
    var newText by remember { mutableStateOf("") }
    var colorTarget by remember { mutableStateOf("isi") }
    var brightness by remember { mutableFloatStateOf(0f) }
    var contrast by remember { mutableFloatStateOf(1f) }
    var saturation by remember { mutableFloatStateOf(1f) }

    val tempelPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    when (val r = ImageOps.decodeUriResult(context, uri, 512)) {
                        is DecodeResult.Failure -> r
                        is DecodeResult.Success -> {
                            val src = r.bitmap
                            val scale = minOf(300f / src.width, 300f / src.height, 1f)
                            DecodeResult.Success(if (scale < 1f) {
                                Bitmap.createScaledBitmap(
                                    src, (src.width * scale).toInt().coerceAtLeast(1),
                                    (src.height * scale).toInt().coerceAtLeast(1), true,
                                )
                            } else src)
                        }
                    }
                }
                when (result) {
                    is DecodeResult.Failure -> toast(result.message)
                    is DecodeResult.Success -> {
                        pushUndo()
                        val layer = Layer(type = LayerType.IMAGE, bitmap = result.bitmap)
                        layers.add(layer)
                        selectedId = layer.id
                        tick++
                    }
                }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(Tok.Bg)
            .padding(horizontal = Tok.Margin, vertical = Tok.Space12),
        verticalArrangement = Arrangement.spacedBy(Tok.Gap),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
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
            Text(
                title, style = MaterialTheme.typography.titleMedium, color = Tok.Text,
                modifier = Modifier.weight(1f), maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            IconButton(
                modifier = Modifier.size(Tok.IconBtn),
                onClick = {
                    if (undoStack.isNotEmpty()) {
                        redoStack.add(snapshot())
                        while (redoStack.size > 15) redoStack.removeAt(0)
                        restore(undoStack.removeAt(undoStack.lastIndex))
                    }
                },
                enabled = undoStack.isNotEmpty(),
            ) {
                Icon(Icons.Filled.Undo, contentDescription = "Urungkan",
                    tint = if (undoStack.isNotEmpty()) Tok.Text else Tok.Border,
                    modifier = Modifier.size(Tok.Icon))
            }
            IconButton(
                modifier = Modifier.size(Tok.IconBtn),
                onClick = {
                    if (redoStack.isNotEmpty()) {
                        undoStack.add(snapshot())
                        restore(redoStack.removeAt(redoStack.lastIndex))
                    }
                },
                enabled = redoStack.isNotEmpty(),
            ) {
                Icon(Icons.Filled.Redo, contentDescription = "Ulangi",
                    tint = if (redoStack.isNotEmpty()) Tok.Text else Tok.Border,
                    modifier = Modifier.size(Tok.Icon))
            }
            IconButton(modifier = Modifier.size(Tok.IconBtn), onClick = {
                pushUndo()
                base = initial.copy(Bitmap.Config.ARGB_8888, true)
                original = initial.copy(Bitmap.Config.ARGB_8888, true)
                layers.clear(); selectedId = null
                offX = 0f; offY = 0f; baseScale = 1f; baseRotation = 0f
                tick++
            }) {
                Icon(Icons.Filled.RestartAlt, contentDescription = "Reset editor",
                    tint = Tok.Muted, modifier = Modifier.size(Tok.Icon))
            }
            PrimaryButton(
                text = if (saving) "Menyimpan..." else "Simpan",
                onClick = { onSave(renderComposite()) },
                icon = Icons.Filled.Check,
                enabled = !saving,
                height = Tok.ButtonHeightS,
            )
        }

        BoxWithConstraints(
            Modifier.fillMaxWidth().weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            val side = minOf(maxWidth, maxHeight)
            Box(
                Modifier.size(side).clip(RoundedCornerShape(Tok.Radius))
                    .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.Radius))
                    .pointerInput(tool, bgMode, drawMode, selectedId, brushColor, brushSize, brushAlpha, tolerance) {
                        val factor = WaSpec.STICKER_PX / size.width.toFloat()
                        when {
                            tool == Tool.HAPUS_BG && bgMode == BgMode.TONGKAT ->
                                detectTapGestures { offset ->
                                    pushUndo()
                                    bakeBase()
                                    base = EditorEngine.floodErase(
                                        base,
                                        (offset.x * factor).toInt().coerceIn(0, 511),
                                        (offset.y * factor).toInt().coerceIn(0, 511),
                                        tolerance.toInt(),
                                    )
                                    tick++
                                }
                            tool == Tool.GAMBAR ||
                                (tool == Tool.HAPUS_BG && bgMode != BgMode.TONGKAT) -> {
                                var last: Offset? = null
                                detectDragGestures(
                                    onDragStart = { offset ->
                                        pushUndo()
                                        bakeBase()
                                        last = Offset(offset.x * factor, offset.y * factor)
                                        drawSegment(
                                            base, original, last!!, last!!,
                                            tool, bgMode, drawMode,
                                            brushColor, brushSize, brushAlpha,
                                        )
                                        tick++
                                    },
                                    onDrag = { change, _ ->
                                        val cur = Offset(
                                            change.position.x * factor,
                                            change.position.y * factor,
                                        )
                                        last?.let { prev ->
                                            drawSegment(
                                                base, original, prev, cur,
                                                tool, bgMode, drawMode,
                                                brushColor, brushSize, brushAlpha,
                                            )
                                        }
                                        last = cur
                                        change.consume()
                                        tick++
                                    },
                                )
                            }
                            else -> detectTransformGestures { _, pan, zoom, rot ->
                                pushUndo("transform-" + (selectedId ?: "base"))
                                val layer = layers.firstOrNull { it.id == selectedId }
                                if (layer != null) {
                                    layer.x += pan.x * factor
                                    layer.y += pan.y * factor
                                    layer.scale = (layer.scale * zoom).coerceIn(0.05f, 8f)
                                    layer.rotation += rot
                                } else {
                                    offX += pan.x * factor
                                    offY += pan.y * factor
                                    baseScale = (baseScale * zoom).coerceIn(0.1f, 6f)
                                    baseRotation += rot
                                }
                                tick++
                            }
                        }
                    }
            ) {
                Checkerboard(Modifier.fillMaxSize())
                Canvas(Modifier.fillMaxSize()) {
                    @Suppress("UNUSED_EXPRESSION") tick
                    val f = size.width / WaSpec.STICKER_PX
                    with(drawContext.canvas.nativeCanvas) {
                        save()
                        scale(f, f)
                        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                        if (tool == Tool.FILTER &&
                            (brightness != 0f || contrast != 1f || saturation != 1f)
                        ) {
                            paint.colorFilter = ColorMatrixColorFilter(
                                EditorEngine.adjustMatrix(brightness, contrast, saturation)
                            )
                        }
                        save()
                        translate(256f + offX, 256f + offY)
                        rotate(baseRotation)
                        scale(baseScale, baseScale)
                        drawBitmap(base, -256f, -256f, paint)
                        restore()
                        layers.forEach { EditorEngine.drawLayer(this, it) }
                        restore()
                    }
                    selected?.let { layer ->
                        val b = EditorEngine.layerBounds(layer)
                        drawRect(
                            color = Tok.Accent,
                            topLeft = Offset(b.left * f, b.top * f),
                            size = androidx.compose.ui.geometry.Size(b.width() * f, b.height() * f),
                            style = Stroke(
                                width = 1.5f,
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f)),
                            ),
                        )
                    }
                }
            }
        }

        if (layers.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Layer:", style = MaterialTheme.typography.bodySmall, color = Tok.Muted)
                FilterChip(
                    selected = selectedId == null,
                    onClick = { selectedId = null },
                    label = { Text("Gambar") },
                    colors = chipColors(),
                )
                layers.forEach { layer ->
                    FilterChip(
                        selected = selectedId == layer.id,
                        onClick = { selectedId = layer.id },
                        label = { Text(layer.label()) },
                        colors = chipColors(),
                    )
                }
                selected?.let { layer ->
                    val idx = layers.indexOf(layer)
                    IconButton(
                        onClick = {
                            if (idx < layers.lastIndex) {
                                pushUndo()
                                layers.removeAt(idx); layers.add(idx + 1, layer); tick++
                            }
                        },
                        enabled = idx < layers.lastIndex,
                        modifier = Modifier.size(Tok.IconBtn),
                    ) {
                        Icon(Icons.Filled.ArrowUpward, contentDescription = "Layer ke depan",
                            tint = Tok.Muted, modifier = Modifier.size(Tok.Icon))
                    }
                    IconButton(
                        onClick = {
                            if (idx > 0) {
                                pushUndo()
                                layers.removeAt(idx); layers.add(idx - 1, layer); tick++
                            }
                        },
                        enabled = idx > 0,
                        modifier = Modifier.size(Tok.IconBtn),
                    ) {
                        Icon(Icons.Filled.ArrowDownward, contentDescription = "Layer ke belakang",
                            tint = Tok.Muted, modifier = Modifier.size(Tok.Icon))
                    }
                    IconButton(
                        onClick = {
                            pushUndo()
                            layers.remove(layer); selectedId = null; tick++
                        },
                        modifier = Modifier.size(Tok.IconBtn),
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = "Hapus layer",
                            tint = Tok.Danger, modifier = Modifier.size(Tok.Icon))
                    }
                }
            }
        }

        Column(
            Modifier.fillMaxWidth().heightIn(max = Tok.Space32 * 7)
                .clip(RoundedCornerShape(Tok.Radius)).background(Tok.Surface)
                .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.Radius))
                .verticalScroll(rememberScrollState()).padding(Tok.Space16),
            verticalArrangement = Arrangement.spacedBy(Tok.Gap),
        ) {
            SectionTitle(tool.label)
            when (tool) {
                Tool.GESER -> {
                    Hint("Geser, cubit untuk zoom, putar dua jari. Yang bergerak: " +
                        (selected?.label() ?: "gambar utama") + ". Pilih layer di atas untuk memindahkannya.")
                    NeutralButton(
                        text = "Reset posisi",
                        height = Tok.ButtonHeightS,
                        onClick = {
                            pushUndo()
                            if (selected != null) {
                                selected.x = 256f; selected.y = 256f
                                selected.scale = 1f; selected.rotation = 0f
                            } else {
                                offX = 0f; offY = 0f; baseScale = 1f; baseRotation = 0f
                            }
                            tick++
                        },
                    )
                }
                Tool.TEKS -> {
                    val textLayer = selected?.takeIf { it.type == LayerType.TEXT }
                    OutlinedTextField(
                        value = textLayer?.text ?: newText,
                        onValueChange = { v ->
                            if (textLayer != null) { textLayer.text = v; tick++ } else newText = v
                        },
                        label = { Text("Teks atau emoji") },
                        shape = RoundedCornerShape(Tok.RadiusS),
                        colors = editorFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    PrimaryButton(
                        text = "Tambah teks",
                        height = Tok.ButtonHeightS,
                        onClick = {
                            pushUndo()
                            val layer = Layer(
                                type = LayerType.TEXT,
                                text = newText.ifBlank { "Teks" },
                                y = 400f,
                            )
                            layers.add(layer)
                            selectedId = layer.id
                            newText = ""
                            tick++
                        },
                    )
                    if (textLayer != null) {
                        SliderRow("Ukuran", textLayer.textSize, 20f..160f) {
                            textLayer.textSize = it; tick++
                        }
                        SliderRow("Garis tepi", textLayer.strokeWidth, 0f..24f) {
                            textLayer.strokeWidth = it; tick++
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                            listOf("isi" to "Warna isi", "garis" to "Warna garis", "pill" to "Warna pill")
                                .forEach { (key, label) ->
                                    FilterChip(
                                        selected = colorTarget == key,
                                        onClick = { colorTarget = key },
                                        label = { Text(label) },
                                        colors = chipColors(),
                                    )
                                }
                        }
                        PaletteRow(
                            selected = when (colorTarget) {
                                "garis" -> textLayer.strokeColor
                                "pill" -> textLayer.pillColor
                                else -> textLayer.color
                            },
                        ) { c ->
                            when (colorTarget) {
                                "garis" -> textLayer.strokeColor = c
                                "pill" -> textLayer.pillColor = c
                                else -> textLayer.color = c
                            }
                            tick++
                        }
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
                        ) {
                            listOf(
                                FontKind.SANS to "Sans", FontKind.SERIF to "Serif",
                                FontKind.MONO to "Mono", FontKind.CURSIVE to "Kursif",
                            ).forEach { (font, label) ->
                                FilterChip(
                                    selected = textLayer.font == font,
                                    onClick = { textLayer.font = font; tick++ },
                                    label = { Text(label) },
                                    colors = chipColors(),
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Tok.Space16),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Tebal", style = MaterialTheme.typography.bodySmall, color = Tok.Text)
                                Switch(
                                    checked = textLayer.bold,
                                    onCheckedChange = { textLayer.bold = it; tick++ },
                                    colors = switchColors(),
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Latar pill", style = MaterialTheme.typography.bodySmall, color = Tok.Text)
                                Switch(
                                    checked = textLayer.pill,
                                    onCheckedChange = { textLayer.pill = it; tick++ },
                                    colors = switchColors(),
                                )
                            }
                        }
                    } else {
                        Hint("Tambah teks dulu, lalu atur warna, garis tepi, font, dan latar pill di sini. Emoji juga bisa: ketik emoji sebagai teks.")
                    }
                }
                Tool.HAPUS_BG -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                        listOf(
                            BgMode.TONGKAT to "Tongkat ajaib",
                            BgMode.KUAS_HAPUS to "Kuas hapus",
                            BgMode.PULIHKAN to "Pulihkan",
                        ).forEach { (mode, label) ->
                            FilterChip(
                                selected = bgMode == mode,
                                onClick = { bgMode = mode },
                                label = { Text(label) },
                                colors = chipColors(),
                            )
                        }
                    }
                    when (bgMode) {
                        BgMode.TONGKAT -> {
                            SliderRow("Toleransi warna", tolerance, 0f..140f) { tolerance = it }
                            Hint("Ketuk area background untuk menghapus area terhubung yang warnanya mirip. Toleransi besar menghapus lebih agresif.")
                        }
                        BgMode.KUAS_HAPUS -> {
                            SliderRow("Ukuran kuas", brushSize, 4f..120f) { brushSize = it }
                            Hint("Usap untuk menghapus manual.")
                        }
                        BgMode.PULIHKAN -> {
                            SliderRow("Ukuran kuas", brushSize, 4f..120f) { brushSize = it }
                            Hint("Usap untuk mengembalikan gambar asli di area itu.")
                        }
                    }
                }
                Tool.OUTLINE -> {
                    SliderRow("Ketebalan", outlineThickness, 2f..36f) { outlineThickness = it }
                    PaletteRow(selected = outlineColor) { outlineColor = it }
                    PrimaryButton(
                        text = "Terapkan garis luar",
                        height = Tok.ButtonHeightS,
                        onClick = {
                            pushUndo(); bakeBase()
                            base = EditorEngine.outline(base, outlineThickness, outlineColor)
                            tick++
                        },
                    )
                    Hint("Garis luar mengikuti bentuk gambar (alpha). Putih 8px adalah rekomendasi resmi WhatsApp supaya stiker terbaca di background apa pun. Hapus background dulu sebelum garis luar.")
                }
                Tool.GAMBAR -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                        listOf(DrawMode.KUAS to "Kuas", DrawMode.PENGHAPUS to "Penghapus")
                            .forEach { (mode, label) ->
                                FilterChip(
                                    selected = drawMode == mode,
                                    onClick = { drawMode = mode },
                                    label = { Text(label) },
                                    colors = chipColors(),
                                )
                            }
                    }
                    if (drawMode == DrawMode.KUAS) {
                        PaletteRow(selected = brushColor) { brushColor = it }
                        SliderRow("Opasitas", brushAlpha, 0.1f..1f) { brushAlpha = it }
                    }
                    SliderRow("Ukuran kuas", brushSize, 2f..120f) { brushSize = it }
                }
                Tool.BENTUK -> {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
                    ) {
                        listOf(
                            ShapeKind.CIRCLE to "Lingkaran", ShapeKind.ROUNDED to "Kotak membulat",
                            ShapeKind.STAR to "Bintang", ShapeKind.HEART to "Hati",
                        ).forEach { (kind, label) ->
                            FilterChip(
                                selected = shapeKind == kind,
                                onClick = { shapeKind = kind },
                                label = { Text(label) },
                                colors = chipColors(),
                            )
                        }
                    }
                    PaletteRow(selected = shapeColor) { shapeColor = it }
                    Row(horizontalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                        PrimaryButton(
                            text = "Tambah bentuk",
                            height = Tok.ButtonHeightS,
                            onClick = {
                                pushUndo()
                                val layer = Layer(
                                    type = LayerType.SHAPE, shape = shapeKind, color = shapeColor,
                                )
                                layers.add(layer); selectedId = layer.id; tick++
                            },
                        )
                        NeutralButton(
                            text = "Potong gambar",
                            height = Tok.ButtonHeightS,
                            onClick = {
                                pushUndo(); bakeBase()
                                base = EditorEngine.shapeMask(base, shapeKind)
                                tick++
                            },
                        )
                    }
                    Hint("\"Potong gambar\" memakai bentuk sebagai mask: gambar utama dipotong mengikuti bentuk itu.")
                }
                Tool.TEMPEL -> {
                    PrimaryButton(
                        text = "Pilih gambar tempelan",
                        height = Tok.ButtonHeightS,
                        onClick = {
                            tempelPicker.launch(
                                PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageOnly
                                )
                            )
                        },
                    )
                    Hint("Gambar kedua jadi layer: geser, cubit, dan putar langsung di canvas.")
                }
                Tool.FILTER -> {
                    SliderRow("Kecerahan", brightness, -100f..100f) { brightness = it }
                    SliderRow("Kontras", contrast, 0.5f..1.6f) { contrast = it }
                    SliderRow("Saturasi", saturation, 0f..2f) { saturation = it }
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
                    ) {
                        PrimaryButton(
                            text = "Terapkan",
                            height = Tok.ButtonHeightS,
                            onClick = {
                                pushUndo(); bakeBase()
                                base = EditorEngine.applyColorMatrix(
                                    base,
                                    EditorEngine.adjustMatrix(brightness, contrast, saturation),
                                )
                                brightness = 0f; contrast = 1f; saturation = 1f
                                tick++
                            },
                        )
                        listOf("bw" to "Hitam-putih", "sepia" to "Sepia", "invert" to "Invert")
                            .forEach { (key, label) ->
                                NeutralButton(
                                    text = label,
                                    height = Tok.ButtonHeightS,
                                    onClick = {
                                        pushUndo(); bakeBase()
                                        base = EditorEngine.applyColorMatrix(
                                            base, EditorEngine.presetMatrix(key),
                                        )
                                        tick++
                                    },
                                )
                            }
                    }
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
                    ) {
                        NeutralButton(
                            text = "Flip horizontal",
                            height = Tok.ButtonHeightS,
                            onClick = {
                                pushUndo(); bakeBase()
                                base = EditorEngine.flip(base, horizontal = true)
                                original = EditorEngine.flip(original, horizontal = true)
                                layers.forEach { it.x = 512f - it.x; it.rotation = -it.rotation }
                                tick++
                            },
                        )
                        NeutralButton(
                            text = "Flip vertikal",
                            height = Tok.ButtonHeightS,
                            onClick = {
                                pushUndo(); bakeBase()
                                base = EditorEngine.flip(base, horizontal = false)
                                original = EditorEngine.flip(original, horizontal = false)
                                layers.forEach { it.y = 512f - it.y; it.rotation = -it.rotation }
                                tick++
                            },
                        )
                        NeutralButton(
                            text = "Putar 90",
                            height = Tok.ButtonHeightS,
                            onClick = {
                                pushUndo(); bakeBase()
                                base = EditorEngine.rotate90(base)
                                original = EditorEngine.rotate90(original)
                                layers.forEach {
                                    val nx = 512f - it.y; val ny = it.x
                                    it.x = nx; it.y = ny; it.rotation += 90f
                                }
                                tick++
                            },
                        )
                    }
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
        ) {
            ToolButton(Icons.Filled.OpenWith, Tool.GESER, tool) { tool = it }
            ToolButton(Icons.Filled.TextFields, Tool.TEKS, tool) { tool = it }
            ToolButton(Icons.Filled.ContentCut, Tool.HAPUS_BG, tool) { tool = it }
            ToolButton(Icons.Filled.RadioButtonUnchecked, Tool.OUTLINE, tool) { tool = it }
            ToolButton(Icons.Filled.Brush, Tool.GAMBAR, tool) { tool = it }
            ToolButton(Icons.Filled.Star, Tool.BENTUK, tool) { tool = it }
            ToolButton(Icons.Filled.Image, Tool.TEMPEL, tool) { tool = it }
            ToolButton(Icons.Filled.Tune, Tool.FILTER, tool) { tool = it }
        }
    }
}

private fun drawSegment(
    base: Bitmap, original: Bitmap, from: Offset, to: Offset,
    tool: Tool, bgMode: BgMode, drawMode: DrawMode,
    brushColor: Int, brushSize: Float, brushAlpha: Float,
) {
    val canvas = AndroidCanvas(base)
    when {
        tool == Tool.HAPUS_BG && bgMode == BgMode.PULIHKAN -> {
            val dist = hypot(to.x - from.x, to.y - from.y)
            val steps = maxOf(1, (dist / (brushSize / 3f)).toInt())
            for (i in 0..steps) {
                val cx = from.x + (to.x - from.x) * i / steps
                val cy = from.y + (to.y - from.y) * i / steps
                canvas.save()
                canvas.clipPath(Path().apply {
                    addCircle(cx, cy, brushSize / 2f, Path.Direction.CW)
                })
                canvas.drawBitmap(original, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
                canvas.restore()
            }
        }
        tool == Tool.HAPUS_BG || drawMode == DrawMode.PENGHAPUS -> {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                style = Paint.Style.STROKE
                strokeWidth = brushSize
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            canvas.drawLine(from.x, from.y, to.x, to.y, paint)
        }
        else -> {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = brushColor
                alpha = (brushAlpha * 255).toInt()
                style = Paint.Style.STROKE
                strokeWidth = brushSize
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            canvas.drawLine(from.x, from.y, to.x, to.y, paint)
        }
    }
}

@Composable
private fun chipColors() = FilterChipDefaults.filterChipColors(
    containerColor = Tok.Surface,
    labelColor = Tok.Muted,
    selectedContainerColor = Tok.Accent,
    selectedLabelColor = Tok.OnAccent,
)

@Composable
private fun editorFieldColors() = OutlinedTextFieldDefaults.colors(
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
private fun switchColors() = SwitchDefaults.colors(
    checkedThumbColor = Tok.OnAccent,
    checkedTrackColor = Tok.Accent,
    uncheckedThumbColor = Tok.Muted,
    uncheckedTrackColor = Tok.Surface2,
)

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = Tok.Muted)
}

@Composable
private fun SliderRow(
    label: String, value: Float, range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    val valueText = if (range.endInclusive <= 2f) {
        "%.2f".format(value).replace('.', ',')
    } else {
        value.toInt().toString()
    }
    CompactSlider(
        label = label,
        valueText = valueText,
        value = value,
        onValueChange = onChange,
        valueRange = range,
    )
}

@Composable
private fun PaletteRow(selected: Int, onPick: (Int) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
    ) {
        Palette.forEach { c ->
            Box(
                Modifier.size(Tok.ChipHeight).clip(CircleShape).background(Color(c))
                    .border(
                        width = if (c == selected) Tok.Space4 else Tok.BorderWidth,
                        color = if (c == selected) Tok.Accent else Tok.Border,
                        shape = CircleShape,
                    )
                    .clickable { onPick(c) }
            )
        }
    }
}

@Composable
private fun ToolButton(
    icon: ImageVector, tool: Tool, current: Tool, onPick: (Tool) -> Unit,
) {
    val active = tool == current
    Column(
        Modifier.width(Tok.Space32 * 2).clip(RoundedCornerShape(Tok.RadiusS))
            .background(if (active) Tok.Accent else Tok.Surface)
            .then(
                if (active) Modifier
                else Modifier.border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.RadiusS))
            )
            .clickable { onPick(tool) }
            .padding(horizontal = Tok.Space8, vertical = Tok.Space8),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Tok.Space4),
    ) {
        Icon(icon, contentDescription = tool.label,
            tint = if (active) Tok.OnAccent else Tok.Muted, modifier = Modifier.size(Tok.Icon))
        Text(
            tool.label, style = MaterialTheme.typography.labelSmall,
            color = if (active) Tok.OnAccent else Tok.Muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Suppress("unused")
private fun Color.toArgbInt(): Int = this.toArgb()
