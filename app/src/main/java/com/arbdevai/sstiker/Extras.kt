package com.arbdevai.sstiker

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.BreakIterator

/** Pecah tag emoji: pisah spasi, atau per grafem bila tanpa spasi. Maks 3. */
fun parseEmojiTags(raw: String): List<String> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return emptyList()
    val bySpace = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (bySpace.size > 1) return bySpace.take(WaSpec.EMOJI_MAX)
    val iterator = BreakIterator.getCharacterInstance()
    iterator.setText(trimmed)
    val out = mutableListOf<String>()
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE && out.size < WaSpec.EMOJI_MAX) {
        out.add(trimmed.substring(start, end))
        start = end
        end = iterator.next()
    }
    return out
}

@Composable
fun EmojiTagDialog(
    initial: List<String>,
    onDismiss: () -> Unit,
    onSave: (List<String>) -> Unit,
) {
    var text by remember { mutableStateOf(initial.joinToString(" ")) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(Tok.Radius),
        title = {
            Text(
                "Tag emoji",
                style = MaterialTheme.typography.titleMedium, color = Tok.Text,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                Text(
                    "Maksimal ${WaSpec.EMOJI_MAX} emoji. Tag ini membantu stiker ditemukan " +
                        "lewat pencarian emoji di WhatsApp.",
                    style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                )
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    label = { Text("Emoji, pisahkan spasi") },
                    shape = RoundedCornerShape(Tok.RadiusS),
                    colors = extrasFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            PrimaryButton(
                text = "Simpan",
                height = Tok.ButtonHeightS,
                onClick = { onSave(parseEmojiTags(text)) },
            )
        },
        dismissButton = {
            NeutralButton(text = "Batal", height = Tok.ButtonHeightS, onClick = onDismiss)
        },
        containerColor = Tok.Surface,
    )
}

@Composable
fun SoundDialog(
    pack: StickerPack,
    sticker: StickerItem,
    store: PackStore,
    onChanged: (StickerItem) -> Unit,
    onDismiss: () -> Unit,
    toast: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var current by remember(sticker.id) { mutableStateOf(sticker) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var recordFile by remember { mutableStateOf<File?>(null) }
    var recordSeconds by remember { mutableIntStateOf(0) }
    var recording by remember { mutableStateOf(false) }
    var converting by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            player?.release()
            try { recorder?.stop() } catch (e: Exception) { /* sudah berhenti */ }
            recorder?.release()
        }
    }

    fun stopPlayer() {
        try {
            player?.stop()
        } catch (e: Exception) {
            // Player belum siap/sudah berhenti; release tetap jalan.
        }
        player?.release(); player = null
    }

    // Pindah aplikasi/kunci layar: pratinjau suara berhenti dan
    // tidak lanjut sendiri (v1.3.9, pola sama editor animasi).
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { stopPlayer() }

    fun applySound(info: SoundInfo) {
        val updated = current.copy(
            soundFileName = "sound_${current.id}.${info.extension}",
            soundSizeBytes = info.sizeBytes,
            soundDurationMs = info.durationMs,
        )
        current = updated
        onChanged(updated)
    }

    val importPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                converting = true
                try {
                    val info = withContext(Dispatchers.IO) {
                        SoundOps.importSound(context, uri, store.packDir(pack.id), current.id)
                    }
                    applySound(info)
                    toast("Suara terpasang (Opus mono): ${formatBytes(info.sizeBytes)}, " +
                        "${(info.durationMs + 999) / 1000} detik.")
                } catch (e: Exception) {
                    toast(e.message ?: "Import suara gagal.")
                } finally {
                    converting = false
                }
            }
        }
    }

    fun startRecording() {
        val dir = store.packDir(pack.id).apply { mkdirs() }
        val file = File(dir, "sound_${current.id}_rec.m4a")
        try {
            @Suppress("DEPRECATION")
            val rec = MediaRecorder().apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(64_000)
                setAudioSamplingRate(44_100)
                setAudioChannels(1)
                setMaxDuration(WaSpec.SOUND_MAX_MS.toInt())
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            recorder = rec
            recordFile = file
            recording = true
            recordSeconds = 0
            scope.launch {
                while (recording && recordSeconds < 10) {
                    delay(1000)
                    if (recording) recordSeconds++
                }
                if (recording) stopRecording(context, store, pack, current,
                    recorder, recordFile, { recorder = null; recording = false },
                    { applySound(it) }, toast, scope) { converting = it }
            }
        } catch (e: Exception) {
            toast("Rekam gagal: ${e.message}")
        }
    }

    val micPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startRecording()
        else toast("Izin mikrofon ditolak; rekam suara tidak bisa jalan.")
    }

    AlertDialog(
        onDismissRequest = { stopPlayer(); onDismiss() },
        shape = RoundedCornerShape(Tok.Radius),
        title = {
            Text(
                "Suara stiker",
                style = MaterialTheme.typography.titleMedium, color = Tok.Text,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                Text(
                    "Opsional. Suara selalu disimpan sebagai .opus mono 48 kHz " +
                        "(maks ${WaSpec.SOUND_MAX_BYTES} byte dan 10 detik); file " +
                        "import format lain dan rekaman diubah otomatis ke Opus. " +
                        "Suara paket Sstiker sudah terbukti bunyi di WhatsApp " +
                        "2.26.48.78; penerima butuh WhatsApp ${WaSpec.SOUND_MIN_WA} " +
                        "ke atas untuk mendengarnya, versi lebih lama mengabaikan " +
                        "suaranya (paketnya tetap masuk).",
                    style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                )
                if (converting) {
                    Text(
                        "Mengubah suara ke Opus mono 48 kHz...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Tok.Text,
                    )
                }
                val soundName = current.soundFileName
                if (soundName != null) {
                    Text(
                        "Terpasang: $soundName - ${formatBytes(current.soundSizeBytes)} - " +
                            "${(current.soundDurationMs + 999) / 1000} detik",
                        style = MaterialTheme.typography.bodyMedium, color = Tok.Text,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                        NeutralButton(
                            text = "Putar",
                            enabled = !converting && !recording,
                            icon = Icons.Filled.PlayArrow,
                            height = Tok.ButtonHeightS,
                            onClick = {
                                stopPlayer()
                                try {
                                    player = MediaPlayer().apply {
                                        setDataSource(
                                            store.stickerFile(pack.id, soundName).absolutePath
                                        )
                                        prepare()
                                        start()
                                    }
                                } catch (e: Exception) {
                                    toast("Pratinjau gagal: ${e.message}")
                                }
                            },
                        )
                        NeutralButton(
                            text = "Hapus",
                            icon = Icons.Filled.Delete,
                            height = Tok.ButtonHeightS,
                            contentColor = Tok.Danger,
                            onClick = {
                                stopPlayer()
                                store.stickerFile(pack.id, soundName).delete()
                                val updated = current.copy(
                                    soundFileName = null, soundSizeBytes = 0, soundDurationMs = 0,
                                )
                                current = updated
                                onChanged(updated)
                                toast("Suara dihapus.")
                            },
                        )
                    }
                } else {
                    Text("Belum ada suara.", style = MaterialTheme.typography.bodyMedium,
                        color = Tok.Muted)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                    NeutralButton(
                        text = "Import",
                        icon = Icons.Filled.UploadFile,
                        height = Tok.ButtonHeightS,
                        enabled = !converting && !recording,
                        onClick = {
                            stopPlayer()
                            importPicker.launch(arrayOf("audio/*"))
                        },
                    )
                    if (recording) {
                        Button(
                            onClick = {
                                stopRecording(context, store, pack, current,
                                    recorder, recordFile,
                                    { recorder = null; recording = false },
                                    { applySound(it) }, toast, scope) {
                                    converting = it
                                }
                            },
                            modifier = Modifier.height(Tok.ButtonHeightS),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Tok.Danger, contentColor = Tok.Text),
                            shape = CircleShape,
                        ) {
                            Icon(Icons.Filled.Stop, contentDescription = null)
                            Text("Stop ($recordSeconds/10 dtk)")
                        }
                    } else {
                        NeutralButton(
                            text = "Rekam",
                            icon = Icons.Filled.Mic,
                            height = Tok.ButtonHeightS,
                            enabled = !converting,
                            onClick = {
                                stopPlayer()
                                micPermission.launch(Manifest.permission.RECORD_AUDIO)
                            },
                        )
                    }
                }
            }
        },
        confirmButton = {
            NeutralButton(
                text = "Tutup",
                height = Tok.ButtonHeightS,
                onClick = { stopPlayer(); onDismiss() },
            )
        },
        containerColor = Tok.Surface,
    )
}

