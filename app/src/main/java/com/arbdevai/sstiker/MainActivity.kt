package com.arbdevai.sstiker

import android.app.Activity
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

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
    data object About : Screen
}

@Composable
fun AppRoot() {
    val context = LocalContext.current
    val store = remember { PackStore(context.filesDir) }
    val packs = remember { mutableStateListOf<StickerPack>().apply { addAll(store.load()) } }
    var screen by remember { mutableStateOf<Screen>(Screen.PackList) }
    var editorBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var editorSource by remember { mutableStateOf<AnimSource?>(null) }
    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    LaunchedEffect(Unit) {
        availableUpdate = withContext(Dispatchers.IO) {
            try { Updater.checkLatest(BuildConfig.VERSION_NAME) }
            catch (e: Exception) { null }
        }
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    fun toast(msg: String) { scope.launch { snackbar.showSnackbar(msg) } }
    fun persist() {
        if (!store.save(packs)) toast("Gagal menyimpan data paket ke penyimpanan HP.")
    }

    /** Tray otomatis dari stiker pertama; versi data naik tiap isi berubah. */
    fun refreshTray(pack: StickerPack) {
        pack.imageDataVersion++
        persist()
        val first = pack.stickers.firstOrNull()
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
                        packs.remove(pack)
                        store.deletePackFiles(pack.id)
                        persist()
                        toast("Paket \"${pack.name}\" dihapus.")
                    },
                    onDuplicate = { pack ->
                        scope.launch {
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
                                File(srcDir, pack.trayFileName)
                                    .takeIf { it.exists() }
                                    ?.copyTo(File(dir, newPack.trayFileName), overwrite = true)
                                for (st in pack.stickers) {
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
                                        st.copy(id = nid, fileName = nf, soundFileName = soundName)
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
                            onNewSticker = { bmp ->
                                editorBitmap = bmp
                                screen = Screen.Editor(pack.id, null)
                            },
                            onAnimatedSticker = { source, createNewPack ->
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
                    if (pack == null || bmp == null) {
                        screen = Screen.PackList
                    } else {
                        BackHandler { screen = Screen.PackDetail(pack.id) }
                        EditorScreen(
                            initial = bmp,
                            title = if (s.stickerId == null) "Stiker baru" else "Edit stiker",
                            toast = ::toast,
                            onBack = { screen = Screen.PackDetail(pack.id) },
                            onSave = { rendered ->
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        ImageOps.encodeStickerWebp(rendered)
                                    }
                                    if (result == null) {
                                        // Tetap di editor supaya hasil edit tidak hilang.
                                        toast("Gagal: gambar tidak bisa dikompres ke <=100 KB pada 512x512. Coba potong/zoom lebih dekat atau kurangi detail, lalu Simpan lagi.")
                                        return@launch
                                    }
                                    try {
                                    withContext(Dispatchers.IO) {
                                        val dir = store.packDir(pack.id).apply { mkdirs() }
                                        if (s.stickerId == null) {
                                            val id = newId()
                                            val fileName = "$id.webp"
                                            File(dir, fileName).writeBytes(result.bytes)
                                            pack.stickers.add(
                                                StickerItem(id, fileName, result.bytes.size.toLong())
                                            )
                                        } else {
                                            val idx = pack.stickers.indexOfFirst { it.id == s.stickerId }
                                            if (idx >= 0) {
                                                val old = pack.stickers[idx]
                                                File(dir, old.fileName).writeBytes(result.bytes)
                                                pack.stickers[idx] =
                                                    old.copy(sizeBytes = result.bytes.size.toLong())
                                            }
                                        }
                                    }
                                    } catch (e: Exception) {
                                        DebugLog.log(context, "simpan", "gagal exception=${e.javaClass.simpleName}")
                                        toast("Stiker gagal disimpan: ${e.message ?: "penyimpanan bermasalah"}. Hasil edit masih di editor, coba Simpan lagi.")
                                        return@launch
                                    }
                                    refreshTray(pack)
                                    toast("Stiker tersimpan: ${formatBytes(result.bytes.size.toLong())} (kualitas WebP ${result.quality}).")
                                    screen = Screen.PackDetail(pack.id)
                                }
                            },
                        )
                    }
                }
                is Screen.AnimEditor -> {
                    val pack = packs.firstOrNull { it.id == s.packId }
                    val source = editorSource
                    if (pack == null || source == null) {
                        screen = Screen.PackList
                    } else {
                        BackHandler { screen = Screen.PackDetail(pack.id) }
                        AnimEditorScreen(
                            source = source,
                            title = if (s.stickerId == null) "Stiker animasi baru" else "Edit stiker animasi",
                            toast = ::toast,
                            onBack = { screen = Screen.PackDetail(pack.id) },
                            onSave = { result ->
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) {
                                            val dir = store.packDir(pack.id).apply { mkdirs() }
                                            if (s.stickerId == null) {
                                                val id = newId()
                                                val fileName = "$id.webp"
                                                File(dir, fileName).writeBytes(result.bytes)
                                                pack.stickers.add(
                                                    StickerItem(
                                                        id, fileName,
                                                        result.bytes.size.toLong(),
                                                        animated = true,
                                                        frameCount = result.frameCount,
                                                        durationMs = result.durationMs,
                                                    )
                                                )
                                            } else {
                                                val idx = pack.stickers.indexOfFirst { st ->
                                                    st.id == s.stickerId
                                                }
                                                if (idx >= 0) {
                                                    val old = pack.stickers[idx]
                                                    File(dir, old.fileName)
                                                        .writeBytes(result.bytes)
                                                    pack.stickers[idx] = old.copy(
                                                        sizeBytes = result.bytes.size.toLong(),
                                                        animated = true,
                                                        frameCount = result.frameCount,
                                                        durationMs = result.durationMs,
                                                    )
                                                }
                                            }
                                        }
                                    } catch (e: Exception) {
                                        DebugLog.log(
                                            context, "simpan",
                                            "animasi gagal exception=${e.javaClass.simpleName}",
                                        )
                                        toast(
                                            "Stiker animasi gagal disimpan: " +
                                                "${e.message ?: "penyimpanan bermasalah"}. " +
                                                "Hasil edit masih di editor, coba Simpan lagi."
                                        )
                                        return@launch
                                    }
                                    pack.animated = true
                                    refreshTray(pack)
                                    toast(
                                        "Stiker animasi tersimpan: " +
                                            "${formatBytes(result.bytes.size.toLong())}, " +
                                            "${result.frameCount} frame, " +
                                            "${"%.1f".format(result.durationMs / 1000f)} detik."
                                    )
                                    screen = Screen.PackDetail(pack.id)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PackListScreen(
    packs: List<StickerPack>,
    store: PackStore,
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

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(Tok.Margin)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Sstiker", style = MaterialTheme.typography.headlineSmall, color = Tok.Text)
                    Text(
                        "Editor stiker WhatsApp, tanpa iklan.",
                        style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                    )
                }
                IconButton(onClick = onAbout) {
                    Icon(Icons.Filled.Info, contentDescription = "Tentang dan update", tint = Tok.Muted)
                }
            }
            availableUpdate?.let { info ->
                Text(
                    "Update v${info.version} tersedia - ketuk ikon info untuk unduh.",
                    style = MaterialTheme.typography.bodySmall, color = Tok.Accent,
                    modifier = Modifier.padding(top = Tok.GapS).clickable { onAbout() },
                )
            }
            if (packs.size > WaSpec.APP_PACKS_MAX) {
                Text(
                    "Catatan: spesifikasi resmi WhatsApp menyebut 1-${WaSpec.APP_PACKS_MAX} paket per aplikasi. " +
                        "Kamu punya ${packs.size} paket lokal; paket di atas ${WaSpec.APP_PACKS_MAX} mungkin ditolak WhatsApp saat ditambah.",
                    style = MaterialTheme.typography.bodySmall, color = Tok.Danger,
                    modifier = Modifier.padding(top = Tok.GapS),
                )
            }
            if (packs.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "Belum ada paket.\nKetuk + untuk buat paket pertama.",
                        style = MaterialTheme.typography.bodyMedium, color = Tok.Muted,
                    )
                }
            } else {
                LazyColumn(
                    Modifier.padding(top = Tok.Gap),
                    verticalArrangement = Arrangement.spacedBy(Tok.GapS),
                ) {
                    items(packs, key = { it.id }) { pack ->
                        PackRow(pack, store, onOpen = { onOpen(pack.id) },
                            onDelete = { deleteTarget = pack },
                            onDuplicate = { onDuplicate(pack) })
                    }
                }
            }
        }
        FloatingActionButton(
            onClick = { showCreate = true },
            containerColor = Tok.Accent, contentColor = Tok.OnAccent,
            modifier = Modifier.align(Alignment.BottomEnd).padding(Tok.Margin),
        ) { Icon(Icons.Filled.Add, contentDescription = "Buat paket") }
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
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Hapus paket?") },
            text = { Text("Paket \"${pack.name}\" dan ${pack.stickers.size} stikernya dihapus dari Sstiker. Paket yang sudah masuk WhatsApp tidak ikut terhapus di WhatsApp.") },
            confirmButton = {
                TextButton(onClick = { deleteTarget = null; onDelete(pack) }) {
                    Text("Hapus", color = Tok.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("Batal") }
            },
            containerColor = Tok.Surface,
        )
    }
}

