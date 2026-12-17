package com.arbdevai.sstiker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer

/** Sebab gagal decode gambar, untuk pesan spesifik ke user. */
enum class DecodeErrorKind {
    IZIN_KEDALUWARSA, FILE_TIDAK_ADA, TERLALU_BESAR, FORMAT_TIDAK_DIDUKUNG,
    FILE_RUSAK, MEMORI_PENUH, LAINNYA,
}

/** Pesan user per sebab gagal. Murni, di-unit-test. */
fun decodeErrorMessage(kind: DecodeErrorKind, mime: String?): String = when (kind) {
    DecodeErrorKind.IZIN_KEDALUWARSA ->
        "Izin membaca gambar sudah kedaluwarsa. Pilih gambarnya sekali lagi."
    DecodeErrorKind.FILE_TIDAK_ADA ->
        "File gambar tidak ditemukan (mungkin sudah dipindah/dihapus). Pilih gambar lain."
    DecodeErrorKind.TERLALU_BESAR ->
        "File gambar terlalu besar untuk dibaca (batas ${ImageOps.MAX_IMPORT_BYTES / (1024 * 1024)} MB). " +
            "Pilih gambar yang lebih kecil."
    DecodeErrorKind.FORMAT_TIDAK_DIDUKUNG ->
        "Format gambar ${mime ?: "ini"} tidak didukung HP ini. Coba JPG, PNG, atau WebP."
    DecodeErrorKind.FILE_RUSAK ->
        "File gambar rusak atau tidak lengkap, jadi tidak bisa dibaca. Coba gambar lain."
    DecodeErrorKind.MEMORI_PENUH ->
        "Memori HP tidak cukup untuk gambar sebesar ini. Tutup aplikasi lain lalu coba lagi."
    DecodeErrorKind.LAINNYA ->
        "Gambar tidak bisa dibaca. Coba gambar lain; detailnya ada di log debug (Tentang)."
}

/** Klasifikasi exception jadi sebab gagal. Murni dari nama kelas, di-unit-test. */
fun classifyDecodeException(className: String): DecodeErrorKind = when {
    className.contains("SecurityException") -> DecodeErrorKind.IZIN_KEDALUWARSA
    className.contains("FileNotFoundException") -> DecodeErrorKind.FILE_TIDAK_ADA
    className.contains("OutOfMemoryError") -> DecodeErrorKind.MEMORI_PENUH
    else -> DecodeErrorKind.LAINNYA
}

/** Sample size pangkat dua supaya sisi terpanjang hasil <= maxSide*2. Murni. */
fun computeSampleSize(width: Int, height: Int, maxSide: Int): Int {
    if (width <= 0 || height <= 0 || maxSide <= 0) return 1
    var sample = 1
    var w = width
    var h = height
    while (w / 2 >= maxSide || h / 2 >= maxSide) {
        sample *= 2
        w /= 2
        h /= 2
        if (sample >= 1024) break
    }
    return sample
}

data class ExifTransform(val rotateDegrees: Int, val flipHorizontal: Boolean)

/** Pemetaan orientasi EXIF (1..8) ke rotasi+flip. Murni, di-unit-test. */
fun exifTransform(orientation: Int): ExifTransform = when (orientation) {
    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> ExifTransform(0, true)
    ExifInterface.ORIENTATION_ROTATE_180 -> ExifTransform(180, false)
    ExifInterface.ORIENTATION_FLIP_VERTICAL -> ExifTransform(180, true)
    ExifInterface.ORIENTATION_TRANSPOSE -> ExifTransform(90, true)
    ExifInterface.ORIENTATION_ROTATE_90 -> ExifTransform(90, false)
    ExifInterface.ORIENTATION_TRANSVERSE -> ExifTransform(270, true)
    ExifInterface.ORIENTATION_ROTATE_270 -> ExifTransform(270, false)
    else -> ExifTransform(0, false)
}

sealed interface DecodeResult {
    data class Success(val bitmap: Bitmap) : DecodeResult
    data class Failure(val kind: DecodeErrorKind, val mime: String?) : DecodeResult {
        val message: String get() = decodeErrorMessage(kind, mime)
    }
}

object ImageOps {

    /** Batas baca bytes gambar import; di atas ini ditolak jujur, bukan OOM. */
    const val MAX_IMPORT_BYTES = 32 * 1024 * 1024

