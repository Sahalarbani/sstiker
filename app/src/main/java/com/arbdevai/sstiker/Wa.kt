package com.arbdevai.sstiker

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.UriMatcher
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * ContentProvider paket stiker resmi WhatsApp.
 * Kolom dan path persis sample resmi github.com/WhatsApp/stickers
 * (StickerContentProvider.java). Jangan ubah string-nya.
 */
class WaStickerProvider : ContentProvider() {

    private lateinit var matcher: UriMatcher

    override fun onCreate(): Boolean {
        matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
            addURI(WaSpec.AUTHORITY, "metadata", CODE_METADATA)
            addURI(WaSpec.AUTHORITY, "metadata/*", CODE_METADATA_SINGLE)
            addURI(WaSpec.AUTHORITY, "stickers/*", CODE_STICKERS)
            addURI(WaSpec.AUTHORITY, "stickers_asset/*/*", CODE_ASSET)
        }
        return true
    }

    private fun store(): PackStore = PackStore(context!!.filesDir)

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor {
        val packs = store().load()
        return when (matcher.match(uri)) {
            CODE_METADATA -> metadataCursor(uri, packs)
            CODE_METADATA_SINGLE -> {
                val id = uri.lastPathSegment
                metadataCursor(uri, packs.filter { it.id == id })
            }
            CODE_STICKERS -> {
                val id = uri.lastPathSegment
                val pack = packs.firstOrNull { it.id == id }
                val cursor = MatrixCursor(
                    arrayOf(
                        "sticker_file_name",
                        "sticker_emoji",
                        "sticker_accessibility_text",
                        "sticker_sound_file_name",
                    )
                )
                pack?.stickers?.toList()?.forEach { s ->
                    cursor.addRow(
                        arrayOf<Any?>(
                            s.fileName,
                            s.emojis.joinToString(","),
                            "",
                            s.soundFileName ?: "",
                        )
                    )
                }
                cursor.setNotificationUri(context!!.contentResolver, uri)
                cursor
            }
            else -> throw IllegalArgumentException("Unknown URI: $uri")
        }
    }

    private fun metadataCursor(uri: Uri, packs: List<StickerPack>): Cursor {
        val cursor = MatrixCursor(
            arrayOf(
                "sticker_pack_identifier",
                "sticker_pack_name",
                "sticker_pack_publisher",
                "sticker_pack_icon",
                "android_play_store_link",
                "ios_app_download_link",
                "sticker_pack_publisher_email",
                "sticker_pack_publisher_website",
                "sticker_pack_privacy_policy_website",
                "sticker_pack_license_agreement_website",
                "image_data_version",
                "whatsapp_will_not_cache_stickers",
                "animated_sticker_pack",
            )
        )
        for (p in packs) {
            cursor.addRow(
                arrayOf<Any?>(
                    sanitizeIdentifier(p.id),
                    p.name,
                    p.publisher,
                    p.trayFileName,
                    "", "", "", "", "", "",
                    p.imageDataVersion.toString(),
                    0,
                    if (p.animated) 1 else 0,
                )
            )
        }
        cursor.setNotificationUri(context!!.contentResolver, uri)
        return cursor
    }

    private fun assetFile(uri: Uri): File {
        val segments = uri.pathSegments
        if (segments.size != 3) throw IllegalArgumentException("path segments should be 3, uri is: $uri")
        val fileName = segments[2]
        val packId = segments[1]
        // Cegah path traversal lewat packId/fileName dari pemanggil provider.
        val safeSegment = Regex("[A-Za-z0-9._-]+")
        if (!safeSegment.matches(packId) || packId.contains("..") ||
            !safeSegment.matches(fileName) || fileName.contains("..")
        ) {
            throw IllegalArgumentException("bad path segment")
        }
        val packDir = store().packDir(packId).canonicalFile
        val file = File(packDir, fileName).canonicalFile
        if (!file.path.startsWith(packDir.path + File.separator)) {
            throw IllegalArgumentException("path outside pack dir")
        }
        if (!file.exists()) throw FileNotFoundException(file.absolutePath)
        return file
    }

    override fun openAssetFile(uri: Uri, mode: String): AssetFileDescriptor {
        if (matcher.match(uri) != CODE_ASSET) throw IllegalArgumentException("Unknown URI: $uri")
        val file = assetFile(uri)
        return AssetFileDescriptor(
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY),
            0, file.length(),
        )
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (matcher.match(uri) != CODE_ASSET) throw IllegalArgumentException("Unknown URI: $uri")
        return ParcelFileDescriptor.open(assetFile(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = when (matcher.match(uri)) {
        CODE_METADATA -> "vnd.android.cursor.dir/vnd.${WaSpec.AUTHORITY}.metadata"
        CODE_METADATA_SINGLE -> "vnd.android.cursor.item/vnd.${WaSpec.AUTHORITY}.metadata"
        CODE_STICKERS -> "vnd.android.cursor.dir/vnd.${WaSpec.AUTHORITY}.stickers"
        CODE_ASSET -> when {
            uri.lastPathSegment?.endsWith(".png") == true -> "image/png"
            uri.lastPathSegment?.endsWith(".opus") == true -> "audio/ogg"
            uri.lastPathSegment?.endsWith(".m4a") == true -> "audio/mp4"
            else -> "image/webp"
        }
        else -> throw IllegalArgumentException("Unknown URI: $uri")
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException()

    override fun update(
        uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    companion object {
        private const val CODE_METADATA = 1
        private const val CODE_METADATA_SINGLE = 2
        private const val CODE_STICKERS = 3
        private const val CODE_ASSET = 4
    }
}

object WaHelper {
    const val PKG_WA = "com.whatsapp"
    const val PKG_W4B = "com.whatsapp.w4b"

    fun isInstalled(context: Context, pkg: String): Boolean = try {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    fun versionName(context: Context, pkg: String): String? = try {
        context.packageManager.getPackageInfo(pkg, 0).versionName
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    /** Intent resmi tambah paket; user tetap konfirmasi di dialog WhatsApp. */
    fun addPackIntent(pack: StickerPack, targetPackage: String): Intent =
        Intent("com.whatsapp.intent.action.ENABLE_STICKER_PACK").apply {
            setPackage(targetPackage)
            putExtra("sticker_pack_id", sanitizeIdentifier(pack.id))
            putExtra("sticker_pack_authority", WaSpec.AUTHORITY)
            putExtra("sticker_pack_name", pack.name)
        }

    /**
     * Beri tahu WhatsApp bahwa data paket berubah lewat notifyChange URI
     * provider (metadata daftar, metadata paket, daftar stiker paket).
     * Dipakai sebelum paket dihapus dari Sstiker (image_data_version sudah
     * dinaikkan pemanggil) dan sesudahnya, supaya WA membaca ulang dan
     * tray tidak menampilkan paket hantu. Tanpa root, tanpa intent karangan:
     * API resmi memang tidak punya perintah hapus/segarkan paket.
     */
    fun notifyPackChanged(context: Context, packId: String) {
        val resolver = context.contentResolver
        fun providerUri(vararg segments: String): Uri {
            val builder = Uri.Builder().scheme("content").authority(WaSpec.AUTHORITY)
            for (segment in segments) builder.appendPath(segment)
            return builder.build()
        }
        val uris = listOf(
            providerUri("metadata"),
            providerUri("metadata", packId),
            providerUri("stickers", packId),
        )
        for (uri in uris) {
            try {
                resolver.notifyChange(uri, null)
            } catch (e: Exception) {
                // Notifikasi gagal tidak boleh menggagalkan penghapusan lokal.
            }
        }
    }

    /** Buka WhatsApp (atau Business) supaya user menghapus paket lewat Kelola. */
    fun openWhatsApp(context: Context, business: Boolean): Boolean {
        val pkg = if (business) PKG_W4B else PKG_WA
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Cek whitelist resmi: true=sudah ditambah, false=belum, null=tidak bisa dicek. */
    fun isWhitelisted(context: Context, packId: String, business: Boolean): Boolean? {
        val authority = if (business) {
            "com.whatsapp.w4b.provider.sticker_whitelist_check"
        } else {
            "com.whatsapp.provider.sticker_whitelist_check"
        }
        val uri = Uri.Builder()
            .scheme("content")
            .authority(authority)
            .appendPath("is_whitelisted")
            .appendQueryParameter("authority", WaSpec.AUTHORITY)
            .appendQueryParameter("identifier", sanitizeIdentifier(packId))
            .build()
        return try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) return null
                val idx = cursor.getColumnIndex("result")
                if (idx < 0) null else cursor.getInt(idx) == 1
            }
        } catch (e: Exception) {
            null
        }
    }
}

/** Keadaan paket di WhatsApp untuk alur hapus tanpa paket hantu. */
enum class PackWaState { NOT_IN_WA, IN_WA, UNKNOWN }

/**
 * Tentukan peringatan hapus dari hasil whitelist WhatsApp + Business.
 * null = aplikasi tidak terpasang ATAU tidak bisa dicek; pemanggil
 * membedakan lewat [waInstalled]/[w4bInstalled] supaya paket yang belum
 * pernah masuk WA tidak diperingatkan sia-sia, sedangkan keadaan yang
 * benar-benar tidak diketahui tetap diperingatkan (lebih aman).
 */
fun packWaState(
    waInstalled: Boolean, waWhitelisted: Boolean?,
    w4bInstalled: Boolean, w4bWhitelisted: Boolean?,
): PackWaState {
    if (waWhitelisted == true || w4bWhitelisted == true) return PackWaState.IN_WA
    val waKnownAbsent = !waInstalled || waWhitelisted == false
    val w4bKnownAbsent = !w4bInstalled || w4bWhitelisted == false
    return if (waKnownAbsent && w4bKnownAbsent) PackWaState.NOT_IN_WA else PackWaState.UNKNOWN
}
