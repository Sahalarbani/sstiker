package com.arbdevai.sstiker

import androidx.compose.runtime.mutableStateListOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Batas resmi WhatsApp (github.com/WhatsApp/stickers, README Android)
 * dalam BYTE DESIMAL: statis 100.000, animasi 500.000, tray 50.000,
 * suara 256.000 (koreksi v1.3.7; sebelumnya salah 1.000.000). BUKAN
 * kelipatan 1024 — bug v1.3.5: batas lama
 * 500*1024=512.000 meloloskan stiker animasi 508.156 byte yang lalu
 * ditolak WhatsApp (handleStickerPackPreviewResult/failed).
 *
 * *_MAX_BYTES = batas resmi, dipakai validasi sebelum Tambah ke WA dan
 * badge Kegedean. *_ENCODE_MAX_BYTES = target encode Sstiker dengan
 * margin aman 1.000 byte di bawah batas resmi, dipakai semua jalur
 * encode (statis, animasi, tray, suara hasil video) supaya hasil baru
 * tidak pernah mepet/ditolak. File lama yang masih di bawah batas resmi
 * tetap sah dan tidak dipaksa diperkecil.
 */
object WaSpec {
    const val STICKER_PX = 512
    const val STICKER_MAX_BYTES = 100_000
    const val STICKER_ENCODE_MAX_BYTES = 99_000
    const val ANIM_MAX_BYTES = 500_000
    const val ANIM_ENCODE_MAX_BYTES = 499_000
    const val ANIM_MAX_MS = 10_000
    const val ANIM_MIN_FRAME_MS = 8
    const val TRAY_PX = 96
    const val TRAY_MAX_BYTES = 50_000
    const val TRAY_ENCODE_MAX_BYTES = 49_000
    const val PACK_MIN = 3
    const val PACK_MAX = 30
    const val APP_PACKS_MAX = 10
    const val NAME_MAX = 128
    const val EMOJI_MAX = 3
    const val SOUND_MAX_BYTES = 256_000
    const val SOUND_ENCODE_MAX_BYTES = 255_000
    const val SOUND_MAX_MS = 10_000L
    const val AUTHORITY = "com.arbdevai.sstiker.stickercontentprovider"
    const val SOUND_MIN_WA = "2.26.48.10"
}

data class StickerItem(
    val id: String,
    val fileName: String,
    val sizeBytes: Long,
    val emojis: List<String> = emptyList(),
    val soundFileName: String? = null,
    val soundSizeBytes: Long = 0,
    val soundDurationMs: Long = 0,
    val animated: Boolean = false,
    val frameCount: Int = 0,
    val durationMs: Int = 0,
    // SHA-256 isi file WebP (penjaga duplikat v1.3.4). Kosong = data lama
    // belum dihitung; diisi saat dibutuhkan, lihat Duplicate.kt.
    val imageHash: String = "",
)

data class StickerPack(
    val id: String,
    var name: String,
    var publisher: String,
    var imageDataVersion: Int = 1,
    var trayFileName: String = "tray.png",
    var trayAuto: Boolean = true,
    // Snapshot state list (v1.3.8): mutasi UI terlihat recompose dan
    // iterasi tidak melempar ConcurrentModificationException. Pembaca
    // IO tetap wajib bekerja atas salinan toList() (lihat audit 1+2).
    val stickers: MutableList<StickerItem> = mutableStateListOf(),
    val createdAt: Long = System.currentTimeMillis(),
    var animated: Boolean = false,
)

fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

/** Identifier paket untuk WhatsApp: alfanumerik + _-. dan spasi, maks 128. */
fun sanitizeIdentifier(raw: String): String =
    raw.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' || it == ' ' }
        .take(WaSpec.NAME_MAX).ifBlank { "paket" }

