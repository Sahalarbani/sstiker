package com.arbdevai.sstiker

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { SstikerTheme { AppRoot() } }
    }
}

private sealed interface Screen {
    data object PackList : Screen
    data class PackDetail(val packId: String) : Screen
    data class Editor(val packId: String, val stickerId: String?) : Screen
    data class AnimEditor(val packId: String, val stickerId: String?) : Screen
    data class VideoPrep(val packId: String, val uri: Uri, val createNewPack: Boolean) : Screen
    data object About : Screen
}

private data class AnimSaveOutcome(
    val ok: Boolean,
    val message: String,
    // File duplikat lama yang diganti; dihapus hanya sesudah simpan
    // terbukti sukses supaya rollback tidak kehilangan file.
    val filesToDelete: List<File> = emptyList(),
)

/** Dialog duplikat gambar saat simpan editor (statis/animasi/video). */
private class DuplicatePrompt(
    val existingNumber: Int,
    val existingHasSound: Boolean,
    val newHasSound: Boolean,
    val onReplace: () -> Unit,
    val onKeepBoth: () -> Unit,
    val onCancel: () -> Unit,
)

@Composable
fun AppRoot() {
    val context = LocalContext.current
    val store = remember { PackStore(context.filesDir) }
    val packs = remember { mutableStateListOf<StickerPack>().apply { addAll(store.load()) } }
    // Navigasi pulih sesudah recreate (v1.3.8): kunci layar+packId
    // disimpan rememberSaveable; editor/video yang sumbernya hilang
    // jatuh ke detail paketnya (restoredNavTarget, di-unit-test).
    var savedNav by rememberSaveable { mutableStateOf("list") }
    var screen by remember {
        val target = restoredNavTarget(savedNav, packs.map { it.id }.toSet())
        mutableStateOf<Screen>(
            when {
                target == "about" -> Screen.About
                target.startsWith("detail:") ->
                    Screen.PackDetail(target.removePrefix("detail:"))
                else -> Screen.PackList
            }
        )
    }
    LaunchedEffect(screen) {
        savedNav = when (val s = screen) {
            is Screen.PackList -> "list"
            is Screen.About -> "about"
            is Screen.PackDetail -> "detail:${s.packId}"
            is Screen.Editor -> "editor:${s.packId}"
            is Screen.AnimEditor -> "anim:${s.packId}"
            is Screen.VideoPrep -> "video:${s.packId}"
        }
    }
    var editorBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var editorSource by remember { mutableStateOf<AnimSource?>(null) }
    // Suara asli video hasil ekstraksi, belum menempel ke stiker. File
    // staging di cache; ditempel atomik saat editor Simpan, dibuang bila
    // user keluar editor tanpa simpan.
    var pendingSound by remember { mutableStateOf<PendingVideoSound?>(null) }
    // Sesi video (v1.4.0): dipertahankan di AppRoot supaya sesudah
    // satu stiker tersimpan user lanjut ke potongan berikutnya
    // dari video yang sama tanpa memilih file lagi. Sesi baru
    // hanya dibuat saat user memilih video baru.
    var videoSession by remember { mutableStateOf<VideoSession?>(null) }
    var showNextVideo by remember { mutableStateOf(false) }
    var nextVideoHasMore by remember { mutableStateOf(false) }
    var animSaving by remember { mutableStateOf(false) }
    // Guard dobel submit (v1.3.9): simpan editor statis + duplikat
    // paket per id. Dibuka lagi di semua jalur keluar (sukses,
    // gagal, dialog duplikat batal) lewat finally/cancel di bawah.
    var staticSaving by remember { mutableStateOf(false) }
    val duplicatingPackIds = remember { mutableStateListOf<String>() }
    var duplicatePrompt by remember { mutableStateOf<DuplicatePrompt?>(null) }
    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    LaunchedEffect(Unit) {
        // Staging suara video hanya hidup di memori; sisa dari proses yang
        // mati di tengah jalan dibersihkan supaya tidak jadi file yatim.
        withContext(Dispatchers.IO) {
            try {
                File(context.cacheDir, "video_audio").listFiles()?.forEach { it.delete() }
                File(context.cacheDir, "video_source").listFiles()?.forEach { it.delete() }
            } catch (e: Exception) {
                // Cache memang boleh dibersihkan sistem kapan saja.
            }
        }
        availableUpdate = withContext(Dispatchers.IO) {
            try { Updater.checkLatest(BuildConfig.VERSION_NAME) }
            catch (e: Exception) { null }
        }
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun toast(msg: String) { scope.launch { snackbar.showSnackbar(msg) } }
    fun clearPendingSound() {
        pendingSound?.file?.delete()
        pendingSound = null
    }
    fun persist(): Boolean {
        val ok = store.save(packs.toList())
        if (!ok) toast("Gagal menyimpan data paket ke penyimpanan HP.")
        return ok
    }

    /** Tray otomatis dari stiker pertama; versi data naik tiap isi berubah. */
    fun refreshTray(pack: StickerPack) {
        pack.imageDataVersion++
        persist()
        val first = pack.stickers.toList().firstOrNull()
        if (pack.trayAuto && first != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) {
                    try {
                        val bmp = ImageOps.decodeFile(store.stickerFile(pack.id, first.fileName))
                            ?: return@withContext false
                        val bytes = ImageOps.encodeTrayPng(bmp) ?: return@withContext false
                        val dir = store.packDir(pack.id).apply { mkdirs() }
                        File(dir, pack.trayFileName).writeBytes(bytes)
                        true
                    } catch (e: Exception) {
                        DebugLog.log(context, "tray", "gagal exception=${e.javaClass.simpleName}")
                        false
                    }
                }
                if (!ok) toast("Ikon tray gagal dibuat ulang; coba ganti ikon tray manual.")
            }
        }
    }

    // Hapus stiker aman (v1.3.8): metadata tersimpan dulu, file
    // ditahan di nama trash selama snackbar Urungkan tampil, baru
    // benar-benar dihapus sesudah kedaluwarsa. Mutex hanya menjaga
    // seksi mutasi (bukan masa tunggu snackbar) supaya hapus
    // beruntun tetap bisa jalan; tiap hapus menahan file sendiri.
    val deleteMutex = remember { Mutex() }
    val deletingIds = remember { mutableStateListOf<String>() }
    fun deleteSticker(pack: StickerPack, sticker: StickerItem) {
        if (sticker.id in deletingIds) return
        deletingIds.add(sticker.id)
        scope.launch {
            try {
                var index = -1
                var persistFailed = false
                val removed = deleteMutex.withLock {
                    index = pack.stickers.indexOfFirst { it.id == sticker.id }
                    if (index < 0) {
                        false
                    } else {
                        pack.stickers.removeAt(index)
                        pack.imageDataVersion++
                        if (persist()) {
                            true
                        } else {
                            // Metadata gagal: kembalikan, file belum
                            // disentuh sama sekali.
                            persistFailed = true
                            reinsertDeletedSticker(pack.stickers, sticker, index)
                            pack.imageDataVersion++
                            persist()
                            false
                        }
                    }
                }
                if (!removed) {
                    if (!persistFailed) toast("Stiker sudah terhapus.")
                    return@launch
                }
                val held = withContext(Dispatchers.IO) {
                    listOfNotNull(sticker.fileName, sticker.soundFileName)
                        .mapNotNull { name ->
                            val src = store.stickerFile(pack.id, name)
                            val trash = File(
                                src.parentFile,
                                deletedTrashName(sticker.id, name),
                            )
                            if (src.exists()) {
                                // Rename gagal pun pasangan dicatat:
                                // kedaluwarsa tetap membersihkan file
                                // aslinya, urungkan tidak perlu apa-apa.
                                src.renameTo(trash)
                                trash to src
                            } else {
                                null
                            }
                        }
                }
                refreshTray(pack)
                WaHelper.notifyPackChanged(context, pack.id)
                DebugLog.log(
                    context, "stiker",
                    "hapus id=${sticker.id} indeks=$index " +
                        "file_ditahan=${held.size}",
                )
                val result = snackbar.showSnackbar(
                    message = "Stiker dihapus.",
                    actionLabel = "Urungkan",
                    duration = SnackbarDuration.Long,
                )
                if (result == SnackbarResult.ActionPerformed) {
                    val restored = deleteMutex.withLock {
                        if (packs.none { it.id == pack.id }) {
                            false
                        } else {
                            // File kembali dulu, baru metadata
                            // menunjuknya lagi.
                            withContext(Dispatchers.IO) {
                                held.forEach { (trash, orig) ->
                                    if (trash.exists() && !orig.exists()) {
                                        orig.parentFile?.mkdirs()
                                        trash.renameTo(orig)
                                    }
                                }
                            }
                            if (!reinsertDeletedSticker(
                                    pack.stickers, sticker, index,
                                )
                            ) {
                                false
                            } else {
                                pack.imageDataVersion++
                                if (persist()) {
                                    true
                                } else {
                                    pack.stickers.removeAll {
                                        it.id == sticker.id
                                    }
                                    pack.imageDataVersion++
                                    persist()
                                    false
                                }
                            }
                        }
                    }
                    if (restored) {
                        refreshTray(pack)
                        WaHelper.notifyPackChanged(context, pack.id)
                        DebugLog.log(
                            context, "stiker",
                            "hapus diurungkan id=${sticker.id}",
                        )
                        toast("Hapus dibatalkan, stiker kembali.")
                    } else {
                        withContext(Dispatchers.IO) {
                            held.forEach { (trash, orig) ->
                                if (trash.exists()) trash.delete()
                                else orig.delete()
                            }
                        }
                        toast("Urungkan gagal; stiker tetap terhapus.")
                    }
                } else {
                    withContext(Dispatchers.IO) {
                        held.forEach { (trash, orig) ->
                            if (trash.exists()) trash.delete()
                            else orig.delete()
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.log(
                    context, "stiker",
                    "hapus gagal exception=${e.javaClass.simpleName}",
                )
                toast(
                    "Hapus stiker gagal: " +
                        (e.message ?: "penyimpanan bermasalah"),
                )
            } finally {
                deletingIds.remove(sticker.id)
            }
        }
    }

    Scaffold(snackbarHost = { SnackbarHost(snackbar) }, containerColor = Tok.Bg) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (val s = screen) {
                is Screen.About -> AboutScreen(
                    onBack = { screen = Screen.PackList },
                    toast = ::toast,
                )
                is Screen.PackList -> PackListScreen(
                    packs = packs,
                    store = store,
                    duplicatingPackIds = duplicatingPackIds,
                    availableUpdate = availableUpdate,
                    onAbout = { screen = Screen.About },
                    onOpen = { screen = Screen.PackDetail(it) },
                    onCreate = { name, publisher ->
                        val pack = StickerPack(id = newId(), name = name, publisher = publisher)
                        packs.add(0, pack)
                        store.packDir(pack.id).mkdirs()
                        persist()
                        screen = Screen.PackDetail(pack.id)
                    },
                    onDelete = { pack ->
                        // Tanpa root cegah paket hantu di tray WA: naikkan
                        // image_data_version + notifyChange sebelum data
                        // hilang supaya WA membaca ulang, lalu notify lagi
                        // sesudah paket tidak ada di provider.
                        pack.imageDataVersion++
                        persist()
                        WaHelper.notifyPackChanged(context, pack.id)
                        packs.remove(pack)
                        store.deletePackFiles(pack.id)
                        persist()
                        WaHelper.notifyPackChanged(context, pack.id)
                        toast("Paket \"${pack.name}\" dihapus dari Sstiker.")
                    },
                    onDuplicate = { pack ->
                        if (submitGuardDecision(
                                pack.id in duplicatingPackIds,
                            ) == SubmitGuardDecision.IGNORE
                        ) {
                            DebugLog.log(
                                context, "paket",
                                "duplikat dobel diabaikan id=${pack.id}",
                            )
                            return@PackListScreen
                        }
                        duplicatingPackIds.add(pack.id)
                        val srcStickers = pack.stickers.toList()
                        val srcTray = pack.trayFileName
                        scope.launch {
                            try {
                                val copy = try {
                                    withContext(Dispatchers.IO) {
                                    val newPack = StickerPack(
                                        id = newId(),
                                        name = (pack.name + " salinan").take(WaSpec.NAME_MAX),
                                        publisher = pack.publisher,
                                        trayAuto = pack.trayAuto,
                                        animated = pack.animated,
                                    )
                                    val dir = store.packDir(newPack.id).apply { mkdirs() }
                                    val srcDir = store.packDir(pack.id)
                                    File(srcDir, srcTray)
                                        .takeIf { it.exists() }
                                        ?.copyTo(File(dir, newPack.trayFileName), overwrite = true)
                                    for (st in srcStickers) {
                                        val nid = newId()
                                        val nf = "$nid.webp"
                                        File(srcDir, st.fileName).takeIf { it.exists() }
                                            ?.copyTo(File(dir, nf), overwrite = true)
                                        var soundName: String? = null
                                        st.soundFileName?.let { sn ->
                                            val ext = sn.substringAfterLast('.')
                                            val nn = "sound_$nid.$ext"
                                            val srcSound = File(srcDir, sn)
                                            if (srcSound.exists()) {
                                                srcSound.copyTo(File(dir, nn), overwrite = true)
                                                soundName = nn
                                            }
                                        }
                                        newPack.stickers.add(
                                            if (soundName != null) {
                                                st.copy(id = nid, fileName = nf, soundFileName = soundName)
                                            } else {
                                                st.copy(
                                                    id = nid, fileName = nf, soundFileName = null,
                                                    soundSizeBytes = 0, soundDurationMs = 0,
                                                )
                                            }
                                        )
                                    }
                                    newPack
                                    }
                                } catch (e: Exception) {
                                    DebugLog.log(context, "paket", "duplikat gagal exception=${e.javaClass.simpleName}")
                                    toast("Duplikat paket gagal: ${e.message ?: "penyimpanan bermasalah"}")
                                    return@launch
                                }
                                packs.add(0, copy)
                                persist()
                                toast("Paket diduplikat: \"${copy.name}\".")
                            } finally {
                                duplicatingPackIds.remove(pack.id)
                            }
                        }
                    },
                    toast = ::toast,
                )
                is Screen.PackDetail -> {
                    val pack = packs.firstOrNull { it.id == s.packId }
                    if (pack == null) {
                        screen = Screen.PackList
                    } else {
                        PackDetailScreen(
                            pack = pack,
                            store = store,
                            packCount = packs.size,
                            onBack = { screen = Screen.PackList },
                            onEditMeta = { name, publisher ->
                                pack.name = name; pack.publisher = publisher
                                pack.imageDataVersion++; persist()
                            },
                            onChanged = { refreshTray(pack) },
                            onDeleteSticker = { sticker ->
                                deleteSticker(pack, sticker)
                            },
                            onPersistOnly = { persist() },
                            onNewSticker = { bmp ->
                                clearPendingSound()
                                editorBitmap = bmp
                                screen = Screen.Editor(pack.id, null)
                            },
                            onAnimatedSticker = { source, createNewPack ->
                                clearPendingSound()
                                editorSource = source
                                if (createNewPack) {
                                    val animPack = StickerPack(
                                        id = newId(),
                                        name = (pack.name + " Animasi").take(WaSpec.NAME_MAX),
                                        publisher = pack.publisher,
                                        animated = true,
                                    )
                                    packs.add(0, animPack)
                                    store.packDir(animPack.id).mkdirs()
                                    persist()
                                    toast("Paket animasi baru: \"${animPack.name}\".")
                                    screen = Screen.AnimEditor(animPack.id, null)
                                } else {
                                    screen = Screen.AnimEditor(pack.id, null)
                                }
                            },
                            onVideoSticker = { uri, createNewPack ->
                                videoSession = VideoSession(
                                    uri, pack.id, createNewPack,
                                )
                                screen = Screen.VideoPrep(pack.id, uri, createNewPack)
                            },
                            videoResumeLabel = videoSession
                                ?.takeIf {
                                    it.packId == pack.id && it.initialized
                                }
                                ?.let {
                                    "Lanjut dari video ini" +
                                        if (it.completed.isNotEmpty()) {
                                            " (${it.completed.size} sudah jadi)"
                                        } else {
                                            ""
                                        }
                                },
                            onResumeVideo = {
                                val session = videoSession
                                if (session != null) {
                                    if (pack.stickers.size >= WaSpec.PACK_MAX) {
                                        toast(
                                            "Paket sudah penuh " +
                                                "(${WaSpec.PACK_MAX} stiker, " +
                                                "batas WhatsApp).",
                                        )
                                    } else {
                                        screen = Screen.VideoPrep(
                                            pack.id, session.uri, false,
                                        )
                                    }
                                }
                            },
                            onEditSticker = { sticker ->
                                scope.launch {
                                    if (pack.animated || sticker.animated) {
                                        val source = withContext(Dispatchers.IO) {
                                            AnimEngine.decodeAnimatedFile(
                                                store.stickerFile(pack.id, sticker.fileName)
                                            )
                                        }
                                        if (source == null) {
                                            toast("File stiker animasi tidak bisa dibaca.")
                                        } else {
                                            clearPendingSound()
                                            editorSource = source
                                            screen = Screen.AnimEditor(pack.id, sticker.id)
                                        }
                                    } else {
                                        val bmp = withContext(Dispatchers.IO) {
                                            ImageOps.decodeFile(store.stickerFile(pack.id, sticker.fileName))
                                        }
                                        if (bmp == null) {
                                            toast("File stiker tidak bisa dibaca.")
                                        } else {
                                            editorBitmap = bmp
                                            screen = Screen.Editor(pack.id, sticker.id)
                                        }
                                    }
                                }
                            },
                            toast = ::toast,
                        )
                    }
                }
                is Screen.Editor -> {
                    val pack = packs.firstOrNull { it.id == s.packId }
                    val bmp = editorBitmap
                    if (pack == null) {
                        screen = Screen.PackList
                    } else if (bmp == null) {
                        // Sumber editor hilang (recreate): jatuh ke
                        // detail paketnya, bukan daftar paket.
                        screen = Screen.PackDetail(pack.id)
                    } else {
                        EditorScreen(
                            initial = bmp,
                            title = if (s.stickerId == null) "Stiker baru" else "Edit stiker",
                            toast = ::toast,
                            saving = staticSaving,
                            onBack = { screen = Screen.PackDetail(pack.id) },
                            onSave = { rendered ->
                                if (submitGuardDecision(
                                        staticSaving,
                                    ) == SubmitGuardDecision.IGNORE
                                ) {
                                    DebugLog.log(
                                        context, "simpan",
                                        "statis dobel diabaikan",
                                    )
                                    return@EditorScreen
                                }
                                staticSaving = true
                                scope.launch {
                                  try {
                                    val result = withContext(Dispatchers.IO) {
                                        ImageOps.encodeStickerWebp(rendered)
                                    }
                                    if (result == null) {
                                        // Tetap di editor supaya hasil edit tidak hilang.
                                        staticSaving = false
                                        toast("Gagal: gambar tidak bisa dikompres ke <=${WaSpec.STICKER_ENCODE_MAX_BYTES} byte pada 512x512. Coba potong/zoom lebih dekat atau kurangi detail, lalu Simpan lagi.")
                                        return@launch
                                    }
                                    // Penjaga duplikat: hash isi WebP hasil
                                    // encode dibandingkan dengan stiker lain
                                    // di paket ini (data lama dihitung dari
                                    // file). Editor statis tidak membawa
                                    // suara baru; edit stiker bersuara
                                    // mempertahankan suara lamanya.
                                    val newHash = sha256Hex(result.bytes)
                                    val dupSnapshot = pack.stickers.toList()
                                    val dupIndex = withContext(Dispatchers.IO) {
                                        val hashes = resolveStickerHashes(
                                            pack.id, dupSnapshot, store,
                                        )
                                        if (applyStickerHashes(pack, hashes)) persist()
                                        findDuplicateIndex(
                                            dupSnapshot, hashes, newHash, s.stickerId,
                                        )
                                    }
                                    fun doSave(replace: Boolean) {
                                        scope.launch {
                                            try {
                                                withContext(Dispatchers.IO) {
                                                    val dir = store.packDir(pack.id)
                                                        .apply { mkdirs() }
                                                    val dup = if (replace) {
                                                        dupSnapshot
                                                            .getOrNull(dupIndex)
                                                    } else {
                                                        null
                                                    }
                                                    if (s.stickerId == null) {
                                                        val id = newId()
                                                        val fileName = "$id.webp"
                                                        File(dir, fileName)
                                                            .writeBytes(result.bytes)
                                                        val item = StickerItem(
                                                            id, fileName,
                                                            result.bytes.size.toLong(),
                                                            imageHash = newHash,
                                                        )
                                                        val dupLiveIdx = dup?.let { d ->
                                                            pack.stickers
                                                                .indexOfFirst { st ->
                                                                    st.id == d.id
                                                                }
                                                        } ?: -1
                                                        if (dupLiveIdx >= 0) {
                                                            // Posisi stiker lama
                                                            // dipertahankan.
                                                            pack.stickers[dupLiveIdx] =
                                                                item
                                                        } else {
                                                            pack.stickers.add(item)
                                                        }
                                                    } else {
                                                        val idx = pack.stickers
                                                            .indexOfFirst { st ->
                                                                st.id == s.stickerId
                                                            }
                                                        if (idx >= 0) {
                                                            val oldItem = pack.stickers[idx]
                                                            File(dir, oldItem.fileName)
                                                                .writeBytes(result.bytes)
                                                            pack.stickers[idx] = oldItem.copy(
                                                                sizeBytes =
                                                                    result.bytes.size.toLong(),
                                                                imageHash = newHash,
                                                            )
                                                            if (dup != null) {
                                                                pack.stickers.removeAll { st ->
                                                                    st.id == dup.id
                                                                }
                                                            }
                                                        }
                                                    }
                                                    if (dup != null) {
                                                        File(dir, dup.fileName).delete()
                                                        dup.soundFileName?.let {
                                                            File(dir, it).delete()
                                                        }
                                                    }
                                                }
                                            } catch (e: CancellationException) {
                                                staticSaving = false
                                                throw e
                                            } catch (e: Exception) {
                                                staticSaving = false
                                                DebugLog.log(context, "simpan", "gagal exception=${e.javaClass.simpleName}")
                                                toast("Stiker gagal disimpan: ${e.message ?: "penyimpanan bermasalah"}. Hasil edit masih di editor, coba Simpan lagi.")
                                                return@launch
                                            }
                                            staticSaving = false
                                            refreshTray(pack)
                                            toast("Stiker tersimpan: ${formatBytes(result.bytes.size.toLong())} (kualitas WebP ${result.quality}).")
                                            screen = Screen.PackDetail(pack.id)
                                        }
                                    }
                                    if (dupIndex < 0) {
                                        doSave(replace = false)
                                    } else {
                                        val existing = dupSnapshot[dupIndex]
                                        val selfSound = dupSnapshot
                                            .firstOrNull { it.id == s.stickerId }
                                            ?.soundFileName != null
                                        duplicatePrompt = DuplicatePrompt(
                                            existingNumber = dupIndex + 1,
                                            existingHasSound =
                                                existing.soundFileName != null,
                                            newHasSound = selfSound,
                                            onReplace = { doSave(replace = true) },
                                            onKeepBoth = { doSave(replace = false) },
                                            onCancel = {
                                                staticSaving = false
                                                toast(
                                                    "Simpan dibatalkan; hasil edit " +
                                                        "masih di editor.",
                                                )
                                            },
                                        )
                                    }
                                  } catch (e: CancellationException) {
                                    staticSaving = false
                                    throw e
                                  } catch (e: Exception) {
                                    staticSaving = false
                                    DebugLog.log(
                                        context, "simpan",
                                        "statis gagal " +
                                            "exception=${e.javaClass.simpleName}",
                                    )
                                    toast(
                                        "Stiker gagal disimpan: " +
                                            "${e.message ?: "penyimpanan bermasalah"}. " +
                                            "Hasil edit masih di editor, coba Simpan lagi.",
                                    )
                                  }
                                }
                            },
                        )
                    }
                }
                is Screen.VideoPrep -> {
                    val pack = packs.firstOrNull { it.id == s.packId }
                    if (pack == null) {
                        screen = Screen.PackList
                    } else {
                        val session = videoSession
                            ?.takeIf { it.uri == s.uri }
                            ?: VideoSession(s.uri, s.packId, s.createNewPack)
                                .also { videoSession = it }
                        VideoPrepScreen(
                            session = session,
                            onBack = { screen = Screen.PackDetail(pack.id) },
                            onReady = { source, pending, note, trim ->
                                clearPendingSound()
                                editorSource = source
                                pendingSound = pending
                                session.pendingRange = trim
                                val target = if (session.createNewPack) {
                                    val animPack = StickerPack(
                                        id = newId(),
                                        name = (pack.name + " Animasi").take(WaSpec.NAME_MAX),
                                        publisher = pack.publisher,
                                        animated = true,
                                    )
                                    packs.add(0, animPack)
                                    store.packDir(animPack.id).mkdirs()
                                    persist()
                                    toast("Paket animasi baru: \"${animPack.name}\".")
                                    animPack
                                } else {
                                    pack
                                }
                                // Paket tujuan dikunci ke sesi: stiker
                                // berikutnya masuk paket yang sama,
                                // bukan membuat paket animasi baru lagi.
                                session.packId = target.id
                                session.createNewPack = false
                                note?.let { toast(it) }
                                screen = Screen.AnimEditor(target.id, null)
                            },
                            toast = ::toast,
                        )
                    }
                }
                is Screen.AnimEditor -> {
                    val pack = packs.firstOrNull { it.id == s.packId }
                    val source = editorSource
                    if (pack == null) {
                        screen = Screen.PackList
                    } else if (source == null) {
                        screen = Screen.PackDetail(pack.id)
                    } else {
                        val existing = pack.stickers.firstOrNull { it.id == s.stickerId }
                        val pending = pendingSound
                        val soundFile = pending?.file
                            ?: existing?.soundFileName?.let {
                                store.stickerFile(pack.id, it)
                            }
                        val soundLabel = when {
                            pending != null ->
                                "Suara asli video · " +
                                    "%.1f".format(pending.info.durationMs / 1000f)
                                        .replace('.', ',') +
                                    " dtk · ${formatBytes(pending.info.sizeBytes)}" +
                                    " · ikut putar/jeda"
                            existing?.soundFileName != null ->
                                "Suara stiker terpasang · " +
                                    formatBytes(existing.soundSizeBytes) +
                                    " · ikut putar/jeda"
                            else -> null
                        }
                        fun leaveEditor() {
                            if (animSaving) {
                                toast("Sedang menyimpan, tunggu sebentar.")
                                return
                            }
                            clearPendingSound()
                            // Keluar tanpa simpan: potongan tidak
                            // ditandai selesai, jendela tidak maju,
                            // sesi video tetap bisa dilanjutkan.
                            videoSession?.pendingRange = null
                            screen = Screen.PackDetail(pack.id)
                        }
                        AnimEditorScreen(
                            source = source,
                            title = if (s.stickerId == null) {
                                "Stiker animasi baru"
                            } else {
                                "Edit stiker animasi"
                            },
                            toast = ::toast,
                            onBack = { leaveEditor() },
                            soundFile = soundFile,
                            soundLabel = soundLabel,
                            lockTrimSpeed = source.format == "video",
                            onSave = { result ->
                                if (submitGuardDecision(
                                        animSaving,
                                    ) == SubmitGuardDecision.IGNORE
                                ) {
                                    DebugLog.log(
                                        context, "simpan",
                                        "animasi dobel diabaikan",
                                    )
                                    return@AnimEditorScreen
                                }
                                // Guard terkunci sejak cek duplikat,
                                // termasuk selagi dialog duplikat
                                // menunggu keputusan; batal membukanya.
                                animSaving = true
                                // Penjaga duplikat (v1.3.4): hash isi WebP
                                // hasil encode vs stiker lain di paket ini.
                                // Berlaku editor animasi + hasil video
                                // (suara asli = pending). Dialog dulu,
                                // simpan atomik di bawah tidak berubah.
                                val newHash = sha256Hex(result.bytes)
                                fun doAnimSave(replaceDupId: String?) {
                                animSaving = true
                                scope.launch {
                                    // Simpan atomik: webp + suara ditulis ke
                                    // file tmp, divalidasi, baru di-rename ke
                                    // nama final + metadata disimpan. Gagal di
                                    // tengah: metadata dan file lama dipulihkan
                                    // dari backup, tidak ada stiker setengah
                                    // jadi / suara yatim yang tercatat, dan
                                    // editor tetap terbuka untuk coba lagi.
                                    val outcome = withContext(Dispatchers.IO) {
                                        val prevStickers = pack.stickers.toList()
                                        val prevAnimated = pack.animated
                                        val stickerId = s.stickerId ?: newId()
                                        val dir = store.packDir(pack.id)
                                            .apply { mkdirs() }
                                        val oldItem = pack.stickers
                                            .firstOrNull { it.id == stickerId }
                                        val finalWebp = File(
                                            dir, oldItem?.fileName ?: "$stickerId.webp",
                                        )
                                        val webpTmp = File(dir, "$stickerId.webp.tmp")
                                        val soundFinal = pending?.let {
                                            File(
                                                dir,
                                                "sound_$stickerId.${it.info.extension}",
                                            )
                                        }
                                        val soundTmp = pending?.let {
                                            File(
                                                dir,
                                                "sound_$stickerId.tmp.${it.info.extension}",
                                            )
                                        }
                                        val backups = mutableListOf<Pair<File, File>>()
                                        fun backup(file: File) {
                                            if (file.exists() &&
                                                backups.none { it.first == file }
                                            ) {
                                                val bak = File(dir, file.name + ".bak")
                                                file.copyTo(bak, overwrite = true)
                                                backups.add(file to bak)
                                            }
                                        }
                                        fun move(tmp: File, dest: File) {
                                            if (dest.exists()) dest.delete()
                                            if (!tmp.renameTo(dest)) {
                                                tmp.copyTo(dest, overwrite = true)
                                                tmp.delete()
                                            }
                                        }
                                        try {
                                            webpTmp.writeBytes(result.bytes)
                                            if (webpTmp.length() !=
                                                result.bytes.size.toLong()
                                            ) {
                                                throw IllegalStateException(
                                                    "file stiker tidak tertulis utuh",
                                                )
                                            }
                                            var probed: SoundInfo? = null
                                            if (pending != null && soundTmp != null) {
                                                pending.file.copyTo(
                                                    soundTmp, overwrite = true,
                                                )
                                                probed = SoundOps.probeFile(soundTmp)
                                                    ?: throw IllegalStateException(
                                                        "suara hasil ekstraksi tidak " +
                                                            "valid (maks ${WaSpec.SOUND_MAX_BYTES} byte / 10 detik)",
                                                    )
                                            }
                                            backup(finalWebp)
                                            if (pending != null) {
                                                soundFinal?.let { backup(it) }
                                                listOf("opus", "m4a").forEach { ext ->
                                                    backup(
                                                        File(
                                                            dir,
                                                            "sound_$stickerId.$ext",
                                                        ),
                                                    )
                                                }
                                                oldItem?.soundFileName?.let {
                                                    backup(File(dir, it))
                                                }
                                            }
                                            move(webpTmp, finalWebp)
                                            if (pending != null && soundTmp != null &&
                                                soundFinal != null
                                            ) {
                                                move(soundTmp, soundFinal)
                                                listOf("opus", "m4a").forEach { ext ->
                                                    val f = File(
                                                        dir, "sound_$stickerId.$ext",
                                                    )
                                                    if (f.name != soundFinal.name) {
                                                        f.delete()
                                                    }
                                                }
                                                oldItem?.soundFileName?.let {
                                                    if (it != soundFinal.name) {
                                                        File(dir, it).delete()
                                                    }
                                                }
                                            }
                                            val item = StickerItem(
                                                id = stickerId,
                                                fileName = finalWebp.name,
                                                sizeBytes = result.bytes.size.toLong(),
                                                emojis = oldItem?.emojis ?: emptyList(),
                                                soundFileName = if (pending != null) {
                                                    soundFinal?.name
                                                } else {
                                                    oldItem?.soundFileName
                                                },
                                                soundSizeBytes = if (pending != null) {
                                                    probed?.sizeBytes ?: 0
                                                } else {
                                                    oldItem?.soundSizeBytes ?: 0
                                                },
                                                soundDurationMs = if (pending != null) {
                                                    probed?.durationMs ?: 0
                                                } else {
                                                    oldItem?.soundDurationMs ?: 0
                                                },
                                                animated = true,
                                                frameCount = result.frameCount,
                                                durationMs = result.durationMs,
                                                imageHash = newHash,
                                            )
                                            val idx = pack.stickers.indexOfFirst { st ->
                                                st.id == stickerId
                                            }
                                            val dupItem = replaceDupId?.let { dupId ->
                                                pack.stickers.firstOrNull {
                                                    it.id == dupId
                                                }
                                            }
                                            if (idx >= 0) {
                                                pack.stickers[idx] = item
                                                if (dupItem != null) {
                                                    pack.stickers.removeAll { st ->
                                                        st.id == dupItem.id
                                                    }
                                                }
                                            } else if (dupItem != null) {
                                                // Posisi stiker lama dipertahankan.
                                                val dupIdx = pack.stickers
                                                    .indexOfFirst { it.id == dupItem.id }
                                                pack.stickers[dupIdx] = item
                                            } else {
                                                pack.stickers.add(item)
                                            }
                                            pack.animated = true
                                            if (!store.save(packs)) {
                                                throw IllegalStateException(
                                                    "data paket gagal ditulis",
                                                )
                                            }
                                            backups.forEach { it.second.delete() }
                                            pending?.file?.delete()
                                            val detik = "%.1f"
                                                .format(result.durationMs / 1000f)
                                                .replace('.', ',')
                                            AnimSaveOutcome(
                                                true,
                                                if (pending != null) {
                                                    "Stiker animasi + suara asli " +
                                                        "tersimpan: " +
                                                        formatBytes(
                                                            result.bytes.size.toLong(),
                                                        ) +
                                                        ", ${result.frameCount} frame, " +
                                                        "$detik detik."
                                                } else {
                                                    "Stiker animasi tersimpan: " +
                                                        formatBytes(
                                                            result.bytes.size.toLong(),
                                                        ) +
                                                        ", ${result.frameCount} frame, " +
                                                        "$detik detik."
                                                },
                                                filesToDelete = if (dupItem != null) {
                                                    listOfNotNull(
                                                        File(dir, dupItem.fileName),
                                                        dupItem.soundFileName?.let {
                                                            File(dir, it)
                                                        },
                                                    )
                                                } else {
                                                    emptyList()
                                                },
                                            )
                                        } catch (e: Exception) {
                                            DebugLog.log(
                                                context, "simpan",
                                                "animasi gagal " +
                                                    "exception=${e.javaClass.simpleName}",
                                            )
                                            pack.stickers.clear()
                                            pack.stickers.addAll(prevStickers)
                                            pack.animated = prevAnimated
                                            try {
                                                if (oldItem == null) {
                                                    finalWebp.delete()
                                                    soundFinal?.delete()
                                                    listOf("opus", "m4a").forEach { ext ->
                                                        File(
                                                            dir,
                                                            "sound_$stickerId.$ext",
                                                        ).delete()
                                                    }
                                                }
                                                backups.forEach { (orig, bak) ->
                                                    if (bak.exists()) {
                                                        bak.copyTo(
                                                            orig, overwrite = true,
                                                        )
                                                        bak.delete()
                                                    }
                                                }
                                                webpTmp.delete()
                                                soundTmp?.delete()
                                            } catch (ignored: Exception) {
                                                // Rollback terbaik yang bisa; log
                                                // di atas jadi bahan diagnosis.
                                            }
                                            AnimSaveOutcome(
                                                false,
                                                "Stiker animasi gagal disimpan: " +
                                                    "${e.message ?: "penyimpanan bermasalah"}. " +
                                                    "Hasil edit dan suara tetap di " +
                                                    "editor, coba Simpan lagi.",
                                            )
                                        }
                                    }
                                    animSaving = false
                                    if (outcome.ok) {
                                        if (outcome.filesToDelete.isNotEmpty()) {
                                            withContext(Dispatchers.IO) {
                                                outcome.filesToDelete.forEach {
                                                    it.delete()
                                                }
                                            }
                                        }
                                        pendingSound = null
                                        refreshTray(pack)
                                        toast(outcome.message)
                                        screen = Screen.PackDetail(pack.id)
                                        // Stiker baru dari sesi video:
                                        // tandai potongan selesai +
                                        // majukan jendela, lalu tawarkan
                                        // stiker berikutnya dari video
                                        // yang sama. Edit stiker lama
                                        // tidak menyentuh sesi.
                                        val session = videoSession
                                        if (session != null &&
                                            source.format == "video" &&
                                            s.stickerId == null &&
                                            session.packId == pack.id &&
                                            session.pendingRange != null
                                        ) {
                                            nextVideoHasMore =
                                                session.markPendingCompleted()
                                            showNextVideo = true
                                        }
                                    } else {
                                        toast(outcome.message)
                                    }
                                }
                                }
                                scope.launch {
                                  try {
                                    val dupSnapshot = pack.stickers.toList()
                                    val dupIndex = withContext(Dispatchers.IO) {
                                        val hashes = resolveStickerHashes(
                                            pack.id, dupSnapshot, store,
                                        )
                                        if (applyStickerHashes(pack, hashes)) persist()
                                        findDuplicateIndex(
                                            dupSnapshot, hashes, newHash, s.stickerId,
                                        )
                                    }
                                    if (dupIndex < 0) {
                                        doAnimSave(null)
                                    } else {
                                        val dup = dupSnapshot[dupIndex]
                                        duplicatePrompt = DuplicatePrompt(
                                            existingNumber = dupIndex + 1,
                                            existingHasSound =
                                                dup.soundFileName != null,
                                            newHasSound = pending != null ||
                                                existing?.soundFileName != null,
                                            onReplace = { doAnimSave(dup.id) },
                                            onKeepBoth = { doAnimSave(null) },
                                            onCancel = {
                                                animSaving = false
                                                toast(
                                                    "Simpan dibatalkan; hasil edit " +
                                                        "dan suara tetap di editor.",
                                                )
                                            },
                                        )
                                    }
                                  } catch (e: CancellationException) {
                                    animSaving = false
                                    throw e
                                  } catch (e: Exception) {
                                    animSaving = false
                                    DebugLog.log(
                                        context, "simpan",
                                        "animasi cek duplikat gagal " +
                                            "exception=${e.javaClass.simpleName}",
                                    )
                                    toast(
                                        "Stiker animasi gagal disimpan: " +
                                            "${e.message ?: "penyimpanan bermasalah"}. " +
                                            "Hasil edit dan suara tetap di " +
                                            "editor, coba Simpan lagi.",
                                    )
                                  }
                                }
                            },
                        )
                    }
                }
            }
            duplicatePrompt?.let { prompt ->
                val recommended = replaceRecommended(
                    prompt.existingHasSound, prompt.newHasSound,
                )
                AlertDialog(
                    onDismissRequest = {
                        duplicatePrompt = null
                        prompt.onCancel()
                    },
                    shape = RoundedCornerShape(Tok.Radius),
                    title = {
                        Text(
                            "Gambar ini sudah ada di paket",
                            style = MaterialTheme.typography.titleMedium,
                            color = Tok.Text,
                        )
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(Tok.Gap)) {
                            Text(
                                "Gambar yang sama persis sudah jadi stiker " +
                                    "${prompt.existingNumber} di paket ini. " +
                                    "WhatsApp hanya menampilkan satu dari " +
                                    "gambar yang sama, jadi stiker satunya " +
                                    "seolah hilang di tray.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = Tok.Muted,
                            )
                            Text(
                                duplicateSoundContext(
                                    prompt.existingHasSound, prompt.newHasSound,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Tok.Muted,
                            )
                            if (recommended) {
                                PrimaryButton(
                                    text = "Ganti yang lama (disarankan)",
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        duplicatePrompt = null
                                        prompt.onReplace()
                                    },
                                )
                                NeutralButton(
                                    text = "Tetap simpan keduanya",
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        duplicatePrompt = null
                                        prompt.onKeepBoth()
                                    },
                                )
                            } else {
                                NeutralButton(
                                    text = "Ganti yang lama",
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        duplicatePrompt = null
                                        prompt.onReplace()
                                    },
                                )
                                PrimaryButton(
                                    text = "Tetap simpan keduanya",
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = {
                                        duplicatePrompt = null
                                        prompt.onKeepBoth()
                                    },
                                )
                            }
                            Text(
                                "Tetap simpan keduanya berarti WhatsApp " +
                                    "hanya menampilkan satu di tray.",
                                style = MaterialTheme.typography.bodySmall,
                                color = Tok.Muted,
                            )
                        }
                    },
                    confirmButton = {},
                    dismissButton = {
                        NeutralButton(
                            text = "Batal",
                            height = Tok.ButtonHeightS,
                            onClick = {
                                duplicatePrompt = null
                                prompt.onCancel()
                            },
                        )
                    },
                    containerColor = Tok.Surface,
                )
            }
            val sessionForNext = videoSession
            if (showNextVideo && sessionForNext != null) {
                val fmt = { ms: Long ->
                    "%.1f".format(ms / 1000f).replace('.', ',')
                }
                AlertDialog(
                    onDismissRequest = { showNextVideo = false },
                    shape = RoundedCornerShape(Tok.Radius),
                    title = {
                        Text(
                            "Stiker dari video tersimpan",
                            style = MaterialTheme.typography.titleMedium,
                            color = Tok.Text,
                        )
                    },
                    text = {
                        Text(
                            if (nextVideoHasMore) {
                                "${sessionForNext.completed.size} potongan " +
                                    "sudah jadi dari video ini. Jendela " +
                                    "sudah maju ke potongan berikutnya " +
                                    "(${fmt(sessionForNext.window.startMs)}-" +
                                    "${fmt(sessionForNext.window.endMs)} dtk), " +
                                    "tinggal geser bila perlu."
                            } else {
                                "${sessionForNext.completed.size} potongan " +
                                    "sudah jadi dan video sudah sampai " +
                                    "akhir. Bisa ulang dari awal video " +
                                    "atau selesai."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = Tok.Muted,
                        )
                    },
                    confirmButton = {
                        PrimaryButton(
                            text = if (nextVideoHasMore) {
                                "Buat stiker berikutnya dari video ini"
                            } else {
                                "Ulang dari awal video"
                            },
                            height = Tok.ButtonHeightS,
                            onClick = {
                                showNextVideo = false
                                if (!nextVideoHasMore) {
                                    val videoMs =
                                        sessionForNext.info?.durationMs ?: 0
                                    if (videoMs > 0) {
                                        sessionForNext.window =
                                            normalizeTrimWindow(
                                                videoMs, 0,
                                                sessionForNext.window.durationMs,
                                            )
                                    }
                                }
                                screen = Screen.VideoPrep(
                                    sessionForNext.packId,
                                    sessionForNext.uri, false,
                                )
                            },
                        )
                    },
                    dismissButton = {
                        NeutralButton(
                            text = "Selesai",
                            height = Tok.ButtonHeightS,
                            onClick = { showNextVideo = false },
                        )
                    },
                    containerColor = Tok.Surface,
                )
            }
        }
    }
}

