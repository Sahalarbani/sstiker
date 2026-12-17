package com.arbdevai.sstiker

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Maks baris log debug yang disimpan (pangkas otomatis, yang lama dibuang). */
const val DEBUG_LOG_MAX_LINES = 200

/** Maks ukuran log debug yang disimpan, dalam byte UTF-8. */
const val DEBUG_LOG_MAX_BYTES = 64 * 1024

/**
 * Pangkas teks log ke [maxLines] baris terakhir dan maks [maxBytes] byte,
 * selalu di batas baris (tidak memotong baris di tengah). Murni, di-unit-test.
 */
fun trimDebugLog(
    text: String,
    maxLines: Int = DEBUG_LOG_MAX_LINES,
    maxBytes: Int = DEBUG_LOG_MAX_BYTES,
): String {
    if (text.isEmpty()) return text
    val lines = text.split("\n").dropLastWhile { it.isEmpty() }
    var kept = if (lines.size > maxLines) lines.takeLast(maxLines) else lines
    while (kept.size > 1 &&
        kept.joinToString("\n").toByteArray(Charsets.UTF_8).size > maxBytes
    ) {
        kept = kept.drop(1)
    }
    var out = kept.joinToString("\n")
    // Satu baris raksasa sendirian: potong ekornya supaya tetap di batas.
    if (out.toByteArray(Charsets.UTF_8).size > maxBytes) {
        out = out.takeLast(maxBytes)
    }
    return if (out.isEmpty()) out else out + "\n"
}

/**
 * Log debug ringkas di filesDir/debug.log untuk diagnosis kegagalan import,
 * tambah ke WhatsApp, perkecil stiker, dll. TIDAK mencatat nama file, Uri,
 * atau isi gambar user; hanya format, ukuran byte, batas, dan sebab gagal.
 * Dipangkas otomatis ke maks [DEBUG_LOG_MAX_LINES] baris / 64 KB terakhir
 * setiap menulis, dan bisa dibersihkan manual dari Tentang (Bersihkan log).
 */
object DebugLog {

    @Synchronized
    fun log(context: Context, tag: String, message: String) {
        try {
            val file = File(context.filesDir, "debug.log")
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val existing = if (file.exists()) file.readText() else ""
            file.writeText(trimDebugLog(existing + "$ts [$tag] $message\n"))
        } catch (e: Exception) {
            // Log tidak boleh menjatuhkan aplikasi.
        }
    }

    fun read(context: Context): String = try {
        val file = File(context.filesDir, "debug.log")
        if (file.exists()) trimDebugLog(file.readText()) else ""
    } catch (e: Exception) {
        ""
    }

    fun clear(context: Context) {
        try {
            File(context.filesDir, "debug.log").delete()
        } catch (e: Exception) {
            // abaikan
        }
    }
}
