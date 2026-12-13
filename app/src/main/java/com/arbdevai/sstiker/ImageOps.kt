package com.arbdevai.sstiker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File

object ImageOps {

    /** Decode gambar dari Uri dengan sampling, sisi terpanjang maks [maxSide]. */
    fun decodeUri(context: Context, uri: Uri, maxSide: Int = 1024): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        } ?: return null
        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (w / 2 >= maxSide || h / 2 >= maxSide) {
            sample *= 2; w /= 2; h /= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
    }

    fun decodeFile(file: File): Bitmap? =
        if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null

    /** Bitmap 512x512 transparan berisi [src] terpasang penuh (contain) di tengah. */
    fun fitToSticker(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(WaSpec.STICKER_PX, WaSpec.STICKER_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = minOf(
            WaSpec.STICKER_PX.toFloat() / src.width,
            WaSpec.STICKER_PX.toFloat() / src.height,
        )
        val dw = src.width * scale
        val dh = src.height * scale
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(
            src, null,
            android.graphics.RectF(
                (WaSpec.STICKER_PX - dw) / 2f, (WaSpec.STICKER_PX - dh) / 2f,
                (WaSpec.STICKER_PX + dw) / 2f, (WaSpec.STICKER_PX + dh) / 2f,
            ),
            paint,
        )
        return out
    }

    data class ExportResult(val bytes: ByteArray, val quality: Int)

    /**
     * Encode tepat 512x512 WebP <=100KB dengan loop turun kualitas.
     * Null bila bahkan kualitas terendah tidak muat (gagal jujur ke user).
     */
    fun encodeStickerWebp(bitmap512: Bitmap): ExportResult? {
        require(bitmap512.width == WaSpec.STICKER_PX && bitmap512.height == WaSpec.STICKER_PX)
        val format = if (Build.VERSION.SDK_INT >= 30) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        }
        for (q in webpQualitySteps()) {
            val bos = ByteArrayOutputStream()
            bitmap512.compress(format, q, bos)
            val bytes = bos.toByteArray()
            if (fitsStickerLimit(bytes.size)) return ExportResult(bytes, q)
        }
        return null
    }

    /**
     * Tray icon 96x96 PNG <=50KB dari bitmap stiker mana pun.
     * PNG foto bisa lewat 50KB; turunkan kedalaman warna (posterize) bertahap.
     */
    fun encodeTrayPng(src: Bitmap): ByteArray? {
        val scaled = Bitmap.createScaledBitmap(src, WaSpec.TRAY_PX, WaSpec.TRAY_PX, true)
        for (shift in listOf(0, 2, 3, 4, 5)) {
            val candidate = if (shift == 0) scaled else posterize(scaled, shift)
            val bos = ByteArrayOutputStream()
            candidate.compress(Bitmap.CompressFormat.PNG, 100, bos)
            val bytes = bos.toByteArray()
            if (bytes.size <= WaSpec.TRAY_MAX_BYTES) return bytes
        }
        return null
    }

    private fun posterize(src: Bitmap, shift: Int): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val pixels = IntArray(out.width * out.height)
        out.getPixels(pixels, 0, out.width, 0, 0, out.width, out.height)
        val mask = (0xFF shl shift) and 0xFF
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = p ushr 24
            if (a == 0) continue
            val r = ((p shr 16) and 0xFF) and mask
            val g = ((p shr 8) and 0xFF) and mask
            val b = (p and 0xFF) and mask
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        out.setPixels(pixels, 0, out.width, 0, 0, out.width, out.height)
        return out
    }

    fun encodePng(bitmap: Bitmap): ByteArray {
        val bos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, bos)
        return bos.toByteArray()
    }
}