private fun stopRecording(
    context: Context, store: PackStore, pack: StickerPack, sticker: StickerItem,
    recorder: MediaRecorder?, recordFile: File?,
    onStopped: () -> Unit, onSound: (SoundInfo) -> Unit, toast: (String) -> Unit,
    scope: kotlinx.coroutines.CoroutineScope,
    onConverting: (Boolean) -> Unit,
) {
    try {
        recorder?.stop()
    } catch (e: Exception) {
        toast("Rekaman terlalu pendek atau gagal.")
    }
    recorder?.release()
    onStopped()
    val file = recordFile ?: return
    val info = SoundOps.probeFile(file)
    if (info == null) {
        file.delete()
        toast("Rekaman tidak valid (maks ${WaSpec.SOUND_MAX_BYTES} byte / 10 detik).")
        return
    }
    // Rekaman MediaRecorder AAC .m4a selalu diubah ke Ogg Opus mono
    // 48 kHz (v1.3.7) di background; API 26-28 tanpa encoder Opus
    // fallback jujur menyimpan .m4a apa adanya.
    scope.launch {
        onConverting(true)
        try {
            val result = withContext(Dispatchers.IO) {
                if (opusEncoderAvailable(Build.VERSION.SDK_INT)) {
                    val tmp = File(
                        store.packDir(pack.id),
                        "sound_${sticker.id}.opus.convert.tmp",
                    )
                    try {
                        val converted = OpusSoundOps.convertFileToOpus(
                            context, file, tmp,
                        )
                        val dest = File(
                            store.packDir(pack.id), "sound_${sticker.id}.opus",
                        )
                        if (dest.exists()) dest.delete()
                        if (!tmp.renameTo(dest)) {
                            tmp.copyTo(dest, overwrite = true)
                            tmp.delete()
                        }
                        File(store.packDir(pack.id), "sound_${sticker.id}.m4a")
                            .delete()
                        SoundInfo("opus", dest.length(), converted.durationMs)
                    } finally {
                        tmp.delete()
                    }
                } else {
                    val dest = File(
                        store.packDir(pack.id), "sound_${sticker.id}.m4a",
                    )
                    File(store.packDir(pack.id), "sound_${sticker.id}.opus")
                        .delete()
                    if (dest.exists()) dest.delete()
                    if (!file.renameTo(dest)) {
                        file.copyTo(dest, overwrite = true)
                    }
                    DebugLog.log(
                        context, "suara",
                        "rekam fallback=aac_m4a sebab=encoder_opus_tidak_" +
                            "tersedia_api${Build.VERSION.SDK_INT}",
                    )
                    SoundInfo("m4a", dest.length(), info.durationMs)
                }
            }
            onSound(result)
            toast(
                if (result.extension == "opus") {
                    "Suara rekaman terpasang (Opus mono)."
                } else {
                    "Suara rekaman terpasang."
                }
            )
        } catch (e: Exception) {
            toast(e.message ?: "Rekaman gagal diubah ke Opus.")
        } finally {
            file.delete()
            onConverting(false)
        }
    }
}