@Composable
private fun PackRow(
    pack: StickerPack, store: PackStore,
    onOpen: () -> Unit, onDelete: () -> Unit, onDuplicate: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Tok.Radius))
            .background(Tok.Surface).clickable { onOpen() }.padding(Tok.Gap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tok.Gap),
    ) {
        StickerThumb(store.stickerFile(pack.id, pack.trayFileName), Modifier.size(52.dp))
        Column(Modifier.weight(1f)) {
            Text(pack.name, style = MaterialTheme.typography.titleMedium, color = Tok.Text,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${pack.publisher} - ${pack.stickers.size}/${WaSpec.PACK_MAX} stiker" +
                    if (pack.animated) " - ANIMASI" else "",
                style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Box {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "Menu paket", tint = Tok.Muted)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(
                    text = { Text("Duplikat paket") },
                    leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null) },
                    onClick = { menu = false; onDuplicate() },
                )
                DropdownMenuItem(
                    text = { Text("Hapus paket") },
                    leadingIcon = { Icon(Icons.Filled.Delete, contentDescription = null) },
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
        modifier.clip(RoundedCornerShape(Tok.RadiusS)).background(Tok.Surface2)
            .border(1.dp, Tok.Outline, RoundedCornerShape(Tok.RadiusS)),
        contentAlignment = Alignment.Center,
    ) {
        bmp?.let {
            Image(it.asImageBitmap(), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}

@Composable
private fun PackMetaDialog(
    title: String, initialName: String, initialPublisher: String,
    onDismiss: () -> Unit, onConfirm: (String, String) -> Unit,
) {
    var name by remember { mutableStateOf(initialName) }
    var publisher by remember { mutableStateOf(initialPublisher) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Tok.GapS)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(WaSpec.NAME_MAX) },
                    label = { Text("Nama paket") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = publisher, onValueChange = { publisher = it.take(WaSpec.NAME_MAX) },
                    label = { Text("Penulis") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(name, publisher) }) { Text("Simpan", color = Tok.Accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Batal") } },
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
    onNewSticker: (Bitmap) -> Unit,
    onAnimatedSticker: (AnimSource, Boolean) -> Unit,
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
    var pendingStatic by remember { mutableStateOf<Bitmap?>(null) }
    var waStatus by remember(pack.id, pack.imageDataVersion) { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableStateOf(0) }

    BackHandler { onBack() }

    LaunchedEffect(pack.id, pack.imageDataVersion, refreshTick) {
        waStatus = withContext(Dispatchers.IO) {
            val wa = if (WaHelper.isInstalled(context, WaHelper.PKG_WA)) {
                WaHelper.isWhitelisted(context, pack.id, business = false)
            } else null
            val w4b = if (WaHelper.isInstalled(context, WaHelper.PKG_W4B)) {
                WaHelper.isWhitelisted(context, pack.id, business = true)
            } else null
            when {
                wa == true && w4b == true -> "Sudah di WhatsApp dan WhatsApp Business."
                wa == true -> "Sudah di WhatsApp."
                w4b == true -> "Sudah di WhatsApp Business."
                wa == false || w4b == false -> "Belum ditambah ke WhatsApp."
                else -> null
            }
        }
    }

    fun handleImport(uri: Uri) {
        scope.launch {
            val result = withContext(Dispatchers.IO) { AnimEngine.decodeImport(context, uri) }
            when (result) {
                is ImportResult.Failure -> toast(result.message)
                is ImportResult.Animated -> when {
                    pack.animated || pack.stickers.isEmpty() ->
                        onAnimatedSticker(result.source, false)
                    else -> pendingAnimated = result.source
                }
                is ImportResult.Static -> {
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

    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? -> if (uri != null) handleImport(uri) }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? -> if (uri != null) handleImport(uri) }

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
                                ?: return@withContext "Gambar tray tidak bisa jadi 96x96 PNG <=50 KB."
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

    val addToWa = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        refreshTick++
        if (result.resultCode == Activity.RESULT_OK) {
            toast("Paket ditambah ke WhatsApp.")
        } else {
            val error = result.data?.getStringExtra("validation_error")
            toast(
                if (!error.isNullOrBlank()) "WhatsApp menolak paket: $error"
                else "Penambahan dibatalkan atau ditolak WhatsApp."
            )
        }
    }

    fun startAdd(targetPackage: String) {
        val error = validatePackForWhatsApp(pack.name, pack.publisher, pack.stickers.size)
        if (error != null) { toast(error); return }
        val trayFile = store.stickerFile(pack.id, pack.trayFileName)
        if (!trayFile.exists() || trayFile.length() == 0L ||
            trayFile.length() > WaSpec.TRAY_MAX_BYTES
        ) {
            toast("Ikon tray belum ada atau terlalu besar. Buka Ganti ikon tray lalu pilih Otomatis/gambar.")
            return
        }
        val fileSizes = pack.stickers.map { st ->
            val f = store.stickerFile(pack.id, st.fileName)
            if (f.exists()) f.length() else -1L
        }
        val contentsError = validatePackContents(pack, fileSizes)
        if (contentsError != null) {
            toast(contentsError)
            return
        }
        if (packCount > WaSpec.APP_PACKS_MAX) {
            toast("Peringatan: spesifikasi resmi menyebut maks ${WaSpec.APP_PACKS_MAX} paket per aplikasi; WhatsApp bisa menolak paket ini.")
        }
        try {
            addToWa.launch(WaHelper.addPackIntent(pack, targetPackage))
        } catch (e: Exception) {
            toast("WhatsApp tidak ditemukan di HP ini.")
        }
    }

    Column(Modifier.fillMaxSize().padding(Tok.Margin)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.ArrowBack, contentDescription = "Kembali", tint = Tok.Text)
            }
            Column(Modifier.weight(1f)) {
                Text(pack.name, style = MaterialTheme.typography.titleMedium, color = Tok.Text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${pack.publisher} - ${pack.stickers.size}/${WaSpec.PACK_MAX} stiker (min ${WaSpec.PACK_MIN})" +
                        if (pack.animated) " - ANIMASI" else "",
                    style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { showEditMeta = true }) {
                Icon(Icons.Filled.Edit, contentDescription = "Edit nama paket", tint = Tok.Muted)
            }
        }
        waStatus?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = Tok.Accent,
                modifier = Modifier.padding(top = Tok.GapS))
        }
        Row(
            Modifier.fillMaxWidth().padding(top = Tok.Gap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
        ) {
            StickerThumb(store.stickerFile(pack.id, pack.trayFileName), Modifier.size(44.dp))
            Column(Modifier.weight(1f)) {
                Text("Ikon tray", style = MaterialTheme.typography.titleSmall, color = Tok.Text)
                Text(
                    if (pack.trayAuto) "Otomatis dari stiker pertama."
                    else "Pilihan sendiri.",
                    style = MaterialTheme.typography.bodySmall, color = Tok.Muted,
                )
            }
            OutlinedButton(
                onClick = { showTrayPicker = true },
                shape = RoundedCornerShape(Tok.RadiusS),
            ) { Text("Ganti", color = Tok.Accent) }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = Tok.Gap),
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
        ) {
            Button(
                onClick = { startAdd(WaHelper.PKG_WA) },
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Tok.Accent, contentColor = Tok.OnAccent),
                shape = RoundedCornerShape(Tok.RadiusS),
            ) { Text("Tambah ke WhatsApp", style = MaterialTheme.typography.titleSmall) }
            if (WaHelper.isInstalled(context, WaHelper.PKG_W4B)) {
                OutlinedButton(
                    onClick = { startAdd(WaHelper.PKG_W4B) },
                    shape = RoundedCornerShape(Tok.RadiusS),
                ) { Text("Business", color = Tok.Accent) }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = Tok.GapS),
            horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
        ) {
            OutlinedButton(
                onClick = {
                    if (pack.stickers.size >= WaSpec.PACK_MAX) {
                        toast("Paket sudah penuh (${WaSpec.PACK_MAX} stiker, batas WhatsApp).")
                    } else {
                        photoPicker.launch(
                            PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.ImageOnly
                            )
                        )
                    }
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(Tok.RadiusS),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, tint = Tok.Accent)
                Text("  Gambar/GIF", color = Tok.Accent)
            }
            OutlinedButton(
                onClick = {
                    if (pack.stickers.size >= WaSpec.PACK_MAX) {
                        toast("Paket sudah penuh (${WaSpec.PACK_MAX} stiker, batas WhatsApp).")
                    } else {
                        filePicker.launch(arrayOf("image/*"))
                    }
                },
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(Tok.RadiusS),
            ) {
                Text("Pilih file", color = Tok.Accent)
            }
        }

        if (pack.stickers.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Belum ada stiker di paket ini.",
                    style = MaterialTheme.typography.bodyMedium, color = Tok.Muted)
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                contentPadding = PaddingValues(top = Tok.Gap),
                horizontalArrangement = Arrangement.spacedBy(Tok.GapS),
                verticalArrangement = Arrangement.spacedBy(Tok.GapS),
            ) {
                items(pack.stickers, key = { it.id }) { sticker ->
                    Column {
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(1f)
                                .clickable { menuSticker = sticker }
                        ) {
                            StickerThumb(
                                store.stickerFile(pack.id, sticker.fileName),
                                Modifier.fillMaxSize(),
                            )
                        }
                        Text(
                            buildString {
                                append(formatBytes(sticker.sizeBytes))
                                if (sticker.animated) {
                                    append(
                                        " - animasi ${sticker.frameCount} frame " +
                                            "${"%.1f".format(sticker.durationMs / 1000f)} dtk"
                                    )
                                }
                                if (sticker.soundFileName != null) append(" - bersuara")
                            },
                            style = MaterialTheme.typography.labelSmall, color = Tok.Muted,
                        )
                        if (sticker.emojis.isNotEmpty()) {
                            Text(
                                sticker.emojis.joinToString(" "),
                                style = MaterialTheme.typography.labelSmall, color = Tok.Muted,
                            )
                        }
                    }
                }
            }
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

    menuSticker?.let { sticker ->
        val index = pack.stickers.indexOfFirst { it.id == sticker.id }
        AlertDialog(
            onDismissRequest = { menuSticker = null },
            title = { Text("Stiker ${index + 1} - ${formatBytes(sticker.sizeBytes)}") },
            text = {
                Column {
                    TextButton(onClick = { menuSticker = null; onEditSticker(sticker) }) {
                        Icon(Icons.Filled.Edit, contentDescription = null, tint = Tok.Accent)
                        Text("  Edit ulang", color = Tok.Text)
                    }
                    TextButton(onClick = {
                        menuSticker = null
                        if (pack.stickers.size >= WaSpec.PACK_MAX) {
                            toast("Paket sudah penuh (${WaSpec.PACK_MAX} stiker).")
                        } else {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    val src = store.stickerFile(pack.id, sticker.fileName)
                                    val id = newId()
                                    val fileName = "$id.webp"
                                    src.copyTo(store.stickerFile(pack.id, fileName), overwrite = true)
                                    pack.stickers.add(index + 1, sticker.copy(id = id, fileName = fileName, soundFileName = null, soundSizeBytes = 0, soundDurationMs = 0))
                                }
                                onChanged()
                                toast("Stiker diduplikat.")
                            }
                        }
                    }) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, tint = Tok.Accent)
                        Text("  Duplikat", color = Tok.Text)
                    }
                    Row {
                        TextButton(
                            onClick = {
                                if (index > 0) {
                                    pack.stickers.removeAt(index)
                                    pack.stickers.add(index - 1, sticker)
                                    onChanged()
                                }
                                menuSticker = null
                            },
                            enabled = index > 0,
                        ) {
                            Icon(Icons.Filled.KeyboardArrowLeft, contentDescription = null, tint = Tok.Accent)
                            Text("Geser kiri", color = Tok.Text)
                        }
                        TextButton(
                            onClick = {
                                if (index in 0 until pack.stickers.lastIndex) {
                                    pack.stickers.removeAt(index)
                                    pack.stickers.add(index + 1, sticker)
                                    onChanged()
                                }
                                menuSticker = null
                            },
                            enabled = index in 0 until pack.stickers.lastIndex,
                        ) {
                            Text("Geser kanan", color = Tok.Text)
                            Icon(Icons.Filled.KeyboardArrowRight, contentDescription = null, tint = Tok.Accent)
                        }
                    }
                    TextButton(onClick = { menuSticker = null; emojiSticker = sticker }) {
                        Icon(Icons.Filled.Label, contentDescription = null, tint = Tok.Accent)
                        Text("  Tag emoji" +
                            if (sticker.emojis.isEmpty()) "" else " (${sticker.emojis.joinToString(" ")})",
                            color = Tok.Text)
                    }
                    TextButton(onClick = { menuSticker = null; soundSticker = sticker }) {
                        Icon(Icons.Filled.VolumeUp, contentDescription = null, tint = Tok.Accent)
                        Text("  Suara" +
                            if (sticker.soundFileName == null) " (belum ada)"
                            else " (${formatBytes(sticker.soundSizeBytes)})",
                            color = Tok.Text)
                    }
                    Row {
                        TextButton(onClick = {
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
                        }) {
                            Icon(Icons.Filled.SaveAlt, contentDescription = null, tint = Tok.Accent)
                            Text("Ekspor PNG", color = Tok.Text)
                        }
                        TextButton(onClick = {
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
                        }) {
                            Icon(Icons.Filled.PhotoLibrary, contentDescription = null, tint = Tok.Accent)
                            Text(
                                if (sticker.animated) "Ekspor WebP animasi" else "Ekspor WebP",
                                color = Tok.Text,
                            )
                        }
                        TextButton(onClick = {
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
                        }) {
                            Icon(Icons.Filled.Share, contentDescription = null, tint = Tok.Accent)
                            Text("Bagikan", color = Tok.Text)
                        }
                    }
                    TextButton(onClick = {
                        menuSticker = null
                        pack.stickers.removeAll { it.id == sticker.id }
                        store.stickerFile(pack.id, sticker.fileName).delete()
                        sticker.soundFileName?.let { store.stickerFile(pack.id, it).delete() }
                        onChanged()
                        toast("Stiker dihapus.")
                    }) {
                        Icon(Icons.Filled.Delete, contentDescription = null, tint = Tok.Danger)
                        Text("  Hapus", color = Tok.Danger)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { menuSticker = null }) { Text("Tutup") }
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
            title = { Text("Paket ini statis") },
            text = {
                Text(
                    "WhatsApp mewajibkan satu paket satu jenis: statis atau animasi, " +
                        "tidak boleh campur. GIF/WebP animasi ini (${source.frames.size} frame) " +
                        "bisa masuk ke paket animasi baru bernama \"${pack.name} Animasi\"."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingAnimated = null
                    onAnimatedSticker(source, true)
                }) { Text("Buat paket animasi", color = Tok.Accent) }
            },
            dismissButton = {
                TextButton(onClick = { pendingAnimated = null }) { Text("Batal") }
            },
            containerColor = Tok.Surface,
        )
    }

    pendingStatic?.let { bmp ->
        AlertDialog(
            onDismissRequest = { pendingStatic = null },
            title = { Text("Paket ini animasi") },
            text = {
                Text(
                    "Gambar ini statis, sedangkan paket ini animasi dan WhatsApp " +
                        "melarang campur. Gambar bisa dijadikan stiker animasi " +
                        "2 frame identik supaya tetap satu jenis."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingStatic = null
                    onAnimatedSticker(
                        AnimSource(listOf(bmp, bmp), listOf(500, 500), "statis"),
                        false,
                    )
                }) { Text("Jadikan animasi", color = Tok.Accent) }
            },
            dismissButton = {
                TextButton(onClick = { pendingStatic = null }) { Text("Batal") }
            },
            containerColor = Tok.Surface,
        )
    }

    if (showTrayPicker) {
        AlertDialog(
            onDismissRequest = { showTrayPicker = false },
            title = { Text("Ikon tray 96x96") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Tok.GapS)) {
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
                        OutlinedButton(
                            onClick = {
                                showTrayPicker = false
                                trayPicker.launch(
                                    PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            shape = RoundedCornerShape(Tok.RadiusS),
                        ) { Text("Dari gambar", color = Tok.Accent) }
                        OutlinedButton(
                            onClick = {
                                showTrayPicker = false
                                pack.trayAuto = true
                                onChanged()
                                toast("Ikon tray kembali otomatis dari stiker pertama.")
                            },
                            shape = RoundedCornerShape(Tok.RadiusS),
                        ) { Text("Otomatis", color = Tok.Accent) }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTrayPicker = false }) { Text("Tutup") }
            },
            containerColor = Tok.Surface,
        )
    }
}