@Composable
private fun PackListScreen(
    packs: List<StickerPack>,
    store: PackStore,
    duplicatingPackIds: List<String>,
    availableUpdate: UpdateInfo?,
    onAbout: () -> Unit,
    onOpen: (String) -> Unit,
    onCreate: (String, String) -> Unit,
    onDelete: (StickerPack) -> Unit,
    onDuplicate: (StickerPack) -> Unit,
    toast: (String) -> Unit,
) {
    var showCreate by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<StickerPack?>(null) }
    val context = LocalContext.current

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(horizontal = Tok.Margin),
        ) {
            Row(
                Modifier.padding(top = Tok.Space24),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Sstiker",
                        style = MaterialTheme.typography.headlineSmall,
                        color = Tok.Text,
                    )
                    Text(
                        "Editor stiker WhatsApp, tanpa iklan",
                        style = MaterialTheme.typography.bodySmall,
                        color = Tok.Muted,
                    )
                }
                AppIconButton(
                    icon = Icons.Filled.Info,
                    contentDescription = "Tentang dan update",
                    onClick = onAbout,
                )
            }
            availableUpdate?.let { info ->
                Row(
                    Modifier.fillMaxWidth().padding(top = Tok.Gap)
                        .clip(RoundedCornerShape(Tok.RadiusS))
                        .background(Tok.Surface)
                        .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.RadiusS))
                        .clickable { onAbout() }
                        .padding(Tok.Gap),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
                ) {
                    Icon(
                        Icons.Filled.Info,
                        contentDescription = null,
                        tint = Tok.Muted,
                        modifier = Modifier.size(Tok.Icon),
                    )
                    Text(
                        "Update v${info.version} tersedia. Ketuk untuk unduh.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Tok.Text,
                    )
                }
            }
            if (packs.size > WaSpec.APP_PACKS_MAX) {
                Text(
                    "Catatan: spesifikasi resmi WhatsApp menyebut 1-${WaSpec.APP_PACKS_MAX} paket per aplikasi. " +
                        "Kamu punya ${packs.size} paket lokal; paket di atas ${WaSpec.APP_PACKS_MAX} mungkin ditolak WhatsApp saat ditambah.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Tok.Danger,
                    modifier = Modifier.padding(top = Tok.Gap),
                )
            }
            if (packs.isEmpty()) {
                Column(
                    Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier.size(Tok.IconXL).clip(RoundedCornerShape(Tok.Radius))
                            .background(Tok.Surface)
                            .border(
                                Tok.BorderWidth, Tok.Border,
                                RoundedCornerShape(Tok.Radius),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.PhotoLibrary,
                            contentDescription = null,
                            tint = Tok.Muted,
                            modifier = Modifier.size(Tok.TraySizeS),
                        )
                    }
                    Spacer(Modifier.height(Tok.Space16))
                    Text(
                        "Belum ada paket",
                        style = MaterialTheme.typography.titleMedium,
                        color = Tok.Text,
                    )
                    Spacer(Modifier.height(Tok.Space4))
                    Text(
                        "Buat paket pertama, lalu tambah gambar, GIF, atau video jadi stiker.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Tok.Muted,
                    )
                    Spacer(Modifier.height(Tok.Space24))
                    PrimaryButton(
                        text = "Paket baru",
                        icon = Icons.Filled.Add,
                        onClick = { showCreate = true },
                    )
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(top = Tok.Space24),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionTitle("Paket kamu", Modifier.weight(1f))
                    Text(
                        "${packs.size} paket",
                        style = MaterialTheme.typography.bodySmall,
                        color = Tok.Muted,
                    )
                }
                LazyColumn(
                    Modifier.weight(1f),
                    contentPadding = PaddingValues(
                        top = Tok.Gap,
                        bottom = Tok.ButtonHeight + Tok.Space24,
                    ),
                    verticalArrangement = Arrangement.spacedBy(Tok.Gap),
                ) {
                    items(packs, key = { it.id }) { pack ->
                        PackRow(pack, store, onOpen = { onOpen(pack.id) },
                            duplicating = pack.id in duplicatingPackIds,
                            onDelete = { deleteTarget = pack },
                            onDuplicate = { onDuplicate(pack) })
                    }
                }
            }
        }
        if (packs.isNotEmpty()) {
            PrimaryButton(
                text = "Paket baru",
                icon = Icons.Filled.Add,
                onClick = { showCreate = true },
                modifier = Modifier.align(Alignment.BottomEnd).padding(Tok.Margin),
            )
        }
    }

    if (showCreate) {
        PackMetaDialog(
            title = "Paket baru", initialName = "", initialPublisher = "",
            onDismiss = { showCreate = false },
            onConfirm = { name, publisher ->
                showCreate = false
                if (name.isBlank() || publisher.isBlank()) {
                    toast("Nama paket dan penulis wajib diisi.")
                } else onCreate(name.trim(), publisher.trim())
            },
        )
    }
    deleteTarget?.let { pack ->
        // Cek whitelist dulu: paket yang belum masuk WA tidak perlu
        // peringatan urutan hapus; yang sudah masuk (atau tidak bisa
        // dicek) diperingatkan supaya tidak jadi paket hantu di tray.
        var waState by remember(pack.id) { mutableStateOf<PackWaState?>(null) }
        LaunchedEffect(pack.id) {
            waState = withContext(Dispatchers.IO) {
                val waInstalled = WaHelper.isInstalled(context, WaHelper.PKG_WA)
                val w4bInstalled = WaHelper.isInstalled(context, WaHelper.PKG_W4B)
                packWaState(
                    waInstalled = waInstalled,
                    waWhitelisted = if (waInstalled) {
                        WaHelper.isWhitelisted(context, pack.id, business = false)
                    } else null,
                    w4bInstalled = w4bInstalled,
                    w4bWhitelisted = if (w4bInstalled) {
                        WaHelper.isWhitelisted(context, pack.id, business = true)
                    } else null,
                )
            }
        }
        val inWa = waState == PackWaState.IN_WA || waState == PackWaState.UNKNOWN
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            shape = RoundedCornerShape(Tok.Radius),
            title = {
                Text(
                    "Hapus paket?",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Tok.Gap)) {
                    Text(
                        "Paket \"${pack.name}\" dan ${pack.stickers.size} stikernya dihapus dari Sstiker.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Tok.Muted,
                    )
                    if (inWa) {
                        Text(
                            "Paket ini sudah masuk WhatsApp. Supaya tidak nyangkut " +
                                "sebagai paket kosong di tray, hapus dulu di WhatsApp " +
                                "lewat panel stiker > Kelola, baru hapus di sini. " +
                                "Menghapus di Sstiker saja tidak menghapusnya di WhatsApp.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Tok.Muted,
                        )
                        NeutralButton(
                            text = "Buka WhatsApp",
                            height = Tok.ButtonHeightS,
                            onClick = {
                                if (!WaHelper.openWhatsApp(context, business = false) &&
                                    !WaHelper.openWhatsApp(context, business = true)
                                ) {
                                    toast("WhatsApp tidak bisa dibuka dari sini.")
                                }
                            },
                        )
                    }
                }
            },
            confirmButton = {
                NeutralButton(
                    text = when {
                        waState == null -> "Mengecek WhatsApp..."
                        inWa -> "Tetap hapus"
                        else -> "Hapus"
                    },
                    contentColor = Tok.Danger,
                    height = Tok.ButtonHeightS,
                    enabled = waState != null,
                    onClick = { deleteTarget = null; onDelete(pack) },
                )
            },
            dismissButton = {
                NeutralButton(
                    text = "Batal",
                    height = Tok.ButtonHeightS,
                    onClick = { deleteTarget = null },
                )
            },
            containerColor = Tok.Surface,
        )
    }
}

