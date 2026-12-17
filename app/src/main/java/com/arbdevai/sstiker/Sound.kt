package com.arbdevai.sstiker

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

data class SoundInfo(val extension: String, val sizeBytes: Long, val durationMs: Long)

/**
 * Validasi suara murni dari metadata: null = lolos. Di-unit-test.
 * [maxBytes] default batas resmi WA (1.000.000 byte) untuk file impor
 * dan validasi sebelum Tambah; suara hasil encode video memakai target
 * aman 999.000 byte supaya tidak mepet batas.
 */
fun validateSound(
    extension: String, sizeBytes: Long, durationMs: Long,
    maxBytes: Int = WaSpec.SOUND_MAX_BYTES,
): String? {
    if (extension != "opus" && extension != "m4a") {
        return "Format harus .opus atau .m4a (yang dipilih .$extension)."
    }
    if (sizeBytes <= 0) return "File suara kosong."
    if (sizeBytes > maxBytes) {
        return "Suara $sizeBytes byte, batas WhatsApp ${WaSpec.SOUND_MAX_BYTES} byte."
    }
    if (durationMs <= 0) return "Durasi suara tidak terbaca; file mungkin rusak."
    if (durationMs > WaSpec.SOUND_MAX_MS) {
        return "Suara ${(durationMs + 999) / 1000} detik, batas WhatsApp 10 detik."
    }
    return null
}

object SoundOps {

    fun displayName(context: Context, uri: Uri): String {
        try {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) return cursor.getString(idx) ?: ""
        }
        } catch (e: Exception) {
            // nama tidak terbaca; ekstensi akan kosong dan ditolak jujur
        }
        return uri.lastPathSegment ?: ""
    }

    /**
     * Import file audio: cek ekstensi = format asli (mime dari retriever),
     * ukuran <=1.000.000 byte, durasi <=10 detik. Sukses: file tersalin ke [destDir]
     * sebagai sound_<stickerId>.<ext>. Gagal: IllegalStateException jujur.
     */
    fun importSound(context: Context, uri: Uri, destDir: File, stickerId: String): SoundInfo {
        val name = displayName(context, uri)
        val ext = name.substringAfterLast('.', "").lowercase()
        val retriever = MediaMetadataRetriever()
        val durationMs: Long
        val mime: String?
        try {
            retriever.setDataSource(context, uri)
            durationMs = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
            mime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
        } catch (e: Exception) {
            throw IllegalStateException("File audio tidak bisa dibaca: ${e.message}")
        } finally {
            retriever.release()
        }
        // Ekstensi wajib sama dengan format aslinya (aturan resmi WhatsApp).
        val formatOk = when (ext) {
            "opus" -> mime == "audio/ogg" || mime == "audio/opus" || mime == "application/ogg"
            "m4a" -> mime == "audio/mp4" || mime == "audio/m4a" || mime == "audio/x-m4a"
            else -> false
        }
        if (!formatOk) {
            throw IllegalStateException(
                "Ekstensi .$ext tidak sama dengan format aslinya (${mime ?: "tidak dikenal"}). " +
                    "WhatsApp menolak yang begitu."
            )
        }
        destDir.mkdirs()
        val tmp = File(destDir, "sound_${stickerId}_tmp.$ext")
        // Salin terbatas: file raksasa tidak boleh memenuhi penyimpanan
        // sebelum sempat divalidasi ukurannya.
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("File audio tidak bisa dibuka.")
        input.use { stream ->
            tmp.outputStream().use { output ->
                val buffer = ByteArray(32 * 1024)
                var total = 0L
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > WaSpec.SOUND_MAX_BYTES) {
                        tmp.delete()
                        throw IllegalStateException(
                            "Suara lebih dari ${WaSpec.SOUND_MAX_BYTES} byte, batas WhatsApp ${WaSpec.SOUND_MAX_BYTES} byte."
                        )
                    }
                    output.write(buffer, 0, read)
                }
            }
        }
        val error = validateSound(ext, tmp.length(), durationMs)
        if (error != null) {
            tmp.delete()
            throw IllegalStateException(error)
        }
        val dest = File(destDir, "sound_$stickerId.$ext")
        // Hapus suara lama format lain supaya tidak ada file yatim.
        listOf("opus", "m4a").forEach { e ->
            if (e != ext) File(destDir, "sound_$stickerId.$e").delete()
        }
        if (dest.exists()) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        return SoundInfo(ext, dest.length(), durationMs)
    }

    /** Durasi file audio apa adanya (0 = tidak terbaca), tanpa validasi. */
    fun probeDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
        } catch (e: Exception) {
            0L
        } finally {
            retriever.release()
        }
    }

    fun probeFile(file: File): SoundInfo? {
        val ext = file.extension.lowercase()
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION
            )?.toLongOrNull() ?: 0L
            if (validateSound(ext, file.length(), durationMs) != null) null
            else SoundInfo(ext, file.length(), durationMs)
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }
}
