package com.arbdevai.sstiker

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class LayerType { TEXT, IMAGE, SHAPE }
enum class ShapeKind { CIRCLE, ROUNDED, STAR, HEART }
enum class FontKind { SANS, SERIF, MONO, CURSIVE }

class Layer(
    val id: String = newId(),
    val type: LayerType,
    var text: String = "",
    var bitmap: Bitmap? = null,
    var shape: ShapeKind = ShapeKind.CIRCLE,
    var x: Float = 256f,
    var y: Float = 256f,
    var scale: Float = 1f,
    var rotation: Float = 0f,
    var color: Int = 0xFFFFFFFF.toInt(),
    var strokeColor: Int = 0xFF000000.toInt(),
    var strokeWidth: Float = 6f,
    var textSize: Float = 64f,
    var bold: Boolean = true,
    var font: FontKind = FontKind.SANS,
    var pill: Boolean = false,
    var pillColor: Int = 0xFF25D366.toInt(),
) {
    fun copyLayer(): Layer = Layer(
        id, type, text, bitmap, shape, x, y, scale, rotation, color,
        strokeColor, strokeWidth, textSize, bold, font, pill, pillColor,
    )

    fun label(): String = when (type) {
        LayerType.TEXT -> text.take(10).ifBlank { "Teks" }
        LayerType.IMAGE -> "Tempelan"
        LayerType.SHAPE -> when (shape) {
            ShapeKind.CIRCLE -> "Lingkaran"
            ShapeKind.ROUNDED -> "Kotak"
            ShapeKind.STAR -> "Bintang"
            ShapeKind.HEART -> "Hati"
        }
    }
}

object EditorEngine {

    fun typeface(font: FontKind, bold: Boolean): Typeface {
        val base = when (font) {
            FontKind.SANS -> Typeface.SANS_SERIF
            FontKind.SERIF -> Typeface.SERIF
            FontKind.MONO -> Typeface.MONOSPACE
            FontKind.CURSIVE -> Typeface.create("cursive", Typeface.NORMAL)
        }
        return if (bold) Typeface.create(base, Typeface.BOLD) else base
    }

    fun shapePath(kind: ShapeKind, cx: Float, cy: Float, radius: Float): Path {
        val path = Path()
        when (kind) {
            ShapeKind.CIRCLE -> path.addCircle(cx, cy, radius, Path.Direction.CW)
            ShapeKind.ROUNDED -> path.addRoundRect(
                RectF(cx - radius, cy - radius, cx + radius, cy + radius),
                radius * 0.35f, radius * 0.35f, Path.Direction.CW,
            )
            ShapeKind.STAR -> {
                for (i in 0 until 10) {
                    val r = if (i % 2 == 0) radius else radius * 0.45f
                    val a = -PI / 2 + i * PI / 5
                    val px = cx + (r * cos(a)).toFloat()
                    val py = cy + (r * sin(a)).toFloat()
                    if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                }
                path.close()
            }
            ShapeKind.HEART -> {
                val r = radius
                path.moveTo(cx, cy + r * 0.85f)
                path.cubicTo(cx - r * 1.3f, cy + r * 0.1f, cx - r * 0.75f, cy - r, cx, cy - r * 0.35f)
                path.cubicTo(cx + r * 0.75f, cy - r, cx + r * 1.3f, cy + r * 0.1f, cx, cy + r * 0.85f)
                path.close()
            }
        }
        return path
    }