/** Validasi paket sebelum ditambah ke WhatsApp. Null = lolos. */
fun validatePackForWhatsApp(name: String, publisher: String, stickerCount: Int): String? {
    if (name.isBlank()) return "Nama paket kosong."
    if (name.length > WaSpec.NAME_MAX) return "Nama paket lebih dari ${WaSpec.NAME_MAX} karakter."
    if (publisher.isBlank()) return "Nama penulis kosong."
    if (publisher.length > WaSpec.NAME_MAX) return "Nama penulis lebih dari ${WaSpec.NAME_MAX} karakter."
    if (stickerCount < WaSpec.PACK_MIN)
        return "Paket baru berisi $stickerCount stiker. WhatsApp mewajibkan minimal ${WaSpec.PACK_MIN} stiker per paket."
    if (stickerCount > WaSpec.PACK_MAX)
        return "Paket berisi $stickerCount stiker. WhatsApp membatasi maksimal ${WaSpec.PACK_MAX} stiker per paket."
    return null
}

/** Batas resmi ukuran file stiker menurut jenis paket (validasi WA). */
fun stickerSizeLimit(animated: Boolean): Int =
    if (animated) WaSpec.ANIM_MAX_BYTES else WaSpec.STICKER_MAX_BYTES

/** Target encode stiker baru/perkecil: margin aman di bawah batas resmi. */
fun stickerEncodeLimit(animated: Boolean): Int =
    if (animated) WaSpec.ANIM_ENCODE_MAX_BYTES else WaSpec.STICKER_ENCODE_MAX_BYTES

/**
 * Indeks stiker yang ukuran file AKTUALnya melebihi batas resmi paket
 * (badge Kegedean di grid). [fileSizes] sejajar urutan stiker; ukuran
 * <=0 (file hilang) bukan kegedean, itu urusan validasi isi.
 */
fun oversizeStickerIndices(pack: StickerPack, fileSizes: List<Long>): List<Int> =
    oversizeStickerIndices(pack.animated, pack.stickers.toList(), fileSizes)

/** Versi atas salinan eksplisit: indeks sejajar [stickers] yang diberikan. */
fun oversizeStickerIndices(
    animated: Boolean,
    stickers: List<StickerItem>,
    fileSizes: List<Long>,
): List<Int> {
    val limit = stickerSizeLimit(animated)
    return stickers.indices.filter { i ->
        val size = fileSizes.getOrElse(i) { -1L }
        size > limit
    }
}

/**
 * Validasi isi paket animasi/statis sebelum tambah ke WhatsApp:
 * homogen (tidak campur), ukuran per file, durasi animasi. Null = lolos.
 * [fileSizes] ukuran file aktual per stiker (0/hilang = -1 dari pemanggil).
 */
fun validatePackContents(pack: StickerPack, fileSizes: List<Long>): String? =
    validatePackContents(pack.animated, pack.stickers.toList(), fileSizes)

/** Versi atas salinan eksplisit: sejajar [fileSizes] dari salinan yang sama. */
fun validatePackContents(
    animated: Boolean,
    stickers: List<StickerItem>,
    fileSizes: List<Long>,
): String? {
    val limit = stickerSizeLimit(animated)
    for ((i, st) in stickers.withIndex()) {
        if (st.animated != animated) {
            return "Stiker ${i + 1} jenisnya beda dari paketnya. Paket tercampur " +
                "stiker statis dan animasi; WhatsApp mewajibkan satu paket satu " +
                "jenis, pisahkan ke paket lain."
        }
        val size = fileSizes.getOrElse(i) { -1L }
        if (size <= 0) {
            return "Stiker ${i + 1}: file-nya hilang. Edit ulang atau hapus stiker itu."
        }
        if (size > limit) {
            return "Stiker ${i + 1} kegedean: $size byte, batas WhatsApp " +
                "$limit byte untuk paket ${if (animated) "animasi" else "statis"}. " +
                "Ketuk stiker itu lalu pilih Perkecil, baru Tambah ke WhatsApp lagi."
        }
        if (animated && (st.frameCount < 2 || st.durationMs !in 1..WaSpec.ANIM_MAX_MS)) {
            return "Stiker ${i + 1}: animasinya tidak valid " +
                "(${st.frameCount} frame, ${st.durationMs} ms). Edit ulang stiker itu."
        }
    }
    return null
}

