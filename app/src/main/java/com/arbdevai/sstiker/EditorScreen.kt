package com.arbdevai.sstiker

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/** Render komposit editor ke bitmap 512x512 final. */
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

@Composable
fun EditorScreen(
    initial: Bitmap,
    title: String,
    onBack: () -> Unit,
    onSave: (Bitmap) -> Unit,
) {
    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var scale by remember { mutableFloatStateOf(1f) }
    var rotation by remember { mutableFloatStateOf(0f) }
    var saving by remember { mutableStateOf(false) }
    val image = remember(initial) { initial.asImageBitmap() }

    Column(
        Modifier.fillMaxSize().background(Tok.Bg).padding(Tok.Margin),
        verticalArrangement = Arrangement.spacedBy(Tok.Gap),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Kembali", tint = Tok.Text)
            }
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { offsetX = 0f; offsetY = 0f; scale = 1f; rotation = 0f }) {
                Icon(Icons.Filled.RestartAlt, contentDescription = "Reset posisi", tint = Tok.Muted)
            }
        }
        Text(
            "Geser, cubit untuk zoom, putar dengan dua jari.",
            style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
        )
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(Tok.RadiusS))
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, rot ->
                        val factor = WaSpec.STICKER_PX / size.width.toFloat()
                        offsetX += pan.x * factor
                        offsetY += pan.y * factor
                        scale = (scale * zoom).coerceIn(0.1f, 6f)
                        rotation += rot
                    }
                }
        ) {
            Checkerboard(Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize()) {
                val f = size.width / WaSpec.STICKER_PX
                withTransformHelper(offsetX * f, offsetY * f, scale, rotation, size.width / 2f, size.height / 2f) {
                    drawImage(
                        image = image,
                        dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt(), size.height.toInt()),
                    )
                }
                drawRect(color = Tok.Outline, style = Stroke(width = 1f))
            }
        }
        Button(
            onClick = {
                if (!saving) {
                    saving = true
                    onSave(renderEditorBitmap(initial, offsetX, offsetY, scale, rotation))
                }
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Tok.Accent, contentColor = Tok.OnAccent),
            shape = RoundedCornerShape(Tok.RadiusS),
        ) {
            Icon(Icons.Filled.Check, contentDescription = null)
            Text("  Simpan stiker", style = MaterialTheme.typography.titleSmall)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.withTransformHelper(
    tx: Float, ty: Float, scale: Float, rotationDeg: Float, cx: Float, cy: Float,
    block: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit,
) {
    drawContext.canvas.save()
    drawContext.canvas.translate(cx + tx, cy + ty)
    drawContext.canvas.rotate(rotationDeg)
    drawContext.canvas.scale(scale, scale)
    drawContext.canvas.translate(-cx, -cy)
    block()
    drawContext.canvas.restore()
}