@Composable
private fun PackRow(
    pack: StickerPack, store: PackStore,
    onOpen: () -> Unit, onDelete: () -> Unit, onDuplicate: () -> Unit,
    duplicating: Boolean = false,
) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var waStatus by remember(pack.id, pack.imageDataVersion) {
        mutableStateOf<Pair<String, Boolean>?>(null)
    }
    LaunchedEffect(pack.id, pack.imageDataVersion) {
        waStatus = withContext(Dispatchers.IO) {
            val wa = if (WaHelper.isInstalled(context, WaHelper.PKG_WA)) {
                WaHelper.isWhitelisted(context, pack.id, business = false)
            } else null
            val w4b = if (WaHelper.isInstalled(context, WaHelper.PKG_W4B)) {
                WaHelper.isWhitelisted(context, pack.id, business = true)
            } else null
            when {
                wa == true && w4b == true -> "Sudah di WhatsApp + Business" to true
                wa == true -> "Sudah di WhatsApp" to true
                w4b == true -> "Sudah di WhatsApp Business" to true
                wa == false || w4b == false -> "Belum di WhatsApp" to false
                else -> "WhatsApp tidak terpasang" to false
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Tok.Radius))
            .background(Tok.Surface)
            .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.Radius))
            .clickable { onOpen() }.padding(Tok.Space16),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
    ) {
        StickerThumb(
            store.stickerFile(pack.id, pack.trayFileName),
            Modifier.size(Tok.TraySize),
        )
        Column(Modifier.weight(1f)) {
            Text(pack.name, style = MaterialTheme.typography.titleMedium, color = Tok.Text,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${pack.publisher} · ${pack.stickers.size}/${WaSpec.PACK_MAX} stiker",
                style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(Tok.Space8))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Tok.Space8),
            ) {
                SmallBadge(if (pack.animated) "Animasi" else "Statis")
                waStatus?.let { (label, positive) ->
                    StatusText(label, positive, Modifier.weight(1f))
                }
            }
        }
        Box {
            AppIconButton(
                icon = Icons.Filled.MoreVert,
                contentDescription = "Menu paket",
                onClick = { menu = true },
                containerColor = Tok.Surface2,
            )
            DropdownMenu(
                expanded = menu,
                onDismissRequest = { menu = false },
                containerColor = Tok.Surface,
                shape = RoundedCornerShape(Tok.RadiusS),
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            if (duplicating) {
                                "Menduplikat..."
                            } else {
                                "Duplikat paket"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (duplicating) Tok.Muted else Tok.Text,
                        )
                    },
                    enabled = !duplicating,
                    leadingIcon = {
                        Icon(
                            Icons.Filled.ContentCopy,
                            contentDescription = null,
                            tint = Tok.Muted,
                            modifier = Modifier.size(Tok.Icon),
                        )
                    },
                    onClick = { menu = false; onDuplicate() },
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            "Hapus paket",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Tok.Danger,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = null,
                            tint = Tok.Danger,
                            modifier = Modifier.size(Tok.Icon),
                        )
                    },
                    onClick = { menu = false; onDelete() },
                )
            }
        }
    }
}