/** Keadaan file suara aktual di disk, dibaca pemanggil sebelum validasi. */
data class SoundFileCheck(
    val exists: Boolean,
    val sizeBytes: Long,
    val durationMs: Long,
    /** Magic bytes awal file cocok ekstensi (OggS+OpusHead / ftyp). */
    val magicOk: Boolean = true,
    /** Kanal OpusHead untuk .opus; 0 = tidak terbaca/bukan opus. */
    val channels: Int = 0,
)

/**
 * Validasi suara semua stiker sebelum tambah ke WhatsApp (celah audit
 * v1.3.0: sebelumnya file suara hilang/rusak baru ketahuan di WhatsApp).
 * [checks] sejajar urutan stiker; null = stiker tidak tercatat bersuara.
 * Pesan menyebut nomor stikernya supaya user tahu yang mana diperbaiki
 * lewat menu Suara. Null = lolos.
 */
fun validatePackSounds(pack: StickerPack, checks: List<SoundFileCheck?>): String? =
    validatePackSounds(pack.stickers.toList(), checks)

/** Versi atas salinan eksplisit: sejajar [checks] dari salinan yang sama. */
fun validatePackSounds(
    stickers: List<StickerItem>,
    checks: List<SoundFileCheck?>,
): String? {
    for ((i, st) in stickers.withIndex()) {
        val soundName = st.soundFileName ?: continue
        val check = checks.getOrElse(i) { null }
        if (check == null || !check.exists || check.sizeBytes <= 0) {
            return "Stiker ${i + 1}: file suaranya hilang. " +
                "Buka menu Suara stiker itu untuk pasang ulang atau hapus suaranya."
        }
        if (!soundFileNameSafe(soundName)) {
            return "Stiker ${i + 1}: nama file suaranya tidak aman " +
                "(maks ${WaSpec.NAME_MAX} karakter, tanpa '/' atau '..'). " +
                "Pasang ulang lewat menu Suara stiker itu."
        }
        val ext = soundName.substringAfterLast('.', "").lowercase()
        if (!check.magicOk) {
            return "Stiker ${i + 1}: isi file suara tidak cocok ekstensi " +
                ".$ext (format aslinya beda). WhatsApp menolak yang begitu; " +
                "pasang ulang lewat menu Suara stiker itu."
        }
        val error = validateSound(ext, check.sizeBytes, check.durationMs)
        if (error != null) {
            return "Stiker ${i + 1}: suara tidak valid. $error " +
                "Perbaiki lewat menu Suara stiker itu."
        }
    }
    return null
}

/** Urutan kualitas WebP yang dicoba sampai ukuran <= batas. Murni, di-unit-test. */
fun webpQualitySteps(): List<Int> = listOf(90, 80, 70, 60, 50, 40, 32, 25, 18, 12, 8, 5, 2, 0)

/** Keputusan loop kualitas statis: true bila masuk target encode aman. */
fun fitsStickerLimit(sizeBytes: Int): Boolean =
    sizeBytes in 1..WaSpec.STICKER_ENCODE_MAX_BYTES

/** Keputusan encode animasi: true bila masuk target encode aman. */
fun fitsAnimLimit(sizeBytes: Int): Boolean =
    sizeBytes in 1..WaSpec.ANIM_ENCODE_MAX_BYTES

fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    else -> "%.2f MB".format(bytes / (1024.0 * 1024.0))
}

/**
 * Tujuan navigasi sesudah activity/proses dibuat ulang (v1.3.8).
 * Kunci tersimpan: "list", "about", "detail:<packId>",
 * "editor:<packId>", "anim:<packId>", "video:<packId>".
 * Sumber editor/video (bitmap/frame/Uri sesi) hanya hidup di memori,
 * jadi sesudah recreate layar itu jatuh ke detail paketnya — bukan
 * daftar paket — selama paketnya masih ada. Paket hilang = daftar.
 * Murni, di-unit-test.
 */
fun restoredNavTarget(saved: String?, packIds: Set<String>): String {
    if (saved.isNullOrBlank() || saved == "list") return "list"
    if (saved == "about") return "about"
    val parts = saved.split(":")
    val packId = parts.getOrNull(1)
    return if (parts[0] in setOf("detail", "editor", "anim", "video") &&
        packId != null && packId in packIds
    ) {
        "detail:$packId"
    } else {
        "list"
    }
}