/** Ekspor stiker tunggal ke galeri (Pictures/Sstiker), tanpa izin storage. */
fun exportStickerToGallery(context: Context, bitmap: Bitmap, baseName: String, webp: Boolean): String {
    val ext = if (webp) "webp" else "png"
    val mime = if (webp) "image/webp" else "image/png"
    val bytes = if (webp) {
        ImageOps.encodeStickerWebp(bitmap)?.bytes
            ?: return "Gagal: tidak bisa dikompres ke <=${WaSpec.STICKER_ENCODE_MAX_BYTES} byte."
    } else {
        ImageOps.encodePng(bitmap)
    }
    if (bytes.isEmpty()) return "Gagal: hasil encode kosong."
    return try {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$baseName.$ext")
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Sstiker")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values,
            ) ?: return "Gagal membuat file di galeri."
            try {
                val output = context.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("stream galeri null")
                output.use { it.write(bytes) }
            } catch (e: Exception) {
                // Jangan tinggalkan entri pending yatim di galeri.
                try { context.contentResolver.delete(uri, null, null) } catch (ignored: Exception) {}
                throw e
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            "Tersimpan di galeri: Pictures/Sstiker/$baseName.$ext (${formatBytes(bytes.size.toLong())})."
        } else {
            // Android 8-9: MediaStore butuh izin storage yang tidak kami minta.
            // Simpan ke folder gambar khusus aplikasi dan sebutkan path-nya jujur.
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Sstiker",
            ).apply { mkdirs() }
            val file = File(dir, "$baseName.$ext")
            file.writeBytes(bytes)
            "Tersimpan di ${file.absolutePath} (${formatBytes(bytes.size.toLong())}). " +
                "Di Android lama folder ini tidak tampil di galeri."
        }
    } catch (e: Exception) {
        DebugLog.log(context, "ekspor", "gagal exception=${e.javaClass.simpleName}")
        "Ekspor gagal: ${e.message ?: "penyimpanan bermasalah"}"
    }
}