    /**
     * Decode gambar dari Uri picker secara tangguh.
     *
     * Perbaikan v1.0.1 (laporan user "gambar tidak terbaca" di v1.0.0):
     * - Bytes Uri dibaca SEKALI. Versi lama membuka openInputStream dua kali
     *   (bounds lalu decode); provider tertentu (cloud/picker transcode)
     *   tidak menjamin stream kedua bisa dibuka, dan kegagalannya jadi null.
     * - BitmapFactory dulu, gagal -> fallback ImageDecoder (API 28+) yang
     *   menangani format lebih baru (HEIF/AVIF di Android yang mendukung,
     *   frame pertama GIF/WebP animasi).
     * - Orientasi EXIF diterapkan untuk jalur BitmapFactory (ImageDecoder
     *   sudah menerapkannya sendiri, jadi tidak didobel).
     * - Semua exception ditangkap dan dikembalikan sebagai sebab spesifik,
     *   dicatat ke log debug tanpa nama file/isi gambar.
     */
    fun mimeOf(context: Context, uri: Uri): String? = try {
        context.contentResolver.getType(uri)
    } catch (e: Exception) {
        null
    }

    fun decodeUriResult(context: Context, uri: Uri, maxSide: Int = 1024): DecodeResult {
        val mime = mimeOf(context, uri)
        val bytes: ByteArray = try {
            readUriBytes(context, uri)
        } catch (e: TooLargeException) {
            DebugLog.log(context, "import", "gagal mime=$mime sebab=terlalu_besar")
            return DecodeResult.Failure(DecodeErrorKind.TERLALU_BESAR, mime)
        } catch (e: Exception) {
            val kind = classifyDecodeException(e.javaClass.name)
            DebugLog.log(
                context, "import",
                "gagal baca mime=$mime exception=${e.javaClass.simpleName} sebab=$kind",
            )
            return DecodeResult.Failure(kind, mime)
        } catch (e: OutOfMemoryError) {
            DebugLog.log(context, "import", "gagal baca mime=$mime sebab=oom")
            return DecodeResult.Failure(DecodeErrorKind.MEMORI_PENUH, mime)
        }
        return decodeBytesResult(context, bytes, mime, maxSide)
    }

    /** Decode gambar statis dari bytes yang sudah dibaca sekali. */
    fun decodeBytesResult(
        context: Context, bytes: ByteArray, mime: String?, maxSide: Int = 1024,
    ): DecodeResult {
        if (bytes.isEmpty()) {
            DebugLog.log(context, "import", "gagal mime=$mime ukuran=0 sebab=file_rusak")
            return DecodeResult.Failure(DecodeErrorKind.FILE_RUSAK, mime)
        }

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val sample = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSide)

        var bitmap: Bitmap? = null
        var viaImageDecoder = false
        try {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inMutable = true
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (e: OutOfMemoryError) {
            DebugLog.log(
                context, "import",
                "oom bitmapfactory mime=$mime ukuran=${bytes.size} bounds=${bounds.outWidth}x${bounds.outHeight}",
            )
            return DecodeResult.Failure(DecodeErrorKind.MEMORI_PENUH, mime)
        } catch (e: Exception) {
            DebugLog.log(
                context, "import",
                "bitmapfactory exception=${e.javaClass.simpleName} mime=$mime ukuran=${bytes.size}",
            )
        }

        if (bitmap == null && Build.VERSION.SDK_INT >= 28) {
            try {
                val source = ImageDecoder.createSource(ByteBuffer.wrap(bytes))
                bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = true
                    decoder.setTargetSampleSize(
                        computeSampleSize(info.size.width, info.size.height, maxSide),
                    )
                }
                viaImageDecoder = bitmap != null
            } catch (e: OutOfMemoryError) {
                DebugLog.log(context, "import", "oom imagedecoder mime=$mime ukuran=${bytes.size}")
                return DecodeResult.Failure(DecodeErrorKind.MEMORI_PENUH, mime)
            } catch (e: Exception) {
                DebugLog.log(
                    context, "import",
                    "imagedecoder gagal exception=${e.javaClass.simpleName} mime=$mime " +
                        "ukuran=${bytes.size} bounds=${bounds.outWidth}x${bounds.outHeight}",
                )
            }
        }