/**
 * Sisipkan kembali stiker yang dihapus (Urungkan) di posisi semula,
 * dijepit ke ukuran list sekarang (hapus beruntun bisa menggeser).
 * False bila id sudah ada (urungkan dobel tidak menggandakan).
 * Murni atas list yang diberikan, di-unit-test.
 */
fun reinsertDeletedSticker(
    stickers: MutableList<StickerItem>,
    item: StickerItem,
    index: Int,
): Boolean {
    if (stickers.any { it.id == item.id }) return false
    stickers.add(index.coerceIn(0, stickers.size), item)
    return true
}

/**
 * Keputusan guard dobel submit (v1.3.9). ACQUIRE = ketukan pertama,
 * kunci in-flight. CONTINUE = kelanjutan operasi yang sama (mis.
 * keputusan dialog duplikat sesudah Tambah ke WhatsApp), guard tetap
 * terkunci. IGNORE = ketukan dobel selagi operasi berjalan, diabaikan
 * + dicatat log. Murni, di-unit-test.
 */
enum class SubmitGuardDecision { ACQUIRE, CONTINUE, IGNORE }

fun submitGuardDecision(
    inFlight: Boolean,
    continuation: Boolean = false,
): SubmitGuardDecision = when {
    !inFlight -> SubmitGuardDecision.ACQUIRE
    continuation -> SubmitGuardDecision.CONTINUE
    else -> SubmitGuardDecision.IGNORE
}

/**
 * Pratinjau audio/animasi editor boleh lanjut sesudah lifecycle
 * ON_PAUSE -> ON_RESUME hanya bila sebelumnya memang berputar dan
 * tidak sedang export/simpan (v1.3.9): export yang gagal tidak
 * menghidupkan audio sendiri, user tekan play lagi bila mau.
 * Murni, di-unit-test.
 */
fun previewShouldResume(wasPlayingBeforePause: Boolean, saving: Boolean): Boolean =
    wasPlayingBeforePause && !saving

/** Nama file tahan-sementara selama snackbar Urungkan tampil. */
fun deletedTrashName(stickerId: String, fileName: String): String =
    ".trash-$stickerId-$fileName"

/**
 * Penyimpanan lokal: filesDir/packs.json + filesDir/packs/<id>/ (webp, tray.png, suara).
 * Tanpa Room. Semua akses file paket lewat sini supaya ContentProvider konsisten.
 */
class PackStore(private val filesDir: File) {
    private val indexFile = File(filesDir, "packs.json")

    fun packDir(packId: String): File = File(File(filesDir, "packs"), packId)
    fun stickerFile(packId: String, fileName: String): File = File(packDir(packId), fileName)