/** Ekspor file stiker apa adanya (WebP animasi tetap bergerak). */
fun exportStickerFileToGallery(context: Context, file: File, baseName: String): String {
    if (!file.exists() || file.length() == 0L) return "File stiker tidak ditemukan."
    val bytes = try {
        file.readBytes()
    } catch (e: Exception) {
        return "File stiker tidak bisa dibaca."
    }
    return try {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$baseName.webp")
                put(MediaStore.Images.Media.MIME_TYPE, "image/webp")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    Environment.DIRECTORY_PICTURES + "/Sstiker",
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values,
            ) ?: return "Gagal membuat file di galeri."
            try {
                val output = context.contentResolver.openOutputStream(uri)
                    ?: throw IllegalStateException("stream galeri null")
                output.use { it.write(bytes) }
            } catch (e: Exception) {
                try { context.contentResolver.delete(uri, null, null) } catch (ignored: Exception) {}
                throw e
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            context.contentResolver.update(uri, values, null, null)
            "Tersimpan di galeri: Pictures/Sstiker/$baseName.webp (${formatBytes(bytes.size.toLong())})."
        } else {
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "Sstiker",
            ).apply { mkdirs() }
            val dest = File(dir, "$baseName.webp")
            dest.writeBytes(bytes)
            "Tersimpan di ${dest.absolutePath} (${formatBytes(bytes.size.toLong())})."
        }
    } catch (e: Exception) {
        DebugLog.log(context, "ekspor", "animasi gagal exception=${e.javaClass.simpleName}")
        "Ekspor gagal: ${e.message ?: "penyimpanan bermasalah"}"
    }
}

/** Bagikan file stiker apa adanya (WebP animasi tetap bergerak). */
fun shareStickerFile(context: Context, file: File, baseName: String) {
    try {
        if (!file.exists()) return
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val dest = File(dir, "$baseName.webp")
        file.copyTo(dest, overwrite = true)
        val uri = FileProvider.getUriForFile(context, "com.arbdevai.sstiker.fileprovider", dest)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/webp"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Bagikan stiker animasi"))
    } catch (e: Exception) {
        DebugLog.log(context, "bagikan", "animasi gagal exception=${e.javaClass.simpleName}")
    }
}

fun shareSticker(context: Context, bitmap: Bitmap, baseName: String) {
    try {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val file = File(dir, "$baseName.png")
        file.writeBytes(ImageOps.encodePng(bitmap))
        val uri = FileProvider.getUriForFile(context, "com.arbdevai.sstiker.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "Bagikan stiker"))
    } catch (e: Exception) {
        DebugLog.log(context, "bagikan", "gagal exception=${e.javaClass.simpleName}")
    }
}

/** Bagikan log debug (tanpa nama file/isi gambar user) untuk diagnosis. */
fun shareDebugLog(context: Context) {
    val text = DebugLog.read(context)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Log debug Sstiker ${BuildConfig.VERSION_NAME}")
        putExtra(Intent.EXTRA_TEXT, text.ifBlank { "(log kosong)" })
    }
    context.startActivity(Intent.createChooser(intent, "Bagikan log debug"))
}

