package com.arbdevai.sstiker

import java.io.File
import java.security.MessageDigest

/**
 * Penjaga duplikat gambar dalam satu paket (v1.3.4).
 *
 * Bukti di HP user: paket "audio" berisi stiker kucing lama tanpa suara +
 * stiker kucing baru bersuara dengan file WebP identik byte-per-byte.
 * WhatsApp hanya menampilkan satu di tray (yang lama, tanpa suara),
 * jadi stiker bersuara seolah hilang. WA menduplikasi berdasarkan isi
 * gambar, jadi penjaga ini memakai SHA-256 isi file WebP.
 *
 * Hash disimpan di packs.json ("hash"); data lama tanpa hash dihitung
 * saat dibutuhkan dari file aktual, tanpa mengubah format lama.
 * Semua keputusan di file ini murni dan di-unit-test.
 */

/** SHA-256 hex huruf kecil dari bytes. */
fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

/** SHA-256 hex dari isi file, dibaca streaming. Null bila file tidak ada. */
fun sha256Hex(file: File): String? {
    if (!file.exists() || file.length() == 0L) return null
    return try {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    } catch (e: Exception) {
        null
    }
}

/**
 * Hash efektif tiap stiker: pakai hash tersimpan bila ukuran file masih
 * sama dengan metadata; selain itu hitung ulang dari file (migrasi data
 * lama + jaga-jaga file berubah di luar app). String kosong = tidak
 * diketahui (file hilang), tidak pernah dianggap duplikat.
 * Mengembalikan daftar hash sejajar [StickerPack.stickers]; pemanggil
 * menulis balik hash baru ke item lalu persist bila ada yang berubah.
 * Harus dipanggil dari background thread (baca file).
 */
fun resolveStickerHashes(pack: StickerPack, store: PackStore): List<String> =
    resolveStickerHashes(pack.id, pack.stickers.toList(), store)

/**
 * Versi atas salinan eksplisit: hash sejajar [stickers] yang diberikan.
 * Salinan dulu: dipanggil dari IO sementara UI bisa menghapus/menambah
 * stiker; iterasi list hidup = kandidat crash lama (audit bagian 2).
 */
fun resolveStickerHashes(
    packId: String,
    stickers: List<StickerItem>,
    store: PackStore,
): List<String> =
    stickers.map { sticker ->
        val file = store.stickerFile(packId, sticker.fileName)
        if (sticker.imageHash.isNotBlank() &&
            file.exists() && file.length() == sticker.sizeBytes
        ) {
            sticker.imageHash
        } else {
            sha256Hex(file) ?: ""
        }
    }

/** Tulis hash hasil resolve ke item. True bila ada yang berubah. */
fun applyStickerHashes(pack: StickerPack, hashes: List<String>): Boolean {
    // Hash sejajar salinan saat resolve; tulis balik dicari per id,
    // bukan per indeks, supaya hapus/tambah di tengah tidak membuat
    // hash menempel ke stiker yang salah.
    val snapshot = pack.stickers.toList()
    var changed = false
    for (i in snapshot.indices) {
        val hash = hashes.getOrElse(i) { "" }
        if (hash.isBlank() || snapshot[i].imageHash == hash) continue
        val idx = pack.stickers.indexOfFirst { it.id == snapshot[i].id }
        if (idx >= 0 && pack.stickers[idx].imageHash != hash) {
            pack.stickers[idx] = pack.stickers[idx].copy(imageHash = hash)
            changed = true
        }
    }
    return changed
}

/**
 * Indeks stiker lain dengan hash gambar sama persis, atau -1.
 * [excludeId] = stiker yang sedang diedit (tidak duplikat dengan dirinya).
 * Hanya di dalam paket ini; hash sama di paket lain boleh.
 */
fun findDuplicateIndex(
    stickers: List<StickerItem>,
    hashes: List<String>,
    newHash: String,
    excludeId: String?,
): Int {
    if (newHash.isBlank()) return -1
    for (i in stickers.indices) {
        if (stickers[i].id == excludeId) continue
        if (hashes.getOrElse(i) { "" } == newHash) return i
    }
    return -1
}

