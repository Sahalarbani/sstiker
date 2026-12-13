package com.arbdevai.sstiker

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

// Batas resmi WhatsApp (github.com/WhatsApp/stickers, README Android).
object WaSpec {
    const val STICKER_PX = 512
    const val STICKER_MAX_BYTES = 100 * 1024
    const val TRAY_PX = 96
    const val TRAY_MAX_BYTES = 50 * 1024
    const val PACK_MIN = 3
    const val PACK_MAX = 30
    const val APP_PACKS_MAX = 10
    const val NAME_MAX = 128
    const val EMOJI_MAX = 3
    const val SOUND_MAX_BYTES = 1024 * 1024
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
)

data class StickerPack(
    val id: String,
    var name: String,
    var publisher: String,
    var imageDataVersion: Int = 1,
    var trayFileName: String = "tray.png",
    var trayAuto: Boolean = true,
    val stickers: MutableList<StickerItem> = mutableListOf(),
    val createdAt: Long = System.currentTimeMillis(),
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

/** Urutan kualitas WebP yang dicoba sampai ukuran <= batas. Murni, di-unit-test. */
fun webpQualitySteps(): List<Int> = listOf(90, 80, 70, 60, 50, 40, 32, 25, 18, 12, 8, 5, 2, 0)

/** Keputusan loop kualitas: true bila ukuran sudah masuk batas. */
fun fitsStickerLimit(sizeBytes: Int): Boolean = sizeBytes in 1..WaSpec.STICKER_MAX_BYTES

fun formatBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
    else -> "%.2f MB".format(bytes / (1024.0 * 1024.0))
}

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
                val stickers = mutableListOf<StickerItem>()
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
            for (s in p.stickers) {
                sArr.put(
                    JSONObject()
                        .put("id", s.id)
                        .put("file", s.fileName)
                        .put("size", s.sizeBytes)
                        .put("emojis", JSONArray(s.emojis))
                        .put("sound", s.soundFileName ?: "")
                        .put("soundSize", s.soundSizeBytes)
                        .put("soundMs", s.soundDurationMs)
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