    /** Gambar satu layer ke canvas koordinat 512. */
    fun drawLayer(canvas: Canvas, layer: Layer) {
        canvas.save()
        canvas.translate(layer.x, layer.y)
        canvas.rotate(layer.rotation)
        canvas.scale(layer.scale, layer.scale)
        when (layer.type) {
            LayerType.IMAGE -> layer.bitmap?.let { bmp ->
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(
                    bmp, null,
                    RectF(-bmp.width / 2f, -bmp.height / 2f, bmp.width / 2f, bmp.height / 2f),
                    paint,
                )
            }
            LayerType.SHAPE -> {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = layer.color }
                canvas.drawPath(shapePath(layer.shape, 0f, 0f, 110f), paint)
            }
            LayerType.TEXT -> drawText(canvas, layer)
        }
        canvas.restore()
    }

    private fun drawText(canvas: Canvas, layer: Layer) {
        val lines = layer.text.ifBlank { "Teks" }.split("\n")
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = layer.color
            textSize = layer.textSize
            typeface = typeface(layer.font, layer.bold)
            textAlign = Paint.Align.CENTER
        }
        val lineHeight = layer.textSize * 1.15f
        val maxWidth = lines.maxOf { fill.measureText(it) }
        val totalHeight = lineHeight * lines.size
        if (layer.pill) {
            val padX = layer.textSize * 0.45f
            val padY = layer.textSize * 0.28f
            val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = layer.pillColor }
            canvas.drawRoundRect(
                RectF(
                    -maxWidth / 2f - padX, -totalHeight / 2f - padY,
                    maxWidth / 2f + padX, totalHeight / 2f + padY,
                ),
                layer.textSize * 0.5f, layer.textSize * 0.5f, pillPaint,
            )
        }
        val fm = fill.fontMetrics
        var baseline = -totalHeight / 2f - fm.ascent - (lineHeight + fm.ascent + fm.descent) / 2f + lineHeight / 2f
        // Sederhanakan: baseline baris pertama dari tengah blok teks.
        baseline = -totalHeight / 2f + lineHeight * 0.82f
        for (line in lines) {
            if (layer.strokeWidth > 0f) {
                val stroke = Paint(fill).apply {
                    color = layer.strokeColor
                    style = Paint.Style.STROKE
                    strokeWidth = layer.strokeWidth
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawText(line, 0f, baseline, stroke)
            }
            canvas.drawText(line, 0f, baseline, fill)
            baseline += lineHeight
        }
    }

    /** Perkiraan kotak layer untuk garis seleksi (koordinat 512, tanpa rotasi). */
    fun layerBounds(layer: Layer): RectF {
        val half = when (layer.type) {
            LayerType.IMAGE -> {
                val b = layer.bitmap
                if (b == null) 100f else maxOf(b.width, b.height) / 2f
            }
            LayerType.SHAPE -> 115f
            LayerType.TEXT -> {
                val paint = Paint().apply {
                    textSize = layer.textSize
                    typeface = typeface(layer.font, layer.bold)
                }
                val lines = layer.text.ifBlank { "Teks" }.split("\n")
                maxOf(lines.maxOf { paint.measureText(it) } / 2f, lines.size * layer.textSize * 0.6f)
            }
        } * layer.scale
        return RectF(layer.x - half, layer.y - half, layer.x + half, layer.y + half)
    }

    /** Tongkat ajaib: hapus area terhubung yang mirip warna titik sentuh. */
    fun floodErase(base: Bitmap, startX: Int, startY: Int, tolerance: Int): Bitmap {
        val w = base.width
        val h = base.height
        val pixels = IntArray(w * h)
        base.getPixels(pixels, 0, w, 0, 0, w, h)
        val mask = floodFillMask(pixels, w, h, startX, startY, tolerance)
        for (i in pixels.indices) if (mask[i]) pixels[i] = 0
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * Garis luar dari alpha mask: siluet warna digeser melingkar sejauh
     * ketebalan, isi diskalakan sedikit supaya outline tidak kepotong tepi.
     */
    fun outline(base: Bitmap, thickness: Float, color: Int): Bitmap {
        val size = WaSpec.STICKER_PX
        val silhouette = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val sCanvas = Canvas(silhouette)
        val alphaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        }
        sCanvas.drawBitmap(base, 0f, 0f, null)
        sCanvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), alphaPaint)

        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val fit = (size - thickness * 2f) / size
        canvas.save()
        canvas.translate(size / 2f, size / 2f)
        canvas.scale(fit, fit)
        canvas.translate(-size / 2f, -size / 2f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val steps = 36
        for (ring in listOf(thickness, thickness * 0.66f, thickness * 0.33f)) {
            if (ring <= 0f) continue
            for (i in 0 until steps) {
                val a = 2 * PI * i / steps
                canvas.drawBitmap(
                    silhouette,
                    (ring * cos(a)).toFloat(), (ring * sin(a)).toFloat(), paint,
                )
            }
        }
        canvas.drawBitmap(base, 0f, 0f, paint)
        canvas.restore()
        silhouette.recycle()
        return out
    }

    /** Potong gambar mengikuti bentuk (mask). */
    fun shapeMask(base: Bitmap, kind: ShapeKind, inset: Float = 16f): Bitmap {
        val size = WaSpec.STICKER_PX
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.clipPath(shapePath(kind, size / 2f, size / 2f, size / 2f - inset))
        canvas.drawBitmap(base, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return out
    }

    fun applyColorMatrix(base: Bitmap, matrix: ColorMatrix): Bitmap {
        val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(matrix)
        }
        canvas.drawBitmap(base, 0f, 0f, paint)
        return out
    }

    /** Matriks kecerahan(-100..100)/kontras(0..2)/saturasi(0..2). */
    fun adjustMatrix(brightness: Float, contrast: Float, saturation: Float): ColorMatrix {
        val sat = ColorMatrix().apply { setSaturation(saturation) }
        val t = (1f - contrast) * 127.5f + brightness
        val bc = ColorMatrix(
            floatArrayOf(
                contrast, 0f, 0f, 0f, t,
                0f, contrast, 0f, 0f, t,
                0f, 0f, contrast, 0f, t,
                0f, 0f, 0f, 1f, 0f,
            )
        )
        bc.postConcat(sat)
        return bc
    }

    fun presetMatrix(name: String): ColorMatrix = when (name) {
        "bw" -> ColorMatrix().apply { setSaturation(0f) }
        "sepia" -> ColorMatrix(
            floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )
        )
        "invert" -> ColorMatrix(
            floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f,
            )
        )
        else -> ColorMatrix()
    }

    fun flip(base: Bitmap, horizontal: Boolean): Bitmap {
        val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.translate(base.width / 2f, base.height / 2f)
        canvas.scale(if (horizontal) -1f else 1f, if (horizontal) 1f else -1f)
        canvas.translate(-base.width / 2f, -base.height / 2f)
        canvas.drawBitmap(base, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    fun rotate90(base: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(base.width, base.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.translate(base.width / 2f, base.height / 2f)
        canvas.rotate(90f)
        canvas.translate(-base.width / 2f, -base.height / 2f)
        canvas.drawBitmap(base, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
}