/** Grup duplikat: hash -> indeks, hanya yang berisi >1 stiker. */
fun duplicateGroups(hashes: List<String>): Map<String, List<Int>> =
    hashes.withIndex()
        .filter { it.value.isNotBlank() }
        .groupBy({ it.value }, { it.index })
        .filterValues { it.size > 1 }

/** Id semua stiker yang gambarnya duplikat di paket ini (untuk badge). */
fun duplicateStickerIds(
    stickers: List<StickerItem>,
    hashes: List<String>,
): Set<String> =
    duplicateGroups(hashes).values.flatten()
        .mapNotNull { stickers.getOrNull(it)?.id }
        .toSet()

/**
 * Ganti yang lama disarankan kecuali itu membuang suara: stiker lama
 * bersuara sedangkan yang baru tidak. Baru bersuara + lama tidak =
 * kasus user, ganti jelas benar. Sama-sama bersuara/tidak: ganti juga
 * benar karena WA toh hanya menampilkan satu.
 */
fun replaceRecommended(existingHasSound: Boolean, newHasSound: Boolean): Boolean =
    !(existingHasSound && !newHasSound)

/** Kalimat konteks suara untuk dialog duplikat. */
fun duplicateSoundContext(existingHasSound: Boolean, newHasSound: Boolean): String =
    when {
        newHasSound && !existingHasSound ->
            "Stiker lama belum ada suaranya, yang baru ini ada suaranya. " +
                "Kalau diganti, stiker bersuara yang tampil di WhatsApp."
        existingHasSound && !newHasSound ->
            "Stiker lama ada suaranya, yang baru ini tidak. " +
                "Kalau diganti, suara lama ikut hilang."
        existingHasSound && newHasSound ->
            "Keduanya ada suaranya. Kalau diganti, suara stiker lama " +
                "digantikan suara yang baru."
        else ->
            "Keduanya belum ada suaranya."
    }

/**
 * Urutan id sesudah pilihan duplikat, murni untuk unit test.
 * - Ganti + stiker baru: yang baru menempati posisi stiker lama.
 * - Ganti + edit stiker yang sudah ada ([selfId] bukan null): stiker
 *   yang diedit tetap di posisinya, duplikat lama dibuang.
 * - Tetap keduanya: stiker baru ditambah di akhir / edit tidak berubah.
 */
fun duplicateResolvedOrder(
    ids: List<String>,
    duplicateId: String,
    selfId: String?,
    newId: String,
    replace: Boolean,
): List<String> {
    if (!replace) {
        return if (selfId == null) ids + newId else ids
    }
    return if (selfId == null) {
        ids.map { if (it == duplicateId) newId else it }
    } else {
        ids.filter { it != duplicateId }
    }
}

/**
 * Perbaikan otomatis paket yang sudah terlanjur duplikat: per grup
 * pertahankan yang bersuara; bila sama-sama bersuara/tidak, pertahankan
 * yang lebih baru (indeks terbesar, terakhir ditambahkan). Mengembalikan
 * indeks yang dibuang, urut menurun supaya aman di-removeAt berurutan.
 */
fun duplicateRepairRemoveIndices(
    stickers: List<StickerItem>,
    hashes: List<String>,
): List<Int> {
    val remove = mutableListOf<Int>()
    for ((_, indices) in duplicateGroups(hashes)) {
        val keep = indices.maxWithOrNull(
            compareBy<Int>(
                { if (stickers.getOrNull(it)?.soundFileName != null) 1 else 0 },
                { it },
            )
        ) ?: continue
        remove += indices.filter { it != keep }
    }
    return remove.sortedDescending()
}

/** Ringkasan grup duplikat untuk dialog Tambah ke WhatsApp. */
fun duplicateSummaryText(
    stickers: List<StickerItem>,
    hashes: List<String>,
): String {
    val groups = duplicateGroups(hashes)
    val total = groups.values.sumOf { it.size }
    val bersuara = groups.values.flatten()
        .count { stickers.getOrNull(it)?.soundFileName != null }
    return "Paket ini berisi $total stiker dengan gambar yang sama persis " +
        "(${groups.size} gambar duplikat" +
        (if (bersuara > 0) ", $bersuara di antaranya bersuara" else "") +
        "). WhatsApp hanya menampilkan satu dari gambar yang sama, " +
        "jadi sisanya seolah hilang di tray."
}