@Composable
fun AboutScreen(onBack: () -> Unit, toast: (String) -> Unit) {
    // v1.3.8: tanpa ini kembali dari Tentang keluar aplikasi
    // (akar keluhan user, audit bagian 1). Tetap di v1.4.1.
    BackHandler { onBack() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var update by remember { mutableStateOf<UpdateInfo?>(null) }
    var progress by remember { mutableIntStateOf(-1) }
    var downloaded by remember { mutableStateOf<File?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    // Panduan ketuk-buka (v1.4.1 varian A): satu topik terbuka
    // dalam satu waktu supaya daftar tetap ringkas di 360-412dp.
    var expandedTopic by remember { mutableStateOf<String?>(null) }

    fun toggleTopic(title: String) {
        expandedTopic = if (expandedTopic == title) null else title
    }

    Column(
        Modifier.fillMaxSize().background(Tok.Bg).padding(Tok.Margin)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(Tok.Gap),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
        ) {
            AppIconButton(
                icon = Icons.Filled.ArrowBack,
                contentDescription = "Kembali",
                onClick = onBack,
                tint = Tok.Text,
            )
            Text("Tentang Sstiker", style = MaterialTheme.typography.titleMedium, color = Tok.Text)
        }

        // Kartu aplikasi di atas: versi, update, dan log debug dalam
        // satu kartu (yang paling sering dicari tidak lagi di bawah
        // dinding teks panduan).
        AboutCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
            ) {
                Box(
                    Modifier.height(Tok.TraySize).clip(RoundedCornerShape(Tok.RadiusS))
                        .background(Tok.Surface2)
                        .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.RadiusS))
                        .padding(horizontal = Tok.Space16),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "S",
                        style = MaterialTheme.typography.headlineSmall,
                        color = Tok.Text,
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(Tok.Space4)) {
                    Text(
                        "Sstiker",
                        style = MaterialTheme.typography.headlineSmall,
                        color = Tok.Text,
                    )
                    Text(
                        "Versi ${BuildConfig.VERSION_NAME} - editor stiker " +
                            "WhatsApp tanpa iklan",
                        style = MaterialTheme.typography.bodySmall,
                        color = Tok.Muted,
                    )
                }
            }
            status?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = Tok.Muted)
            }
            if (progress in 0..100) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    color = Tok.Accent, trackColor = Tok.Surface2,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "Mengunduh $progress%",
                    style = MaterialTheme.typography.bodySmall,
                    color = Tok.Muted,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                NeutralButton(
                    text = if (checking) "Mengecek..." else "Cek update",
                    height = Tok.ButtonHeightS,
                    enabled = !checking && progress < 0,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        checking = true
                        status = "Mengecek GitHub Releases..."
                        scope.launch {
                            var error: String? = null
                            val info = withContext(Dispatchers.IO) {
                                try {
                                    Updater.checkLatest(BuildConfig.VERSION_NAME)
                                } catch (e: Exception) {
                                    error = e.message ?: "jaringan gagal"
                                    null
                                }
                            }
                            checking = false
                            update = info
                            downloaded = null
                            status = when {
                                error != null -> "Cek update gagal: $error"
                                info == null -> "Sudah versi terbaru."
                                else -> "Update v${info.version} tersedia " +
                                    "(${formatBytes(info.sizeBytes)})."
                            }
                        }
                    },
                )
                update?.let { info ->
                    if (downloaded == null) {
                        PrimaryButton(
                            text = "Unduh v${info.version}",
                            height = Tok.ButtonHeightS,
                            enabled = progress < 0,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                progress = 0
                                scope.launch {
                                    try {
                                        val file = withContext(Dispatchers.IO) {
                                            Updater.downloadAndVerify(context, info) { p ->
                                                progress = p
                                            }
                                        }
                                        downloaded = file
                                        progress = -1
                                        status = "APK v${info.version} terunduh dan " +
                                            "terverifikasi (package, versi, " +
                                            "signature cocok)."
                                    } catch (e: Exception) {
                                        progress = -1
                                        status = e.message ?: "Unduhan gagal."
                                    }
                                }
                            },
                        )
                    } else {
                        PrimaryButton(
                            text = "Pasang update",
                            height = Tok.ButtonHeightS,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                try {
                                    Updater.install(context, downloaded!!)
                                } catch (e: Exception) {
                                    toast(e.message ?: "Install gagal.")
                                }
                            },
                        )
                    }
                }
            }
            AboutDivider()
            SectionTitle("Log debug")
            Text(
                "Kalau ada yang gagal atau aneh, bagikan log ini. Isinya " +
                    "hanya format, ukuran byte, batas, dan sebab gagal " +
                    "(termasuk hasil Tambah ke WhatsApp), tanpa nama file " +
                    "dan tanpa isi gambar kamu. Log dipangkas otomatis ke " +
                    "$DEBUG_LOG_MAX_LINES baris terakhir.",
                style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                NeutralButton(
                    text = "Bagikan log",
                    height = Tok.ButtonHeightS,
                    modifier = Modifier.weight(1f),
                    onClick = { shareDebugLog(context) },
                )
                NeutralButton(
                    text = "Bersihkan log",
                    height = Tok.ButtonHeightS,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        DebugLog.clear(context)
                        toast("Log debug dibersihkan.")
                    },
                )
            }
        }

        SectionTitle("Panduan")
        Column(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(Tok.Radius))
                .background(Tok.Surface)
                .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.Radius)),
        ) {
            GuideTopic(
                title = "Cara tambah ke WhatsApp",
                summary = "Isi 3-30 stiker, ketuk Tambah, konfirmasi di WhatsApp.",
                expanded = expandedTopic == "Cara tambah ke WhatsApp",
                onToggle = { toggleTopic("Cara tambah ke WhatsApp") },
            ) {
                GuideText(
                    "Buat paket, isi 3-30 stiker, ketuk \"Tambah ke WhatsApp\", " +
                        "lalu konfirmasi di dialog WhatsApp. Paket masuk lewat " +
                        "API resmi WhatsApp, bukan menyuntik folder. Status " +
                        "\"Sudah di WhatsApp\" dibaca dari whitelist resmi.",
                )
            }
            AboutDivider()
            GuideTopic(
                title = "Batas resmi WhatsApp",
                summary = "512x512, batas byte desimal persis, bukan KB 1024.",
                expanded = expandedTopic == "Batas resmi WhatsApp",
                onToggle = { toggleTopic("Batas resmi WhatsApp") },
            ) {
                Column {
                    LimitRow(
                        "Stiker statis",
                        "${WaSpec.STICKER_PX}x${WaSpec.STICKER_PX} WebP, " +
                            "maks ${formatDecimalBytes(WaSpec.STICKER_MAX_BYTES)} byte",
                    )
                    LimitRow(
                        "Stiker animasi",
                        "${WaSpec.STICKER_PX}x${WaSpec.STICKER_PX} WebP, " +
                            "maks ${formatDecimalBytes(WaSpec.ANIM_MAX_BYTES)} byte / 10 detik",
                    )
                    LimitRow(
                        "Tray icon",
                        "${WaSpec.TRAY_PX}x${WaSpec.TRAY_PX}, " +
                            "maks ${formatDecimalBytes(WaSpec.TRAY_MAX_BYTES)} byte",
                    )
                    LimitRow(
                        "Suara stiker",
                        "Opus, maks ${formatDecimalBytes(WaSpec.SOUND_MAX_BYTES)} byte / 10 detik",
                    )
                    LimitRow("Isi paket", "${WaSpec.PACK_MIN}-${WaSpec.PACK_MAX} stiker")
                    LimitRow("Tag emoji", "maks ${WaSpec.EMOJI_MAX} per stiker")
                }
                GuideText(
                    "Batas ini byte desimal persis, bukan KB kelipatan 1024. " +
                        "Sstiker mengompres dengan margin aman di bawah batas " +
                        "dan memvalidasi ukuran file asli sebelum Tambah ke " +
                        "WhatsApp; kalau ada yang kegedean, pesannya menyebut " +
                        "nomor stikernya.",
                )
            }
            AboutDivider()
            GuideTopic(
                title = "Stiker dari video + suara asli",
                summary = "Potong maks 10 detik di garis waktu, suara ikut sinkron.",
                expanded = expandedTopic == "Stiker dari video + suara asli",
                onToggle = { toggleTopic("Stiker dari video + suara asli") },
            ) {
                GuideText(
                    "Di detail paket ketuk Video, pilih video dari galeri " +
                        "(atau Pilih file gambar/video). Geser jendela potong " +
                        "di garis waktu (maks 10 detik, bisa zoom dan geser " +
                        "halus 0,1 detik), atur kehalusan gerak 10/12/15 fps, " +
                        "dan saklar suara asli video: gambar gerak dan suara " +
                        "aslinya diambil dari rentang yang sama persis, seperti " +
                        "stiker suara bawaan WhatsApp. Lanjut ke editor animasi " +
                        "untuk pas/penuhi, hapus background, dan teks; potongan " +
                        "dan kecepatan dikunci di editor supaya suara tetap " +
                        "sinkron. Sesudah tersimpan, \"Buat stiker berikutnya " +
                        "dari video ini\" kembali ke garis waktu yang sama " +
                        "tanpa memilih file lagi. Video tanpa suara, atau " +
                        "saklar dimatikan, jadi stiker animasi tanpa suara. " +
                        "Suara bisa diganti atau dihapus kapan saja lewat menu " +
                        "Suara stiker itu. Stiker bersuara ditandai ikon suara " +
                        "kecil di thumbnail-nya.",
                )
            }
            AboutDivider()
            GuideTopic(
                title = "Suara stiker",
                summary = "Opus mono 48 kHz, maks " +
                    "${formatDecimalBytes(WaSpec.SOUND_MAX_BYTES)} byte / 10 detik.",
                expanded = expandedTopic == "Suara stiker",
                onToggle = { toggleTopic("Suara stiker") },
            ) {
                GuideText(
                    "Tiap stiker bisa punya suara .opus mono 48 kHz (dari " +
                        "video, import, atau rekam maks 10 detik; semua sumber " +
                        "diubah otomatis ke Opus, maks " +
                        "${formatDecimalBytes(WaSpec.SOUND_MAX_BYTES)} byte). " +
                        "Suara lama format .m4a diubah otomatis saat Tambah ke " +
                        "WhatsApp. Suara paket Sstiker sudah terbukti bunyi di " +
                        "WhatsApp 2.26.48.78; penerima butuh WhatsApp " +
                        "${WaSpec.SOUND_MIN_WA} ke atas untuk mendengarnya, " +
                        "versi lebih lama mengabaikan suaranya (paketnya " +
                        "tetap masuk).",
                )
            }
            AboutDivider()
            GuideTopic(
                title = "Stiker animasi (GIF)",
                summary = "Impor GIF/WebP animasi; paketnya terpisah dari statis.",
                expanded = expandedTopic == "Stiker animasi (GIF)",
                onToggle = { toggleTopic("Stiker animasi (GIF)") },
            ) {
                GuideText(
                    "Impor GIF atau WebP animasi lewat Gambar/GIF atau Pilih " +
                        "file, lalu atur trim, kecepatan, hapus background, dan " +
                        "teks di editor animasi. Editor animasi sengaja tanpa " +
                        "garis luar supaya tidak lag; garis luar tersedia di " +
                        "editor statis. Paket animasi terpisah dari paket " +
                        "statis karena WhatsApp melarang campur dalam satu " +
                        "paket. Batasnya animated WebP 512x512 maks " +
                        "${formatDecimalBytes(WaSpec.ANIM_MAX_BYTES)} byte dan " +
                        "maks 10 detik; Sstiker menurunkan kualitas dan " +
                        "melewati frame otomatis bila terlalu besar.",
                )
            }
            AboutDivider()
            GuideTopic(
                title = "Gambar duplikat",
                summary = "Gambar sama persis hanya tampil satu di tray WhatsApp.",
                expanded = expandedTopic == "Gambar duplikat",
                onToggle = { toggleTopic("Gambar duplikat") },
            ) {
                GuideText(
                    "WhatsApp hanya menampilkan satu stiker dari gambar yang " +
                        "sama persis dalam satu paket, jadi stiker satunya " +
                        "seolah hilang di tray (termasuk kalau yang baru " +
                        "bersuara dan yang lama tidak). Sstiker mengecek isi " +
                        "file gambar saat simpan: kalau sudah ada yang sama, " +
                        "kamu bisa ganti yang lama, tetap simpan keduanya, " +
                        "atau batal. Stiker duplikat ditandai tanda Duplikat " +
                        "di grid, dan Tambah ke WhatsApp menawarkan perbaiki " +
                        "otomatis (yang bersuara/terbaru dipertahankan).",
                )
            }
            AboutDivider()
            GuideTopic(
                title = "Stiker kegedean",
                summary = "Ditandai Kegedean merah; perbaiki lewat Perkecil.",
                expanded = expandedTopic == "Stiker kegedean",
                onToggle = { toggleTopic("Stiker kegedean") },
            ) {
                GuideText(
                    "Stiker yang ukuran file-nya melewati batas WhatsApp " +
                        "ditandai Kegedean merah di grid dan Tambah ke " +
                        "WhatsApp diblokir dengan pesan nomor stiker + " +
                        "ukurannya, supaya tidak ditolak WhatsApp diam-diam. " +
                        "Ketuk stiker itu lalu pilih Perkecil: gambar/frame " +
                        "animasi tersimpan di-encode ulang ke bawah batas, " +
                        "suara tetap sekalian diubah ke Opus. Sesudah " +
                        "diperkecil, Tambah ke WhatsApp lagi.",
                )
            }
            AboutDivider()
            GuideTopic(
                title = "Menghapus paket",
                summary = "Hapus di WhatsApp dulu, baru hapus di Sstiker.",
                expanded = expandedTopic == "Menghapus paket",
                onToggle = { toggleTopic("Menghapus paket") },
            ) {
                GuideText(
                    "Menghapus paket di Sstiker tidak menghapusnya di " +
                        "WhatsApp. Supaya paket tidak nyangkut sebagai paket " +
                        "kosong di tray, hapus dulu di WhatsApp lewat panel " +
                        "stiker > Kelola, baru hapus di Sstiker. Dialog hapus " +
                        "Sstiker mengingatkan urutan ini dan menyediakan " +
                        "tombol Buka WhatsApp bila paketnya sudah masuk " +
                        "WhatsApp. API resmi stiker tidak menyediakan perintah " +
                        "hapus/segarkan paket, jadi Sstiker memberi tahu " +
                        "WhatsApp lewat notifikasi perubahan data provider " +
                        "sebelum dan sesudah paket dihapus.",
                )
            }
            AboutDivider()
            GuideTopic(
                title = "Yang belum ada",
                summary = "Hapus background AI belum ada.",
                expanded = expandedTopic == "Yang belum ada",
                onToggle = { toggleTopic("Yang belum ada") },
            ) {
                GuideText(
                    "Hapus background AI belum ada; itu roadmap berikutnya, " +
                        "bukan setengah jadi. Hapus background memakai " +
                        "tongkat ajaib + kuas manual.",
                )
            }
        }
    }
}

