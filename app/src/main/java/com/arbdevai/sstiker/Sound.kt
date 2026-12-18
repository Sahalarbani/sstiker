package com.arbdevai.sstiker

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.io.File

data class SoundInfo(val extension: String, val sizeBytes: Long, val durationMs: Long)

/**
 * Validasi suara murni dari metadata: null = lolos. Di-unit-test.
 * [maxBytes] default batas resmi WA (256.000 byte, koreksi v1.3.7)
 * untuk validasi sebelum Tambah; suara hasil encode/konversi memakai
 * target aman 255.000 byte supaya tidak mepet batas.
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
     * Import file audio: salin terbatas ke tmp, cek durasi <=10 detik,
     * lalu SELALU konversi ke Ogg Opus mono 48 kHz (v1.3.7; format
     * sumber boleh m4a/AAC/opus/mp3/dst yang decoder HP bisa baca).
     * API 26-28 tanpa encoder Opus: fallback jujur hanya menerima
     * .opus/.m4a yang ekstensinya cocok format asli + magic bytes,
     * <=256.000 byte. Sukses: file final sound_<stickerId>.<ext>,
     * file format lain dibuang. Gagal: IllegalStateException jujur,
     * suara lama tidak disentuh sebelum hasil konversi lolos validasi.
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
        if (durationMs <= 0) {
            throw IllegalStateException("Durasi suara tidak terbaca; file mungkin rusak.")
        }
        if (durationMs > WaSpec.SOUND_MAX_MS) {
            throw IllegalStateException(
                "Suara ${(durationMs + 999) / 1000} detik, batas WhatsApp 10 detik. " +
                    "Potong dulu suaranya, lalu import lagi."
            )
        }
        destDir.mkdirs()
        val sourceTmp = File(destDir, "sound_${stickerId}_import.tmp")
        // Salin terbatas: file raksasa tidak boleh memenuhi penyimpanan
        // sebelum sempat divalidasi (sumber konversi boleh lebih besar
        // dari batas hasil 256.000 byte, tapi tetap dibatasi wajar).
        val copyCap = 16L * 1024 * 1024
        val input = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("File audio tidak bisa dibuka.")
        try {
            input.use { stream ->
                sourceTmp.outputStream().use { output ->
                    val buffer = ByteArray(32 * 1024)
                    var total = 0L
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > copyCap) {
                            throw IllegalStateException(
                                "File suara sumber lebih dari 16 MB; " +
                                    "potong/kompres dulu sebelum import."
                            )
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (sourceTmp.length() <= 0) {
                throw IllegalStateException("File suara kosong.")
            }
            if (opusEncoderAvailable(Build.VERSION.SDK_INT)) {
                val opusTmp = File(destDir, "sound_${stickerId}.opus.convert.tmp")
                try {
                    val info = OpusSoundOps.convertFileToOpus(context, sourceTmp, opusTmp)
                    val dest = File(destDir, "sound_$stickerId.opus")
                    if (dest.exists()) dest.delete()
                    if (!opusTmp.renameTo(dest)) {
                        opusTmp.copyTo(dest, overwrite = true)
                        opusTmp.delete()
                    }
                    File(destDir, "sound_$stickerId.m4a").delete()
                    DebugLog.log(
                        context, "suara",
                        "import ok formatSumber=${mime ?: ext} hasil=opus " +
                            "ukuran=${dest.length()} durasiMs=${info.durationMs}",
                    )
                    return SoundInfo("opus", dest.length(), info.durationMs)
                } finally {
                    opusTmp.delete()
                }
            }
            // Fallback API 26-28: tanpa encoder Opus, hanya terima file
            // yang sudah .opus/.m4a sah apa adanya.
            val formatOk = when (ext) {
                "opus" -> mime == "audio/ogg" || mime == "audio/opus" ||
                    mime == "application/ogg"
                "m4a" -> mime == "audio/mp4" || mime == "audio/m4a" ||
                    mime == "audio/x-m4a"
                else -> false
            }
            if (!formatOk) {
                throw IllegalStateException(
                    "Di Android versi ini suara import harus .opus atau .m4a " +
                        "yang ekstensinya sama dengan format aslinya " +
                        "(${mime ?: "tidak dikenal"}). Konversi otomatis ke Opus " +
                        "butuh Android 10 ke atas."
                )
            }
            val magic = soundMagic(OpusSoundOps.readHeader(sourceTmp))
            val magicOk = (ext == "opus" && magic == SoundMagic.OGG_OPUS) ||
                (ext == "m4a" && magic == SoundMagic.MP4_FTYP)
            if (!magicOk) {
                throw IllegalStateException(
                    "Ekstensi .$ext tidak sama dengan isi file aslinya. " +
                        "WhatsApp menolak yang begitu."
                )
            }
            val error = validateSound(ext, sourceTmp.length(), durationMs)
            if (error != null) throw IllegalStateException(error)
            val dest = File(destDir, "sound_$stickerId.$ext")
            listOf("opus", "m4a").forEach { e ->
                if (e != ext) File(destDir, "sound_$stickerId.$e").delete()
            }
            if (dest.exists()) dest.delete()
            if (!sourceTmp.renameTo(dest)) {
                sourceTmp.copyTo(dest, overwrite = true)
            }
            DebugLog.log(
                context, "suara",
                "import ok fallback_api${Build.VERSION.SDK_INT} hasil=$ext " +
                    "ukuran=${dest.length()} durasiMs=$durationMs",
            )
            return SoundInfo(ext, dest.length(), durationMs)
        } finally {
            sourceTmp.delete()
        }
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
            val magic = soundMagic(OpusSoundOps.readHeader(file))
            val magicOk = (ext == "opus" && magic == SoundMagic.OGG_OPUS) ||
                (ext == "m4a" && magic == SoundMagic.MP4_FTYP)
            if (!magicOk ||
                validateSound(ext, file.length(), durationMs) != null
            ) {
                null
            } else {
                SoundInfo(ext, file.length(), durationMs)
            }
        } catch (e: Exception) {
            null
        } finally {
            retriever.release()
        }
    }
}