        if (bitmap == null) {
            val kind = if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                DecodeErrorKind.FILE_RUSAK
            } else {
                DecodeErrorKind.FORMAT_TIDAK_DIDUKUNG
            }
            DebugLog.log(
                context, "import",
                "gagal decode mime=$mime ukuran=${bytes.size} " +
                    "bounds=${bounds.outWidth}x${bounds.outHeight} sebab=$kind",
            )
            return DecodeResult.Failure(kind, mime)
        }

        var result = bitmap
        if (!viaImageDecoder) {
            result = applyExifOrientation(bytes, result)
        }
        result = downscaleTo(result, maxSide)
        if (result.config != Bitmap.Config.ARGB_8888 || !result.isMutable) {
            result = result.copy(Bitmap.Config.ARGB_8888, true) ?: result
        }
        DebugLog.log(
            context, "import",
            "ok mime=$mime ukuran=${bytes.size} bounds=${bounds.outWidth}x${bounds.outHeight} " +
                "hasil=${result.width}x${result.height} decoder=${if (viaImageDecoder) "image" else "factory"}",
        )
        return DecodeResult.Success(result)
    }

    /** Kompatibilitas pemanggil lama; pemanggil baru pakai [decodeUriResult]. */
    fun decodeUri(context: Context, uri: Uri, maxSide: Int = 1024): Bitmap? =
        (decodeUriResult(context, uri, maxSide) as? DecodeResult.Success)?.bitmap

    class TooLargeException : IOException("terlalu besar")

    /** Baca bytes Uri sekali dengan batas [MAX_IMPORT_BYTES]. */
    fun readUriBytes(context: Context, uri: Uri): ByteArray {
        val input = context.contentResolver.openInputStream(uri)
            ?: throw FileNotFoundException("stream null")
        input.use {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_IMPORT_BYTES) throw TooLargeException()
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }

    private fun applyExifOrientation(bytes: ByteArray, bitmap: Bitmap): Bitmap {
        val orientation = try {
            ExifInterface(ByteArrayInputStream(bytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (e: Exception) {
            return bitmap
        }
        val t = exifTransform(orientation)
        if (t.rotateDegrees == 0 && !t.flipHorizontal) return bitmap
        val matrix = Matrix()
        if (t.flipHorizontal) matrix.postScale(-1f, 1f)
        if (t.rotateDegrees != 0) matrix.postRotate(t.rotateDegrees.toFloat())
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        } catch (e: OutOfMemoryError) {
            bitmap
        }
    }

    private fun downscaleTo(bitmap: Bitmap, maxSide: Int): Bitmap {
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

    /** Decode file lokal dengan sampling (thumbnail tidak memuat 512 penuh). */
    fun decodeFile(file: File, maxSide: Int = 512): Bitmap? {
        if (!file.exists() || file.length() == 0L) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, maxSide)
                inMutable = true
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, opts)
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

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

    /** Bitmap 512x512, [src] menutupi penuh (cover, tengah dipotong). */
    fun fitToStickerCover(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(WaSpec.STICKER_PX, WaSpec.STICKER_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val scale = maxOf(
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

    /** Encode satu frame 512x512 jadi WebP statis lossy (untuk mux animasi). */
    fun encodeStaticWebpBytes(bitmap512: Bitmap, quality: Int): ByteArray? {
        val format = if (Build.VERSION.SDK_INT >= 30) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        }
        val bos = ByteArrayOutputStream()
        if (!bitmap512.compress(format, quality, bos)) return null
        return bos.toByteArray().takeIf { it.isNotEmpty() }
    }

    data class ExportResult(val bytes: ByteArray, val quality: Int)

    /**
     * Encode tepat 512x512 WebP <=99.000 byte (target aman, batas WA 100.000)
     * dengan loop turun kualitas.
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
            if (!bitmap512.compress(format, q, bos)) continue
            val bytes = bos.toByteArray()
            if (fitsStickerLimit(bytes.size)) return ExportResult(bytes, q)
        }
        return null
    }

    /**
     * Tray icon 96x96 PNG <=49.000 byte (target aman, batas WA 50.000)
     * dari bitmap stiker mana pun. PNG foto bisa lewat batas; turunkan
     * kedalaman warna (posterize) bertahap.
     */
    fun encodeTrayPng(src: Bitmap): ByteArray? {
        val scaled = Bitmap.createScaledBitmap(src, WaSpec.TRAY_PX, WaSpec.TRAY_PX, true)
        for (shift in listOf(0, 2, 3, 4, 5)) {
            val candidate = if (shift == 0) scaled else posterize(scaled, shift)
            val bos = ByteArrayOutputStream()
            if (!candidate.compress(Bitmap.CompressFormat.PNG, 100, bos)) continue
            val bytes = bos.toByteArray()
            if (bytes.size <= WaSpec.TRAY_ENCODE_MAX_BYTES) return bytes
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