@Composable
private fun AboutCard(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(Tok.Radius))
            .background(Tok.Surface)
            .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.Radius))
            .padding(Tok.Space16),
        verticalArrangement = Arrangement.spacedBy(Tok.Gap),
    ) {
        content()
    }
}

@Composable
private fun AboutDivider() {
    Box(
        Modifier.fillMaxWidth().height(Tok.BorderWidth).background(Tok.Border),
    )
}

/** Satu topik panduan: judul + ringkasan selalu terlihat, isi ketuk-buka. */
@Composable
private fun GuideTopic(
    title: String,
    summary: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable { onToggle() }
                .padding(horizontal = Tok.Space16, vertical = Tok.Space12),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Tok.Space4),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    color = Tok.Text,
                )
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = Tok.Muted,
                )
            }
            Icon(
                if (expanded) {
                    Icons.Filled.KeyboardArrowUp
                } else {
                    Icons.Filled.KeyboardArrowDown
                },
                contentDescription = if (expanded) "Tutup $title" else "Buka $title",
                tint = Tok.Muted,
                modifier = Modifier.size(Tok.Icon),
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                Modifier.fillMaxWidth()
                    .padding(horizontal = Tok.Space16)
                    .padding(bottom = Tok.Space16),
                verticalArrangement = Arrangement.spacedBy(Tok.GapS),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun GuideText(body: String) {
    Text(body, style = MaterialTheme.typography.bodySmall, color = Tok.Muted)
}

/** Baris tabel batas: label muted kiri, angka ringkas kanan. */
@Composable
private fun LimitRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = Tok.Space8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = Tok.Muted,
            modifier = Modifier.weight(1f),
        )
        Text(
            value,
            style = MaterialTheme.typography.titleSmall,
            color = Tok.Text,
        )
    }
}

/** Angka byte desimal dengan pemisah ribuan titik: 100000 -> "100.000". */
internal fun formatDecimalBytes(bytes: Int): String {
    val digits = bytes.toString()
    val out = StringBuilder()
    for ((index, digit) in digits.withIndex()) {
        if (index > 0 && (digits.length - index) % 3 == 0) out.append('.')
        out.append(digit)
    }
    return out.toString()
}

@Composable
private fun extrasFieldColors() = OutlinedTextFieldDefaults.colors(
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