@Composable
fun StickerThumb(file: File, modifier: Modifier = Modifier) {
    var bmp by remember(file.absolutePath, file.lastModified()) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(file.absolutePath, file.lastModified()) {
        bmp = withContext(Dispatchers.IO) { ImageOps.decodeFile(file, maxSide = 256) }
    }
    Box(
        modifier.clip(RoundedCornerShape(Tok.ThumbRadius)).background(Tok.Surface2)
            .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.ThumbRadius)),
        contentAlignment = Alignment.Center,
    ) {
        bmp?.let {
            Image(it.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}

/** Badge peringatan merah kecil di pojok thumbnail grid (Kegedean/Duplikat). */
@Composable
private fun GridBadge(text: String) {
    Box(
        Modifier.clip(CircleShape)
            .background(Tok.Surface2)
            .border(Tok.BorderWidth, Tok.Danger, CircleShape)
            .padding(horizontal = Tok.Space8, vertical = Tok.Space4),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = Tok.Danger,
            maxLines = 1,
        )
    }
}

/** Meta satu baris di bawah thumbnail: "34 frame · 2,1 dtk · 364KB". */
private fun stickerMeta(sticker: StickerItem): String {
    val size = when {
        sticker.sizeBytes < 1024 -> "${sticker.sizeBytes}B"
        sticker.sizeBytes < 1024 * 1024 ->
            "${(sticker.sizeBytes / 1024.0).roundToInt()}KB"
        else -> "%.1fMB".format(sticker.sizeBytes / (1024.0 * 1024.0))
            .replace('.', ',')
    }
    return if (sticker.animated) {
        val seconds = "%.1f".format(sticker.durationMs / 1000f).replace('.', ',')
        "${sticker.frameCount} frame · $seconds dtk · $size"
    } else {
        size
    }
}

@Composable
private fun PackMetaDialog(
    title: String, initialName: String, initialPublisher: String,
    onDismiss: () -> Unit, onConfirm: (String, String) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var publisher by remember { mutableStateOf(initialPublisher) }
    val fieldColors = OutlinedTextFieldDefaults.colors(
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
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(Tok.Radius),
        title = {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = Tok.Text,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Tok.Gap)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(WaSpec.NAME_MAX) },
                    label = { Text("Nama paket") }, singleLine = true,
                    shape = RoundedCornerShape(Tok.RadiusS),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = publisher, onValueChange = { publisher = it.take(WaSpec.NAME_MAX) },
                    label = { Text("Penulis") }, singleLine = true,
                    shape = RoundedCornerShape(Tok.RadiusS),
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            PrimaryButton(
                text = "Simpan",
                height = Tok.ButtonHeightS,
                onClick = { onConfirm(name, publisher) },
            )
        },
        dismissButton = {
            NeutralButton(
                text = "Batal",
                height = Tok.ButtonHeightS,
                onClick = onDismiss,
            )
        },
        containerColor = Tok.Surface,
    )
}

