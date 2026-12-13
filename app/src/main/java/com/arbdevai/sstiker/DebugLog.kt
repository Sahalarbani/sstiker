package com.arbdevai.sstiker

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Log debug ringkas di filesDir/debug.log untuk diagnosis kegagalan import dll.
 * TIDAK mencatat nama file, Uri, atau isi gambar user; hanya mime, ukuran,
 * dimensi, dan kelas exception. Bisa dilihat/dibagikan dari Tentang.
 */
object DebugLog {
    private const val MAX_BYTES = 128 * 1024
    private const val KEEP_BYTES = 64 * 1024

    @Synchronized
    fun log(context: Context, tag: String, message: String) {
        try {
            val file = File(context.filesDir, "debug.log")
            if (file.exists() && file.length() > MAX_BYTES) {
                val text = file.readText()
                file.writeText(text.takeLast(KEEP_BYTES))
            }
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            file.appendText("$ts [$tag] $message\n")
        } catch (e: Exception) {
            // Log tidak boleh menjatuhkan aplikasi.
        }
    }

    fun read(context: Context): String = try {
        val file = File(context.filesDir, "debug.log")
        if (file.exists()) file.readText().takeLast(KEEP_BYTES) else ""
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