    @Synchronized
    fun load(): MutableList<StickerPack> {
        if (!indexFile.exists()) return mutableListOf()
        return try {
            val root = JSONObject(indexFile.readText())
            val arr = root.optJSONArray("packs") ?: JSONArray()
            val out = mutableListOf<StickerPack>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val stickers = mutableStateListOf<StickerItem>()
                val sArr = o.optJSONArray("stickers") ?: JSONArray()
                for (j in 0 until sArr.length()) {
                    val s = sArr.getJSONObject(j)
                    val eArr = s.optJSONArray("emojis") ?: JSONArray()
                    stickers.add(
                        StickerItem(
                            id = s.getString("id"),
                            fileName = s.getString("file"),
                            sizeBytes = s.optLong("size"),
                            emojis = (0 until eArr.length()).map { eArr.getString(it) },
                            soundFileName = s.optString("sound").ifBlank { null },
                            soundSizeBytes = s.optLong("soundSize"),
                            soundDurationMs = s.optLong("soundMs"),
                            animated = s.optBoolean("animated", false),
                            frameCount = s.optInt("frames", 0),
                            durationMs = s.optInt("durationMs", 0),
                            imageHash = s.optString("hash", ""),
                        )
                    )
                }
                out.add(
                    StickerPack(
                        id = o.getString("id"),
                        name = o.optString("name"),
                        publisher = o.optString("publisher"),
                        imageDataVersion = o.optInt("version", 1),
                        trayFileName = o.optString("tray", "tray.png"),
                        trayAuto = o.optBoolean("trayAuto", true),
                        stickers = stickers,
                        createdAt = o.optLong("createdAt"),
                        animated = o.optBoolean("animated", false),
                    )
                )
            }
            out
        } catch (e: Exception) {
            // Jangan diam-diam mengosongkan paket: simpan salinan file rusak
            // supaya tidak tertimpa save berikutnya dan bisa didiagnosis.
            try {
                val backup = File(filesDir, "packs.json.corrupt")
                if (!backup.exists()) indexFile.copyTo(backup)
            } catch (ignored: Exception) {
            }
            mutableListOf()
        }
    }

    @Synchronized
    fun save(packs: List<StickerPack>): Boolean {
        val arr = JSONArray()
        for (p in packs) {
            val sArr = JSONArray()
            for (s in p.stickers.toList()) {
                sArr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("file", s.fileName)
                        .put("size", s.sizeBytes)
                        .put("emojis", JSONArray(s.emojis))
                        .put("sound", s.soundFileName ?: "")
                        .put("soundSize", s.soundSizeBytes)
                        .put("soundMs", s.soundDurationMs)
                        .put("animated", s.animated)
                        .put("frames", s.frameCount)
                        .put("durationMs", s.durationMs)
                        .put("hash", s.imageHash)
                )
            }
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("publisher", p.publisher)
                    .put("version", p.imageDataVersion)
                    .put("tray", p.trayFileName)
                    .put("trayAuto", p.trayAuto)
                    .put("createdAt", p.createdAt)
                    .put("animated", p.animated)
                    .put("stickers", sArr)
            )
        }
        return try {
            indexFile.parentFile?.mkdirs()
            val tmp = File(filesDir, "packs.json.tmp")
            tmp.writeText(JSONObject().put("packs", arr).toString())
            if (tmp.renameTo(indexFile)) {
                true
            } else {
                // rename bisa gagal di filesystem tertentu; tulis langsung.
                indexFile.writeText(tmp.readText())
                tmp.delete()
                true
            }
        } catch (e: Exception) {
            false
        }
    }

    fun deletePackFiles(packId: String) {
        packDir(packId).deleteRecursively()
    }
}

/** Jarak warna: selisih kanal terbesar (alpha diabaikan kecuali transparan). */
fun colorDistance(a: Int, b: Int): Int {
    val dr = kotlin.math.abs(((a shr 16) and 0xFF) - ((b shr 16) and 0xFF))
    val dg = kotlin.math.abs(((a shr 8) and 0xFF) - ((b shr 8) and 0xFF))
    val db = kotlin.math.abs((a and 0xFF) - (b and 0xFF))
    return maxOf(dr, dg, db)
}

/**
 * Flood-fill murni (tongkat ajaib): mask piksel terhubung dari titik awal
 * yang jarak warnanya ke warna awal <= tolerance. Di-unit-test di JVM.
 */
fun floodFillMask(
    pixels: IntArray, width: Int, height: Int,
    startX: Int, startY: Int, tolerance: Int,
): BooleanArray {
    val mask = BooleanArray(width * height)
    if (startX !in 0 until width || startY !in 0 until height) return mask
    val target = pixels[startY * width + startX]
    if ((target ushr 24) == 0) return mask
    val stack = ArrayDeque<Int>()
    val start = startY * width + startX
    stack.addLast(start)
    mask[start] = true
    while (stack.isNotEmpty()) {
        val idx = stack.removeLast()
        val x = idx % width
        val y = idx / width
        val neighbors = intArrayOf(
            if (x > 0) idx - 1 else -1,
            if (x < width - 1) idx + 1 else -1,
            if (y > 0) idx - width else -1,
            if (y < height - 1) idx + width else -1,
        )
        for (n in neighbors) {
            if (n < 0 || mask[n]) continue
            val p = pixels[n]
            if ((p ushr 24) != 0 && colorDistance(p, target) <= tolerance) {
                mask[n] = true
                stack.addLast(n)
            }
        }
    }
    return mask
}