@Composable
private fun PackDetailScreen(
    pack: StickerPack,
    store: PackStore,
    packCount: Int,
    onBack: () -> Unit,
    onEditMeta: (String, String) -> Unit,
    onChanged: () -> Unit,
    onDeleteSticker: (StickerItem) -> Unit,
    onPersistOnly: () -> Unit,
    onNewSticker: (Bitmap) -> Unit,
    onAnimatedSticker: (AnimSource, Boolean) -> Unit,
    onVideoSticker: (Uri, Boolean) -> Unit,
    videoResumeLabel: String?,
    onResumeVideo: () -> Unit,
    onEditSticker: (StickerItem) -> Unit,
    toast: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showEditMeta by remember { mutableStateOf(false) }
    var menuSticker by remember { mutableStateOf<StickerItem?>(null) }
    var emojiSticker by remember { mutableStateOf<StickerItem?>(null) }
    var soundSticker by remember { mutableStateOf<StickerItem?>(null) }
    var showTrayPicker by remember { mutableStateOf(false) }
    var pendingAnimated by remember { mutableStateOf<AnimSource?>(null) }
    var pendingVideoUri by remember { mutableStateOf<Uri?>(null) }
    var pendingStatic by remember { mutableStateOf<Bitmap?>(null) }
    var waStatus by remember(pack.id, pack.imageDataVersion) { mutableStateOf<String?>(null) }
    var waLoaded by remember(pack.id, pack.imageDataVersion) { mutableStateOf(false) }
    var refreshTick by remember { mutableStateOf(0) }
    var duplicateIds by remember(pack.id) { mutableStateOf<Set<String>>(emptySet()) }
    var oversizeIds by remember(pack.id) { mutableStateOf<Set<String>>(emptySet()) }
    var shrinkingId by remember { mutableStateOf<String?>(null) }
    var convertingSound by remember { mutableStateOf(false) }
    var shrinkStage by remember { mutableStateOf("") }
    var shrinkDetail by remember { mutableStateOf("") }
    var shrinkFraction by remember { mutableStateOf<Float?>(null) }
    var waDuplicate by remember { mutableStateOf<Pair<String, String>?>(null) }
    // Guard dobel Tambah ke WA/Business (v1.3.9): terkunci sejak
    // ketukan pertama, termasuk selagi dialog duplikat menunggu
    // keputusan dan selagi layar WhatsApp terbuka; dibuka di semua
    // jalur keluar (blokir validasi, batal dialog, gagal intent,
    // hasil intent kembali).
    var addingToWa by remember { mutableStateOf(false) }
    var duplicateStickerWarn by remember { mutableStateOf<StickerItem?>(null) }
    var deleteConfirm by remember { mutableStateOf<StickerItem?>(null) }

    // Badge duplikat + kegedean dari file AKTUAL di disk (bukan metadata):
    // hash data lama dihitung sekali lalu disimpan (persist saja,
    // image_data_version tidak naik karena isi paket tidak berubah), dan
    // stiker yang melewati batas resmi WA ditandai Kegedean supaya
    // ketahuan sebelum menekan Tambah ke WhatsApp.
    LaunchedEffect(pack.id, pack.imageDataVersion, pack.stickers.size) {
        try {
            val (dups, overs) = withContext(Dispatchers.IO) {
                // Salinan: hapus stiker di UI tidak boleh mengutak-atik
                // list yang sedang diiterasi IO ini (kandidat crash
                // ConcurrentModificationException, audit bagian 2).
                val snapshot = pack.stickers.toList()
                val hashes = resolveStickerHashes(pack.id, snapshot, store)
                if (applyStickerHashes(pack, hashes)) onPersistOnly()
                val fileSizes = snapshot.map { st ->
                    val f = store.stickerFile(pack.id, st.fileName)
                    if (f.exists()) f.length() else -1L
                }
                duplicateStickerIds(snapshot, hashes) to
                    oversizeStickerIndices(pack.animated, snapshot, fileSizes)
                        .mapNotNull { snapshot.getOrNull(it)?.id }.toSet()
            }
            duplicateIds = dups
            oversizeIds = overs
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.log(
                context, "badge",
                "gagal exception=${e.javaClass.simpleName}",
            )
        }
    }

    BackHandler { onBack() }

    LaunchedEffect(pack.id, pack.imageDataVersion, refreshTick) {
        try {
        waStatus = withContext(Dispatchers.IO) {
            val wa = if (WaHelper.isInstalled(context, WaHelper.PKG_WA)) {
                WaHelper.isWhitelisted(context, pack.id, business = false)
            } else null
            val w4b = if (WaHelper.isInstalled(context, WaHelper.PKG_W4B)) {
                WaHelper.isWhitelisted(context, pack.id, business = true)
            } else null
            when {
                wa == true && w4b == true -> "Sudah di WhatsApp dan WhatsApp Business"
                wa == true -> "Sudah di WhatsApp"
                w4b == true -> "Sudah di WhatsApp Business"
                wa == false || w4b == false -> "Belum ditambah ke WhatsApp"
                else -> "WhatsApp tidak terpasang di HP ini"
            }
        }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.log(
                context, "wa",
                "status gagal exception=${e.javaClass.simpleName}",
            )
        }
        waLoaded = true
    }

    fun handleImport(uri: Uri) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { AnimEngine.decodeImport(context, uri) }
            when (result) {
                is ImportResult.Failure -> toast(result.message)
                is ImportResult.Animated -> when {
                    pack.animated && pack.stickers.size >= WaSpec.PACK_MAX ->
                        toast("Paket sudah penuh (${WaSpec.PACK_MAX} stiker, batas WhatsApp).")
                    pack.animated || pack.stickers.isEmpty() ->
                        onAnimatedSticker(result.source, false)
                    else -> pendingAnimated = result.source
                }
                is ImportResult.Static -> {
                    if (pack.stickers.size >= WaSpec.PACK_MAX) {
                        toast("Paket sudah penuh (${WaSpec.PACK_MAX} stiker, batas WhatsApp).")
                        return@launch
                    }
                    val fitted = withContext(Dispatchers.IO) {
                        ImageOps.fitToSticker(result.bitmap)
                    }
                    if (pack.animated && pack.stickers.isNotEmpty()) {
                        pendingStatic = fitted
                    } else {
                        onNewSticker(fitted)
                    }
                }
            }
        }
    }

    fun handleVideoUri(uri: Uri) {
        if (pack.animated && pack.stickers.size >= WaSpec.PACK_MAX) {
            toast("Paket sudah penuh (${WaSpec.PACK_MAX} stiker, batas WhatsApp).")
            return
        }
        // OpenDocument bisa memberi izin persisten; Photo Picker tidak, tapi
        // prosesnya satu sesi picker ini juga (probe/frame/audio membuka
        // Uri berulang selama layar persiapan + ekstraksi).
        try {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (e: Exception) {
            // Picker tidak menawarkan izin persisten; sesi ini cukup.
        }
        if (pack.animated || pack.stickers.isEmpty()) {
            onVideoSticker(uri, false)
        } else {
            pendingVideoUri = uri
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? -> if (uri != null) handleImport(uri) }

    val videoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? -> if (uri != null) handleVideoUri(uri) }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val mime = try {
                context.contentResolver.getType(uri)
            } catch (e: Exception) {
                null
            }
            val name = SoundOps.displayName(context, uri).lowercase()
            val videoExt = listOf(".mp4", ".mov", ".mkv", ".webm", ".3gp", ".m4v")
                .any { name.endsWith(it) }
            if (mime?.startsWith("video/") == true || (mime == null && videoExt)) {
                handleVideoUri(uri)
            } else {
                handleImport(uri)
            }
        }
    }

    val trayPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                val failure = withContext(Dispatchers.IO) {
                    when (val r = ImageOps.decodeUriResult(context, uri, 512)) {
                        is DecodeResult.Failure -> r.message
                        is DecodeResult.Success -> try {
                            val fitted = ImageOps.fitToSticker(r.bitmap)
                            val bytes = ImageOps.encodeTrayPng(fitted)
                                ?: return@withContext "Gambar tray tidak bisa jadi 96x96 PNG <=${WaSpec.TRAY_ENCODE_MAX_BYTES} byte."
                            val dir = store.packDir(pack.id).apply { mkdirs() }
                            File(dir, pack.trayFileName).writeBytes(bytes)
                            null
                        } catch (e: Exception) {
                            DebugLog.log(context, "tray", "gagal exception=${e.javaClass.simpleName}")
                            "Gambar tray gagal diproses: ${e.message ?: "penyimpanan bermasalah"}"
                        }
                    }
                }
                if (failure == null) {
                    pack.trayAuto = false
                    onChanged()
                    toast("Ikon tray diganti dari gambar pilihan.")
                } else {
                    toast(failure)
                }
            }
        }
    }

    // Ringkasan suara aktual per stiker untuk log [wa]:
    // "1:opus/68157B/8059ms,2:-" (format/ukuran/durasi file di disk).
    fun soundLogSummary(): String = pack.stickers.toList().withIndex()
        .joinToString(",") { (i, st) ->
            val soundName = st.soundFileName
            if (soundName == null) {
                "${i + 1}:-"
            } else {
                val f = store.stickerFile(pack.id, soundName)
                val ext = soundName.substringAfterLast('.', "?").lowercase()
                val size = if (f.exists()) f.length() else -1L
                "${i + 1}:$ext/${size}B/${st.soundDurationMs}ms"
            }
        }

    val addToWa = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        addingToWa = false
        refreshTick++
        val error = result.data?.getStringExtra("validation_error")
        val sizes = pack.stickers.toList().joinToString(",") { st ->
            val f = store.stickerFile(pack.id, st.fileName)
            if (f.exists()) f.length().toString() else "-1"
        }
        DebugLog.log(
            context, "wa",
            "hasil tambah resultCode=${result.resultCode} " +
                "validation_error=${error?.take(200) ?: "-"} " +
                "ukuran=[$sizes] batas=${stickerSizeLimit(pack.animated)} " +
                "suara=[${soundLogSummary()}] " +
                "animasi=${pack.animated} versi=${pack.imageDataVersion}",
        )
        if (result.resultCode == Activity.RESULT_OK) {
            toast("Paket ditambah ke WhatsApp.")
        } else {
            toast(
                if (!error.isNullOrBlank()) {
                    "WhatsApp menolak paket: $error Detailnya di Log debug (Tentang)."
                } else {
                    "Penambahan dibatalkan atau ditolak WhatsApp. " +
                        "Detailnya di Log debug (Tentang)."
                }
            )
        }
    }

    fun startAdd(
        targetPackage: String,
        skipDuplicateCheck: Boolean = false,
        continuation: Boolean = false,
    ) {
        when (submitGuardDecision(addingToWa, continuation)) {
            SubmitGuardDecision.IGNORE -> {
                DebugLog.log(
                    context, "wa",
                    "tambah dobel diabaikan target=$targetPackage",
                )
                return
            }
            SubmitGuardDecision.ACQUIRE -> addingToWa = true
            SubmitGuardDecision.CONTINUE -> Unit
        }
        // Salinan: hapus stiker bersamaan tidak mengubah daftar yang
        // sedang divalidasi/dibaca IO di bawah.
        val snapshot = pack.stickers.toList()
        // Ukuran file AKTUAL di disk, bukan metadata sizeBytes: metadata
        // bisa basi, file yang diserve ke WhatsApp adalah yang di disk.
        val fileSizes = snapshot.map { st ->
            val f = store.stickerFile(pack.id, st.fileName)
            if (f.exists()) f.length() else -1L
        }
        val limit = stickerSizeLimit(pack.animated)
        fun blocked(reason: String) {
            addingToWa = false
            DebugLog.log(
                context, "wa",
                "tambah diblokir target=$targetPackage sebab=$reason " +
                    "ukuran=[${fileSizes.joinToString(",")}] batas=$limit " +
                    "suara=[${soundLogSummary()}] " +
                    "animasi=${pack.animated} versi=${pack.imageDataVersion}",
            )
            toast(reason)
        }
        val error = validatePackForWhatsApp(pack.name, pack.publisher, snapshot.size)
        if (error != null) { blocked(error); return }
        val trayFile = store.stickerFile(pack.id, pack.trayFileName)
        val traySize = if (trayFile.exists()) trayFile.length() else -1L
        if (traySize <= 0 || traySize > WaSpec.TRAY_MAX_BYTES) {
            blocked(
                "Ikon tray ${if (traySize <= 0) "belum ada" else "$traySize byte, " +
                    "batas WhatsApp ${WaSpec.TRAY_MAX_BYTES} byte"}. " +
                    "Buka Ganti ikon tray lalu pilih Otomatis/gambar."
            )
            return
        }
        val contentsError = validatePackContents(pack.animated, snapshot, fileSizes)
        if (contentsError != null) {
            blocked(contentsError)
            return
        }
        if (packCount > WaSpec.APP_PACKS_MAX) {
            toast("Peringatan: spesifikasi resmi menyebut maks ${WaSpec.APP_PACKS_MAX} paket per aplikasi; WhatsApp bisa menolak paket ini.")
        }
        scope.launch {
            var handedOffToWa = false
            try {
                // Penjaga duplikat: paket lama yang sudah terlanjur berisi
                // gambar sama persis diperingatkan sebelum intent, dengan
                // pilihan perbaiki otomatis atau lanjut apa adanya.
                if (!skipDuplicateCheck) {
                    val summary = withContext(Dispatchers.IO) {
                        val dupSnapshot = pack.stickers.toList()
                        val hashes = resolveStickerHashes(
                            pack.id, dupSnapshot, store,
                        )
                        if (applyStickerHashes(pack, hashes)) onPersistOnly()
                        if (duplicateGroups(hashes).isEmpty()) {
                            null
                        } else {
                            duplicateSummaryText(dupSnapshot, hashes)
                        }
                    }
                    if (summary != null) {
                        DebugLog.log(
                            context, "wa",
                            "tambah menunggu keputusan duplikat target=$targetPackage " +
                                "ukuran=[${fileSizes.joinToString(",")}] batas=$limit",
                        )
                        waDuplicate = targetPackage to summary
                        return@launch
                    }
                }
                // Migrasi suara lama (m4a/stereo/kegedean) ke Ogg Opus mono
                // 48 kHz sebelum intent, atomik per paket: paket user yang
                // sekarang ditolak WA bisa masuk tanpa buat ulang. Proses
                // ditampilkan jujur lewat layar proses cincin kotak.
                val migration = try {
                    convertingSound = true
                    shrinkStage = "Mengubah suara ke Opus"
                    shrinkDetail = "Suara lama diubah ke Ogg Opus mono 48 kHz"
                    shrinkFraction = 0f
                    withContext(Dispatchers.IO) {
                        migratePackSoundsToOpus(context, pack, store) { done, total ->
                            shrinkDetail = "Suara ${done + 1} dari $total " +
                                "diubah ke Ogg Opus mono 48 kHz"
                            shrinkFraction = if (total > 0) {
                                done.toFloat() / total
                            } else {
                                1f
                            }
                        }
                    }
                } finally {
                    convertingSound = false
                    shrinkStage = ""
                    shrinkDetail = ""
                    shrinkFraction = null
                }
                if (migration.error != null) {
                    blocked(migration.error)
                    return@launch
                }
                if (migration.convertedCount > 0) {
                    val aliveIds = pack.stickers.toList().map { it.id }.toSet()
                    pack.stickers.clear()
                    pack.stickers.addAll(
                        migration.stickers.filter { it.id in aliveIds },
                    )
                    onChanged()
                    WaHelper.notifyPackChanged(context, pack.id)
                    DebugLog.log(
                        context, "wa",
                        "suara dikonversi ke opus jumlah=${migration.convertedCount} " +
                            "suara=[${soundLogSummary()}] " +
                            "versi=${pack.imageDataVersion}",
                    )
                    toast(
                        "${migration.convertedCount} suara diubah ke Opus mono " +
                            "supaya diterima WhatsApp."
                    )
                }
                // File suara dicek aktual (ada + nama aman + magic cocok
                // ekstensi + ukuran <=256.000 + durasi terbaca) di background
                // sebelum intent, supaya suara rusak ketahuan di sini dengan
                // nomor stikernya, bukan ditolak WhatsApp diam-diam.
                val soundSnapshot = pack.stickers.toList()
                val soundError = withContext(Dispatchers.IO) {
                    val checks = soundSnapshot.map { st ->
                        val soundName = st.soundFileName ?: return@map null
                        val f = store.stickerFile(pack.id, soundName)
                        if (!f.exists()) {
                            SoundFileCheck(exists = false, sizeBytes = 0, durationMs = 0)
                        } else {
                            val header = OpusSoundOps.readHeader(f)
                            val magic = soundMagic(header)
                            val ext = soundName.substringAfterLast('.', "")
                                .lowercase()
                            SoundFileCheck(
                                exists = true,
                                sizeBytes = f.length(),
                                durationMs = SoundOps.probeDurationMs(f),
                                magicOk = (ext == "opus" &&
                                    magic == SoundMagic.OGG_OPUS) ||
                                    (ext == "m4a" &&
                                        magic == SoundMagic.MP4_FTYP),
                                channels = if (ext == "opus") {
                                    opusHeadChannels(header)
                                } else {
                                    0
                                },
                            )
                        }
                    }
                    validatePackSounds(soundSnapshot, checks)
                }
                if (soundError != null) {
                    blocked(soundError)
                    return@launch
                }
                DebugLog.log(
                    context, "wa",
                    "tambah dimulai target=$targetPackage " +
                        "ukuran=[${fileSizes.joinToString(",")}] batas=$limit " +
                        "suara=[${soundLogSummary()}] " +
                        "tray=$traySize animasi=${pack.animated} " +
                        "versi=${pack.imageDataVersion}",
                )
                try {
                    addToWa.launch(WaHelper.addPackIntent(pack, targetPackage))
                    handedOffToWa = true
                } catch (e: Exception) {
                    addingToWa = false
                    DebugLog.log(
                        context, "wa",
                        "tambah gagal intent target=$targetPackage " +
                            "exception=${e.javaClass.simpleName}",
                    )
                    toast("WhatsApp tidak ditemukan di HP ini.")
                }
            } catch (e: CancellationException) {
                addingToWa = false
                throw e
            } catch (e: Exception) {
                addingToWa = false
                DebugLog.log(
                    context, "wa",
                    "tambah gagal target=$targetPackage " +
                        "exception=${e.javaClass.simpleName}",
                )
                toast(
                    "Tambah ke WhatsApp gagal: " +
                        "${e.message ?: "penyimpanan bermasalah"}. " +
                        "Detailnya di Log debug (Tentang).",
                )
            } finally {
                // Dialog duplikat menunggu keputusan dan layar WA
                // yang sudah terbuka tetap memegang guard; jalur
                // keluar lain membukanya di sini.
                if (!handedOffToWa && waDuplicate == null) {
                    addingToWa = false
                }
            }
        }

    }

    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = Tok.Margin),
        verticalArrangement = Arrangement.spacedBy(Tok.Gap),
    ) {
        Row(
            Modifier.padding(top = Tok.Space12),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tok.Space8),
        ) {
            AppIconButton(
                icon = Icons.Filled.ArrowBack,
                contentDescription = "Kembali",
                onClick = onBack,
                tint = Tok.Text,
            )
            Column(Modifier.weight(1f)) {
                Text(pack.name, style = MaterialTheme.typography.titleMedium, color = Tok.Text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${pack.publisher} · ${pack.stickers.size}/${WaSpec.PACK_MAX} stiker · " +
                        if (pack.animated) "Animasi" else "Statis",
                    style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            AppIconButton(
                icon = Icons.Filled.Edit,
                contentDescription = "Edit nama paket",
                onClick = { showEditMeta = true },
            )
        }
        if (waLoaded) {
            waStatus?.let {
                StatusText(it, positive = it.startsWith("Sudah"))
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Tok.Radius))
                .background(Tok.Surface)
                .border(Tok.BorderWidth, Tok.Border, RoundedCornerShape(Tok.Radius))
                .padding(Tok.Gap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
        ) {
            StickerThumb(
                store.stickerFile(pack.id, pack.trayFileName),
                Modifier.size(Tok.TraySizeS),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    "Ikon tray",
                    style = MaterialTheme.typography.titleSmall,
                    color = Tok.Text,
                )
                Text(
                    if (pack.trayAuto) "Otomatis dari stiker pertama"
                    else "Pilihan sendiri",
                    style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            NeutralButton(
                text = "Ganti",
                height = Tok.ButtonHeightS,
                onClick = { showTrayPicker = true },
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
        ) {
            PrimaryButton(
                text = if (addingToWa) {
                    "Menyiapkan..."
                } else {
                    "Tambah ke WhatsApp"
                },
                onClick = { startAdd(WaHelper.PKG_WA) },
                modifier = Modifier.weight(1f),
                enabled = !addingToWa,
            )
            if (WaHelper.isInstalled(context, WaHelper.PKG_W4B)) {
                NeutralButton(
                    text = if (addingToWa) "Menyiapkan..." else "Business",
                    onClick = { startAdd(WaHelper.PKG_W4B) },
                    enabled = !addingToWa,
                )
            }
        }
        if (pack.stickers.size < WaSpec.PACK_MIN) {
            Text(
                "Butuh minimal ${WaSpec.PACK_MIN} stiker untuk ditambah ke WhatsApp.",
                style = MaterialTheme.typography.bodySmall,
                color = Tok.Muted,
            )
        }
        if (videoResumeLabel != null) {
            NeutralButton(
                text = videoResumeLabel,
                icon = Icons.Filled.Videocam,
                modifier = Modifier.fillMaxWidth(),
                onClick = onResumeVideo,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
        ) {
            NeutralButton(
                text = "Gambar/GIF",
                icon = Icons.Filled.PhotoLibrary,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (pack.animated && pack.stickers.size >= WaSpec.PACK_MAX) {
                        toast("Paket sudah penuh (${WaSpec.PACK_MAX} stiker, batas WhatsApp).")
                    } else {
                        photoPicker.launch(
                            PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.ImageOnly
                            )
                        )
                    }
                },
            )
            NeutralButton(
                text = "Video",
                icon = Icons.Filled.Videocam,
                modifier = Modifier.weight(1f),
                onClick = {
                    if (pack.stickers.size >= WaSpec.PACK_MAX &&
                        (pack.animated || pack.stickers.isEmpty())
                    ) {
                        toast("Paket sudah penuh (${WaSpec.PACK_MAX} stiker, batas WhatsApp).")
                    } else {
                        videoPicker.launch(
                            PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.VideoOnly
                            )
                        )
                    }
                },
            )
        }
        NeutralButton(
            text = "Pilih file gambar/video",
            icon = Icons.Filled.FolderOpen,
            height = Tok.ButtonHeightS,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                if (pack.stickers.size >= WaSpec.PACK_MAX &&
                    (pack.animated || pack.stickers.isEmpty())
                ) {
                    toast("Paket sudah penuh (${WaSpec.PACK_MAX} stiker, batas WhatsApp).")
                } else {
                    filePicker.launch(arrayOf("image/*", "video/*"))
                }
            },
        )
        if (oversizeIds.isNotEmpty()) {
            val numbers = pack.stickers.toList().withIndex()
                .filter { it.value.id in oversizeIds }
                .joinToString(", ") { (it.index + 1).toString() }
            Text(
                "Stiker $numbers kegedean, melewati batas WhatsApp " +
                    "${stickerSizeLimit(pack.animated)} byte dan akan ditolak. " +
                    "Ketuk stikernya lalu pilih Perkecil.",
                style = MaterialTheme.typography.bodySmall,
                color = Tok.Danger,
            )
        }
        val legacySoundNumbers = pack.stickers.toList().withIndex()
            .filter { (_, st) ->
                val soundName = st.soundFileName
                soundName != null &&
                    (!soundName.endsWith(".opus", ignoreCase = true) ||
                        st.soundSizeBytes > WaSpec.SOUND_MAX_BYTES)
            }
            .map { it.index + 1 }
        if (legacySoundNumbers.isNotEmpty()) {
            Text(
                "Suara stiker ${legacySoundNumbers.joinToString(", ")} masih " +
                    "format lama/besar dan bisa ditolak WhatsApp. Saat " +
                    "Tambah ke WhatsApp, suara itu otomatis diubah ke Ogg " +
                    "Opus mono 48 kHz (maks ${WaSpec.SOUND_MAX_BYTES} byte) " +
                    "tanpa buat ulang paket.",
                style = MaterialTheme.typography.bodySmall,
                color = Tok.Danger,
            )
        }
        if (duplicateIds.isNotEmpty()) {
            Text(
                "Ada gambar duplikat di paket ini (tanda Duplikat). " +
                    "WhatsApp hanya menampilkan satu dari gambar yang sama; " +
                    "hapus salah satu atau perbaiki lewat Tambah ke WhatsApp.",
                style = MaterialTheme.typography.bodySmall,
                color = Tok.Danger,
            )
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionTitle("Stiker", Modifier.weight(1f))
            Text(
                "${pack.stickers.size}/${WaSpec.PACK_MAX}",
                style = MaterialTheme.typography.bodySmall,
                color = Tok.Muted,
            )
        }

        if (pack.stickers.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    "Belum ada stiker",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                )
                Spacer(Modifier.height(Tok.Space4))
                Text(
                    "Ketuk Gambar/GIF atau Video untuk tambah stiker pertama.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Tok.Muted,
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = Tok.Margin),
                horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
                verticalArrangement = Arrangement.spacedBy(Tok.Gap),
            ) {
                items(pack.stickers, key = { it.id }) { sticker ->
                    Column(verticalArrangement = Arrangement.spacedBy(Tok.Space4)) {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(1f)
                                .clickable { menuSticker = sticker }
                        ) {
                            StickerThumb(
                                store.stickerFile(pack.id, sticker.fileName),
                                Modifier.fillMaxSize(),
                            )
                            if (sticker.id in duplicateIds ||
                                sticker.id in oversizeIds
                            ) {
                                Column(
                                    Modifier.align(Alignment.TopStart)
                                        .padding(Tok.Space4),
                                    verticalArrangement =
                                        Arrangement.spacedBy(Tok.Space4),
                                ) {
                                    if (sticker.id in oversizeIds) {
                                        GridBadge("Kegedean")
                                    }
                                    if (sticker.id in duplicateIds) {
                                        GridBadge("Duplikat")
                                    }
                                }
                            }
                            if (sticker.soundFileName != null) {
                                Box(
                                    Modifier.align(Alignment.BottomEnd)
                                        .padding(Tok.Space4)
                                        .size(Tok.ChipHeight)
                                        .clip(CircleShape)
                                        .background(Tok.Surface2)
                                        .border(
                                            Tok.BorderWidth, Tok.Border,
                                            CircleShape,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Filled.VolumeUp,
                                        contentDescription = "Ada suara",
                                        tint = Tok.Text,
                                        modifier = Modifier.size(Tok.IconS),
                                    )
                                }
                            }
                        }
                        Text(
                            stickerMeta(sticker),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (sticker.id in oversizeIds) {
                                Tok.Danger
                            } else {
                                Tok.Muted
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }

    if (shrinkingId != null || convertingSound) {
        ProcessingOverlay(
            stage = shrinkStage,
            detail = shrinkDetail,
            fraction = shrinkFraction,
            onCancel = null,
        )
    }
    }

    if (showEditMeta) {
        PackMetaDialog(
            title = "Edit paket", initialName = pack.name, initialPublisher = pack.publisher,
            onDismiss = { showEditMeta = false },
            onConfirm = { name, publisher ->
                showEditMeta = false
                if (name.isBlank() || publisher.isBlank()) {
                    toast("Nama paket dan penulis wajib diisi.")
                } else onEditMeta(name.trim(), publisher.trim())
            },
        )
    }

    fun doDuplicateSticker(sticker: StickerItem, index: Int) {
        scope.launch {
            var newItem: StickerItem? = null
            val message = try {
                withContext(Dispatchers.IO) {
                    val src = store.stickerFile(
                        pack.id, sticker.fileName,
                    )
                    val id = newId()
                    val fileName = "$id.webp"
                    var soundName: String? = null
                    var soundMissing = false
                    try {
                        src.copyTo(
                            store.stickerFile(pack.id, fileName),
                            overwrite = true,
                        )
                    sticker.soundFileName?.let { sn ->
                        val ext = sn.substringAfterLast('.')
                        val nn = "sound_$id.$ext"
                        val srcSound = store.stickerFile(pack.id, sn)
                        if (srcSound.exists()) {
                            srcSound.copyTo(
                                store.stickerFile(pack.id, nn),
                                overwrite = true,
                            )
                            soundName = nn
                        } else {
                            soundMissing = true
                        }
                    }
                    newItem = if (soundName != null) {
                            sticker.copy(
                                id = id, fileName = fileName,
                                soundFileName = soundName,
                            )
                        } else {
                        sticker.copy(
                            id = id, fileName = fileName,
                            soundFileName = null,
                            soundSizeBytes = 0,
                            soundDurationMs = 0,
                        )
                    }
                    } catch (e: Exception) {
                        // Jangan tinggalkan file yatim
                        // yang tidak tercatat.
                        store.stickerFile(pack.id, fileName)
                            .delete()
                        listOf("opus", "m4a").forEach { ext ->
                            store.stickerFile(
                                pack.id, "sound_$id.$ext",
                            ).delete()
                        }
                        throw e
                    }
                    if (soundMissing) {
                        "Stiker diduplikat tanpa suara: " +
                            "file suara aslinya hilang."
                    } else if (soundName != null) {
                        "Stiker diduplikat beserta suaranya."
                    } else {
                        "Stiker diduplikat."
                    }
                }
            } catch (e: Exception) {
                DebugLog.log(
                    context, "stiker",
                    "duplikat gagal " +
                        "exception=${e.javaClass.simpleName}",
                )
                "Duplikat stiker gagal: " +
                    (e.message ?: "penyimpanan bermasalah")
            }
            newItem?.let { item ->
                pack.stickers.add(
                    (index + 1).coerceIn(0, pack.stickers.size), item,
                )
                onChanged()
            }
            toast(message)
        }
    }

    /**
     * Perkecil stiker kegedean di tempat: decode file tersimpan (frame
     * WebP animasi lewat AnimEngine, statis lewat ImageOps), encode ulang
     * ke target aman (499.000/99.000 byte), tulis atomik tmp+backup+
     * rename, suara lama sekalian diubah ke Ogg Opus mono 48 kHz bila
     * perlu (v1.3.7), hash/ukuran/frame/durasi diperbarui,
     * image_data_version naik + notifyChange provider lewat onChanged.
     */
    fun shrinkSticker(sticker: StickerItem) {
        if (shrinkingId != null) return
        shrinkingId = sticker.id
        shrinkStage = if (sticker.animated) {
            "Membaca frame stiker"
        } else {
            "Memperkecil stiker"
        }
        shrinkDetail = "Target maks ${stickerEncodeLimit(sticker.animated)} byte"
        shrinkFraction = if (sticker.animated) 0f else null
        val number = pack.stickers.indexOfFirst { it.id == sticker.id } + 1
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                val file = store.stickerFile(pack.id, sticker.fileName)
                val oldSize = if (file.exists()) file.length() else -1L
                val encodeLimit = stickerEncodeLimit(sticker.animated)
                try {
                    if (oldSize <= 0) {
                        return@withContext null to
                            "Stiker $number: file-nya hilang, tidak bisa diperkecil."
                    }
                    var frameCount = sticker.frameCount
                    var durationMs = sticker.durationMs
                    val bytes: ByteArray = if (sticker.animated) {
                        val source = AnimEngine.decodeAnimatedFile(file)
                            ?: return@withContext null to
                                "Stiker $number: frame animasinya tidak bisa " +
                                "dibaca untuk diperkecil. Edit ulang stiker itu."
                        val frames512 = source.frames.map { frame ->
                            if (frame.width == WaSpec.STICKER_PX &&
                                frame.height == WaSpec.STICKER_PX
                            ) {
                                frame
                            } else {
                                ImageOps.fitToSticker(frame)
                            }
                        }
                        val encoded = AnimEngine.encodeAnimated(
                            frames512, source.durationsMs,
                        ) { attempt, total ->
                            shrinkStage = "Mengencode stiker animasi"
                            shrinkDetail = "Percobaan $attempt dari $total · " +
                                "target maks ${WaSpec.ANIM_MAX_BYTES} byte"
                            shrinkFraction = encodeSaveFraction(attempt, total)
                        } ?: return@withContext null to
                            "Stiker $number gagal diperkecil ke " +
                            "<=$encodeLimit byte. Edit ulang dengan trim " +
                            "lebih pendek atau frame lebih sedikit."
                        frameCount = encoded.frameCount
                        durationMs = encoded.durationMs
                        encoded.bytes
                    } else {
                        val bmp = ImageOps.decodeFile(file)
                            ?: return@withContext null to
                                "Stiker $number: gambarnya tidak bisa dibaca " +
                                "untuk diperkecil. Edit ulang stiker itu."
                        val fitted = if (bmp.width == WaSpec.STICKER_PX &&
                            bmp.height == WaSpec.STICKER_PX
                        ) {
                            bmp
                        } else {
                            ImageOps.fitToSticker(bmp)
                        }
                        ImageOps.encodeStickerWebp(fitted)?.bytes
                            ?: return@withContext null to
                                "Stiker $number gagal diperkecil ke " +
                                "<=$encodeLimit byte. Edit ulang stiker itu."
                    }
                    if (bytes.size > encodeLimit) {
                        return@withContext null to
                            "Stiker $number hasil perkecil masih " +
                            "${bytes.size} byte, di atas target $encodeLimit byte."
                    }
                    // Tulis atomik: tmp -> backup file lama -> rename final.
                    // Gagal di tengah = file lama dipulihkan, tidak ada
                    // stiker setengah jadi.
                    val tmp = File(file.parentFile, sticker.fileName + ".shrink.tmp")
                    val backup = File(file.parentFile, sticker.fileName + ".shrink.bak")
                    try {
                        tmp.writeBytes(bytes)
                        if (tmp.length() != bytes.size.toLong()) {
                            throw IllegalStateException("tulis tmp tidak utuh")
                        }
                        backup.delete()
                        if (!file.renameTo(backup)) {
                            throw IllegalStateException("backup file lama gagal")
                        }
                        if (!tmp.renameTo(file)) {
                            backup.renameTo(file)
                            throw IllegalStateException("rename hasil perkecil gagal")
                        }
                        backup.delete()
                    } catch (e: Exception) {
                        tmp.delete()
                        if (!file.exists() && backup.exists()) backup.renameTo(file)
                        throw e
                    }
                    var updated = sticker.copy(
                        sizeBytes = bytes.size.toLong(),
                        frameCount = frameCount,
                        durationMs = durationMs,
                        imageHash = sha256Hex(bytes),
                    )
                    // Suara lama (m4a/stereo/kegedean) sekalian diubah ke
                    // Opus supaya perkecil + tambah tidak ditolak WA
                    // karena suara. Gagal konversi tidak membatalkan
                    // perkecil gambar yang sudah berhasil; pesannya jujur
                    // dan Tambah ke WA akan mencoba konversi lagi.
                    var soundNote = ""
                    if (updated.soundFileName != null) {
                        shrinkStage = "Mengubah suara ke Opus"
                        shrinkDetail = "Suara stiker $number diubah ke " +
                            "Ogg Opus mono 48 kHz"
                        shrinkFraction = 0f
                        val singlePack = StickerPack(
                            id = pack.id, name = pack.name,
                            publisher = pack.publisher,
                            stickers = mutableStateListOf(updated),
                            animated = pack.animated,
                        )
                        val migration = migratePackSoundsToOpus(
                            context, singlePack, store,
                        ) { done, total ->
                            shrinkFraction = if (total > 0) {
                                done.toFloat() / total
                            } else {
                                1f
                            }
                        }
                        if (migration.error != null) {
                            soundNote = " Suara belum berhasil diubah ke " +
                                "Opus; Tambah ke WhatsApp akan mencoba lagi."
                            DebugLog.log(
                                context, "perkecil",
                                "suara_gagal stiker=$number " +
                                    "sebab=${migration.error.take(160)}",
                            )
                        } else if (migration.convertedCount > 0) {
                            updated = migration.stickers.first()
                            soundNote = " Suaranya sekalian diubah ke Opus."
                        }
                    }
                    DebugLog.log(
                        context, "perkecil",
                        "ok stiker=$number animasi=${sticker.animated} " +
                            "lama=$oldSize baru=${bytes.size} " +
                            "target=$encodeLimit frame=$frameCount " +
                            "durasiMs=$durationMs suara=${sticker.soundFileName != null}",
                    )
                    updated to
                        "Stiker $number diperkecil: $oldSize -> ${bytes.size} byte." +
                        soundNote + " Sekarang Tambah ke WhatsApp lagi."
                } catch (e: Exception) {
                    DebugLog.log(
                        context, "perkecil",
                        "gagal stiker=$number animasi=${sticker.animated} " +
                            "lama=$oldSize target=$encodeLimit " +
                            "exception=${e.javaClass.simpleName}",
                    )
                    null to "Perkecil stiker $number gagal: " +
                        (e.message ?: "penyimpanan bermasalah")
                } catch (e: OutOfMemoryError) {
                    DebugLog.log(
                        context, "perkecil",
                        "gagal stiker=$number sebab=memori_penuh lama=$oldSize",
                    )
                    null to "Perkecil stiker $number gagal: memori HP penuh. " +
                        "Tutup aplikasi lain lalu coba lagi."
                }
            }
            shrinkingId = null
            shrinkStage = ""
            shrinkDetail = ""
            shrinkFraction = null
            val (updated, message) = outcome
            if (updated != null) {
                val idx = pack.stickers.indexOfFirst { it.id == sticker.id }
                if (idx < 0) {
                    // Stiker dihapus selagi diperkecil: jangan tinggalkan
                    // file yatim hasil rename.
                    store.stickerFile(pack.id, sticker.fileName).delete()
                    toast("Stiker sudah dihapus, perkecil dibatalkan.")
                    return@launch
                }
                pack.stickers[idx] = updated
                oversizeIds = oversizeIds - sticker.id
                onChanged()
                WaHelper.notifyPackChanged(context, pack.id)
            }
            toast(message)
        }
    }

    menuSticker?.let { sticker ->
        val index = pack.stickers.indexOfFirst { it.id == sticker.id }
        AlertDialog(
            onDismissRequest = { menuSticker = null },
            shape = RoundedCornerShape(Tok.Radius),
            title = {
                Text(
                    "Stiker ${index + 1} · ${stickerMeta(sticker)}",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                )
            },
            text = {
                Column {
                    MenuRow(
                        icon = Icons.Filled.Edit,
                        text = "Edit ulang",
                        onClick = { menuSticker = null; onEditSticker(sticker) },
                    )
                    if (sticker.id in oversizeIds ||
                        sticker.sizeBytes > stickerSizeLimit(pack.animated)
                    ) {
                        MenuRow(
                            icon = Icons.Filled.Compress,
                            text = if (shrinkingId == sticker.id) {
                                "Memperkecil..."
                            } else {
                                "Perkecil (kegedean, ${sticker.sizeBytes} byte)"
                            },
                            contentColor = Tok.Danger,
                            enabled = shrinkingId == null,
                            onClick = {
                                menuSticker = null
                                shrinkSticker(sticker)
                            },
                        )
                    }
                    MenuRow(
                        icon = Icons.Filled.ContentCopy,
                        text = "Duplikat",
                        onClick = {
                            menuSticker = null
                            if (pack.stickers.size >= WaSpec.PACK_MAX) {
                                toast("Paket sudah penuh (${WaSpec.PACK_MAX} stiker).")
                            } else {
                                duplicateStickerWarn = sticker
                            }
                        },
                    )
                    Row {
                        MenuRow(
                            icon = Icons.Filled.KeyboardArrowLeft,
                            text = "Geser kiri",
                            modifier = Modifier.weight(1f),
                            enabled = index > 0,
                            onClick = {
                                if (index > 0) {
                                    pack.stickers.removeAt(index)
                                    pack.stickers.add(index - 1, sticker)
                                    onChanged()
                                }
                                menuSticker = null
                            },
                        )
                        MenuRow(
                            icon = Icons.Filled.KeyboardArrowRight,
                            text = "Geser kanan",
                            modifier = Modifier.weight(1f),
                            enabled = index in 0 until pack.stickers.lastIndex,
                            onClick = {
                                if (index in 0 until pack.stickers.lastIndex) {
                                    pack.stickers.removeAt(index)
                                    pack.stickers.add(index + 1, sticker)
                                    onChanged()
                                }
                                menuSticker = null
                            },
                        )
                    }
                    MenuRow(
                        icon = Icons.Filled.Label,
                        text = "Tag emoji" +
                            if (sticker.emojis.isEmpty()) ""
                            else " (${sticker.emojis.joinToString(" ")})",
                        onClick = { menuSticker = null; emojiSticker = sticker },
                    )
                    MenuRow(
                        icon = Icons.Filled.VolumeUp,
                        text = "Suara" +
                            if (sticker.soundFileName == null) " (belum ada)"
                            else " (${formatBytes(sticker.soundSizeBytes)})",
                        onClick = { menuSticker = null; soundSticker = sticker },
                    )
                    MenuRow(
                        icon = Icons.Filled.SaveAlt,
                        text = "Ekspor PNG",
                        onClick = {
                            menuSticker = null
                            scope.launch {
                                val msg = withContext(Dispatchers.IO) {
                                    val bmp = ImageOps.decodeFile(
                                        store.stickerFile(pack.id, sticker.fileName))
                                    if (bmp == null) "File stiker tidak bisa dibaca."
                                    else exportStickerToGallery(
                                        context, bmp, "sstiker-${sticker.id}", webp = false)
                                }
                                toast(msg)
                            }
                        },
                    )
                    MenuRow(
                        icon = Icons.Filled.PhotoLibrary,
                        text = if (sticker.animated) "Ekspor WebP animasi" else "Ekspor WebP",
                        onClick = {
                            menuSticker = null
                            scope.launch {
                                val msg = withContext(Dispatchers.IO) {
                                    if (sticker.animated) {
                                        exportStickerFileToGallery(
                                            context,
                                            store.stickerFile(pack.id, sticker.fileName),
                                            "sstiker-${sticker.id}",
                                        )
                                    } else {
                                        val bmp = ImageOps.decodeFile(
                                            store.stickerFile(pack.id, sticker.fileName))
                                        if (bmp == null) "File stiker tidak bisa dibaca."
                                        else exportStickerToGallery(
                                            context, bmp, "sstiker-${sticker.id}", webp = true)
                                    }
                                }
                                toast(msg)
                            }
                        },
                    )
                    MenuRow(
                        icon = Icons.Filled.Share,
                        text = "Bagikan",
                        onClick = {
                            menuSticker = null
                            if (sticker.animated) {
                                shareStickerFile(
                                    context,
                                    store.stickerFile(pack.id, sticker.fileName),
                                    "sstiker-${sticker.id}",
                                )
                            } else {
                                scope.launch {
                                    val bmp = withContext(Dispatchers.IO) {
                                        ImageOps.decodeFile(store.stickerFile(pack.id, sticker.fileName))
                                    }
                                    if (bmp == null) toast("File stiker tidak bisa dibaca.")
                                    else shareSticker(context, bmp, "sstiker-${sticker.id}")
                                }
                            }
                        },
                    )
                    MenuRow(
                        icon = Icons.Filled.Delete,
                        text = "Hapus",
                        contentColor = Tok.Danger,
                        onClick = {
                            menuSticker = null
                            deleteConfirm = sticker
                        },
                    )
                }
            },
            confirmButton = {
                NeutralButton(
                    text = "Tutup",
                    height = Tok.ButtonHeightS,
                    onClick = { menuSticker = null },
                )
            },
            containerColor = Tok.Surface,
        )
    }

    deleteConfirm?.let { sticker ->
        val number = pack.stickers.toList()
            .indexOfFirst { it.id == sticker.id } + 1
        AlertDialog(
            onDismissRequest = { deleteConfirm = null },
            shape = RoundedCornerShape(Tok.Radius),
            title = {
                Text(
                    "Hapus stiker $number?",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                )
            },
            text = {
                Text(
                    "Stiker ini" +
                        (if (sticker.soundFileName != null) {
                            " beserta suaranya"
                        } else {
                            ""
                        }) +
                        " dihapus dari paket \"${pack.name}\". Sesudah " +
                        "dihapus masih bisa diurungkan lewat tombol " +
                        "Urungkan yang muncul sebentar.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Tok.Muted,
                )
            },
            confirmButton = {
                PrimaryButton(
                    text = "Hapus",
                    height = Tok.ButtonHeightS,
                    onClick = {
                        deleteConfirm = null
                        onDeleteSticker(sticker)
                    },
                )
            },
            dismissButton = {
                NeutralButton(
                    text = "Batal",
                    height = Tok.ButtonHeightS,
                    onClick = { deleteConfirm = null },
                )
            },
            containerColor = Tok.Surface,
        )
    }

    duplicateStickerWarn?.let { sticker ->
        AlertDialog(
            onDismissRequest = { duplicateStickerWarn = null },
            shape = RoundedCornerShape(Tok.Radius),
            title = {
                Text(
                    "Gambar ini sudah ada di paket",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                )
            },
            text = {
                Text(
                    "Duplikat membuat gambar yang sama persis di paket yang " +
                        "sama. WhatsApp hanya menampilkan satu dari gambar " +
                        "yang sama, jadi hasil duplikat seolah hilang di " +
                        "tray" +
                        (if (sticker.soundFileName != null) {
                            ", termasuk suaranya yang ikut tersalin"
                        } else {
                            ""
                        }) +
                        ". Tetap duplikat hanya berguna kalau mau diubah " +
                        "gambarnya sesudah ini.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Tok.Muted,
                )
            },
            confirmButton = {
                NeutralButton(
                    text = "Tetap duplikat",
                    height = Tok.ButtonHeightS,
                    onClick = {
                        duplicateStickerWarn = null
                        val idx = pack.stickers.indexOfFirst { it.id == sticker.id }
                        if (idx >= 0) doDuplicateSticker(sticker, idx)
                    },
                )
            },
            dismissButton = {
                PrimaryButton(
                    text = "Batal",
                    height = Tok.ButtonHeightS,
                    onClick = { duplicateStickerWarn = null },
                )
            },
            containerColor = Tok.Surface,
        )
    }

    waDuplicate?.let { (targetPackage, summary) ->
        AlertDialog(
            onDismissRequest = {
                waDuplicate = null
                addingToWa = false
            },
            shape = RoundedCornerShape(Tok.Radius),
            title = {
                Text(
                    "Ada stiker duplikat di paket",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Tok.Gap)) {
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Tok.Muted,
                    )
                    Text(
                        "Perbaiki otomatis membuang duplikatnya dan " +
                            "mempertahankan yang bersuara; kalau sama-sama " +
                            "bersuara atau sama-sama tidak, yang lebih baru " +
                            "dipertahankan. File gambar dan suara yang " +
                            "dibuang ikut dihapus. Kalau sesudah diperbaiki " +
                            "paket kurang dari ${WaSpec.PACK_MIN} stiker, " +
                            "tambah stiker lain dulu sebelum ke WhatsApp.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Tok.Muted,
                    )
                    PrimaryButton(
                        text = "Perbaiki otomatis",
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            waDuplicate = null
                            scope.launch {
                                try {
                                    val removedItems = withContext(Dispatchers.IO) {
                                        val repairSnapshot =
                                            pack.stickers.toList()
                                        val hashes = resolveStickerHashes(
                                            pack.id, repairSnapshot, store,
                                        )
                                        applyStickerHashes(pack, hashes)
                                        duplicateRepairRemoveIndices(
                                            repairSnapshot, hashes,
                                        ).mapNotNull { idx ->
                                            repairSnapshot.getOrNull(idx)
                                        }
                                    }
                                    val removedIds =
                                        removedItems.map { item -> item.id }.toSet()
                                    pack.stickers.removeAll { item ->
                                        item.id in removedIds
                                    }
                                    // Metadata tersimpan (onChanged) sebelum
                                    // file dibuang.
                                    onChanged()
                                    withContext(Dispatchers.IO) {
                                        removedItems.forEach { item ->
                                            store.stickerFile(
                                                pack.id, item.fileName,
                                            ).delete()
                                            item.soundFileName?.let {
                                                store.stickerFile(pack.id, it)
                                                    .delete()
                                            }
                                        }
                                    }
                                    val removed = removedItems.size
                                    toast(
                                        "Duplikat diperbaiki: $removed stiker " +
                                            "dibuang, yang bersuara/terbaru " +
                                            "dipertahankan.",
                                    )
                                    startAdd(
                                        targetPackage,
                                        continuation = true,
                                    )
                                } catch (e: CancellationException) {
                                    addingToWa = false
                                    throw e
                                } catch (e: Exception) {
                                    addingToWa = false
                                    DebugLog.log(
                                        context, "wa",
                                        "perbaiki duplikat gagal " +
                                            "exception=${e.javaClass.simpleName}",
                                    )
                                    toast(
                                        "Perbaiki duplikat gagal: " +
                                            "${e.message ?: "penyimpanan bermasalah"}. " +
                                            "Coba Tambah ke WhatsApp lagi.",
                                    )
                                }
                            }
                        },
                    )
                    NeutralButton(
                        text = "Lanjut apa adanya",
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            waDuplicate = null
                            startAdd(
                                targetPackage,
                                skipDuplicateCheck = true,
                                continuation = true,
                            )
                        },
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                NeutralButton(
                    text = "Batal",
                    height = Tok.ButtonHeightS,
                    onClick = {
                        waDuplicate = null
                        addingToWa = false
                    },
                )
            },
            containerColor = Tok.Surface,
        )
    }

    emojiSticker?.let { sticker ->
        EmojiTagDialog(
            initial = sticker.emojis,
            onDismiss = { emojiSticker = null },
            onSave = { tags ->
                emojiSticker = null
                val idx = pack.stickers.indexOfFirst { it.id == sticker.id }
                if (idx >= 0) {
                    pack.stickers[idx] = pack.stickers[idx].copy(emojis = tags)
                    onChanged()
                    toast("Tag emoji disimpan (${tags.size}).")
                }
            },
        )
    }

    soundSticker?.let { sticker ->
        SoundDialog(
            pack = pack,
            sticker = sticker,
            store = store,
            onChanged = { updated ->
                val idx = pack.stickers.indexOfFirst { it.id == updated.id }
                if (idx >= 0) {
                    pack.stickers[idx] = updated
                    onChanged()
                }
            },
            onDismiss = { soundSticker = null },
            toast = toast,
        )
    }

    pendingAnimated?.let { source ->
        AlertDialog(
            onDismissRequest = { pendingAnimated = null },
            shape = RoundedCornerShape(Tok.Radius),
            title = {
                Text(
                    "Paket ini statis",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                )
            },
            text = {
                Text(
                    "WhatsApp mewajibkan satu paket satu jenis: statis atau animasi, " +
                        "tidak boleh campur. GIF/WebP animasi ini (${source.frames.size} frame) " +
                        "bisa masuk ke paket animasi baru bernama \"${pack.name} Animasi\".",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Tok.Muted,
                )
            },
            confirmButton = {
                PrimaryButton(
                    text = "Buat paket animasi",
                    height = Tok.ButtonHeightS,
                    onClick = {
                        pendingAnimated = null
                        onAnimatedSticker(source, true)
                    },
                )
            },
            dismissButton = {
                NeutralButton(
                    text = "Batal",
                    height = Tok.ButtonHeightS,
                    onClick = { pendingAnimated = null },
                )
            },
            containerColor = Tok.Surface,
        )
    }

    pendingVideoUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { pendingVideoUri = null },
            shape = RoundedCornerShape(Tok.Radius),
            title = {
                Text(
                    "Paket ini statis",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                )
            },
            text = {
                Text(
                    "WhatsApp mewajibkan satu paket satu jenis: statis atau animasi, " +
                        "tidak boleh campur. Video ini jadi stiker animasi " +
                        "(dengan suara aslinya bila dipilih) di paket animasi baru " +
                        "bernama \"${pack.name} Animasi\".",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Tok.Muted,
                )
            },
            confirmButton = {
                PrimaryButton(
                    text = "Buat paket animasi",
                    height = Tok.ButtonHeightS,
                    onClick = {
                        pendingVideoUri = null
                        onVideoSticker(uri, true)
                    },
                )
            },
            dismissButton = {
                NeutralButton(
                    text = "Batal",
                    height = Tok.ButtonHeightS,
                    onClick = { pendingVideoUri = null },
                )
            },
            containerColor = Tok.Surface,
        )
    }

    pendingStatic?.let { bmp ->
        AlertDialog(
            onDismissRequest = { pendingStatic = null },
            shape = RoundedCornerShape(Tok.Radius),
            title = {
                Text(
                    "Paket ini animasi",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                )
            },
            text = {
                Text(
                    "Gambar ini statis, sedangkan paket ini animasi dan WhatsApp " +
                        "melarang campur. Gambar bisa dijadikan stiker animasi " +
                        "2 frame identik supaya tetap satu jenis.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Tok.Muted,
                )
            },
            confirmButton = {
                PrimaryButton(
                    text = "Jadikan animasi",
                    height = Tok.ButtonHeightS,
                    onClick = {
                        pendingStatic = null
                        onAnimatedSticker(
                            AnimSource(listOf(bmp, bmp), listOf(500, 500), "statis"),
                            false,
                        )
                    },
                )
            },
            dismissButton = {
                NeutralButton(
                    text = "Batal",
                    height = Tok.ButtonHeightS,
                    onClick = { pendingStatic = null },
                )
            },
            containerColor = Tok.Surface,
        )
    }

    if (showTrayPicker) {
        AlertDialog(
            onDismissRequest = { showTrayPicker = false },
            shape = RoundedCornerShape(Tok.Radius),
            title = {
                Text(
                    "Ikon tray 96x96",
                    style = MaterialTheme.typography.titleMedium,
                    color = Tok.Text,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Tok.Gap)) {
                    Text(
                        "Pilih dari stiker paket ini, atau gambar sendiri. " +
                            "Otomatis dari stiker pertama juga bisa dikembalikan.",
                        style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                    )
                    if (pack.stickers.isEmpty()) {
                        Text("Belum ada stiker.", color = Tok.Muted,
                            style = MaterialTheme.typography.bodySmall)
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(4),
                            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
                            verticalArrangement = Arrangement.spacedBy(Tok.GapS),
                        ) {
                            items(pack.stickers, key = { it.id }) { sticker ->
                                Box(
                                    Modifier.aspectRatio(1f)
                                        .clickable {
                                            showTrayPicker = false
                                            scope.launch {
                                                val ok = withContext(Dispatchers.IO) {
                                                    val bmp = ImageOps.decodeFile(
                                                        store.stickerFile(pack.id, sticker.fileName))
                                                        ?: return@withContext false
                                                    val bytes = ImageOps.encodeTrayPng(bmp)
                                                        ?: return@withContext false
                                                    File(store.packDir(pack.id), pack.trayFileName)
                                                        .writeBytes(bytes)
                                                    true
                                                }
                                                if (ok) {
                                                    pack.trayAuto = false
                                                    onChanged()
                                                    toast("Ikon tray diganti dari stiker pilihan.")
                                                } else {
                                                    toast("Gagal membuat ikon tray dari stiker itu.")
                                                }
                                            }
                                        }
                                ) {
                                    StickerThumb(
                                        store.stickerFile(pack.id, sticker.fileName),
                                        Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                        NeutralButton(
                            text = "Dari gambar",
                            height = Tok.ButtonHeightS,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                showTrayPicker = false
                                trayPicker.launch(
                                    PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                        )
                        NeutralButton(
                            text = "Otomatis",
                            height = Tok.ButtonHeightS,
                            modifier = Modifier.weight(1f),
                            onClick = {
                                showTrayPicker = false
                                pack.trayAuto = true
                                onChanged()
                                toast("Ikon tray kembali otomatis dari stiker pertama.")
                            },
                        )
                    }
                }
            },
            confirmButton = {
                NeutralButton(
                    text = "Tutup",
                    height = Tok.ButtonHeightS,
                    onClick = { showTrayPicker = false },
                )
            },
            containerColor = Tok.Surface,
        )
    }
}
