package com.arbdevai.sstiker

import java.io.ByteArrayOutputStream

/**
 * Parser + mux WebP animasi murni Kotlin (tanpa Android, tanpa NDK).
 *
 * Latar: frame stiker di-encode statis satu per satu (mis. Bitmap.compress
 * WEBP_LOSSY menghasilkan chunk ALPH+VP8, atau VP8L untuk lossless), lalu
 * chunk gambarnya dibungkus ulang menjadi ANMF. Cara ini terbukti bisa
 * didecode libwebp dengan alpha utuh dan strukturnya sama dengan animated
 * WebP buatan Pillow/libwebp, jadi tidak perlu encoder animasi native.
 *
 * Format (WebP Container Specification, semua integer little-endian,
 * chunk berukuran ganjil diikuti 1 byte padding):
 * - VP8X (10 byte): flags 1 byte (alpha 0x10, animation 0x02), reserved
 *   3 byte, canvas width-1 dan height-1 masing-masing 24-bit.
 * - ANIM (6 byte): background color BGRA 4 byte, loop count uint16
 *   (0 = loop selamanya).
 * - ANMF: header 16 byte = x/2, y/2, width-1, height-1, duration ms,
 *   masing-masing 24-bit, lalu flags 1 byte (bit0: 1 = dispose ke
 *   background, bit1: 1 = no-blend/overwrite, 0 = alpha blending),
 *   diikuti sub-chunk ALPH (opsional) dan VP8 /VP8L.
 *   PERHATIAN: x dan y disimpan DIBAGI 2 (offset frame selalu genap).
 *   Terverifikasi dari file buatan Pillow: perubahan piksel di rect
 *   (x=4, y=6, w=6, h=4) menghasilkan ANMF mentah x=2, y=3, w-1=5, h-1=3.
 *
 * Semua parsing bounds-checked: input rusak/tidak valid menghasilkan
 * null, tidak pernah melempar exception.
 */

/** Satu frame animasi; [staticWebp] adalah RIFF WebP utuh siap decode. */
class WebPFrameChunk(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val durationMs: Int,
    /** true = frame di-alpha-blend di atas canvas; false = overwrite. */
    val blend: Boolean,
    /** true = setelah ditampilkan, rect frame dibersihkan ke background. */
    val disposeToBackground: Boolean,
    /**
     * WebP statis utuh untuk frame ini (RIFF/WEBP + chunk gambar; VP8X
     * ditambahkan bila ada ALPH, dengan canvas = ukuran frame), siap
     * diberikan ke BitmapFactory. Ini rect frame mentah apa adanya:
     * frame sub-rect TIDAK dikomposit ke canvas penuh, dan blend/dispose
     * tidak diterapkan — pemanggil yang butuh gambar final harus
     * mengomposit sendiri memakai x/y/blend/disposeToBackground.
     */
    val staticWebp: ByteArray,
)

/** Ringkasan animated WebP. */
class WebPAnimInfo(
    val width: Int,
    val height: Int,
    val frameCount: Int,
    val durationsMs: List<Int>,
    val totalDurationMs: Int,
    val hasAlpha: Boolean,
    /** 0 = loop selamanya. */
    val loopCount: Int,
)

object WebPAnim {

    private const val FLAG_ALPHA = 0x10
    private const val FLAG_ANIMATION = 0x02
    private const val ANMF_DISPOSE_TO_BACKGROUND = 0x01
    private const val ANMF_NO_BLEND = 0x02

    /** Nilai maksimum field 24-bit (canvas-1, durasi). */
    private const val MAX_24BIT = 0xFFFFFF

    fun isWebP(bytes: ByteArray): Boolean =
        bytes.size >= 12 &&
            fourCcEquals(bytes, 0, "RIFF") &&
            fourCcEquals(bytes, 8, "WEBP")

    /**
     * Info animated WebP, atau null bila bukan WebP animasi valid
     * (termasuk WebP statis: tidak ada ANIM/ANMF).
     */
    fun parseInfo(bytes: ByteArray): WebPAnimInfo? {
        val anim = parseAnimated(bytes) ?: return null
        val durations = anim.frames.map { it.durationMs }
        return WebPAnimInfo(
            width = anim.width,
            height = anim.height,
            frameCount = anim.frames.size,
            durationsMs = durations,
            totalDurationMs = durations.sumOf { it.toLong() }
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            hasAlpha = anim.hasAlpha,
            loopCount = anim.loopCount,
        )
    }

    /**
     * Frame-frame animated WebP, atau null bila bukan WebP animasi valid.
     * Lihat [WebPFrameChunk.staticWebp] soal semantik sub-rect/blend.
     */
    fun parseFrames(bytes: ByteArray): List<WebPFrameChunk>? {
        val anim = parseAnimated(bytes) ?: return null
        return anim.frames.map { frame ->
            WebPFrameChunk(
                x = frame.x,
                y = frame.y,
                width = frame.width,
                height = frame.height,
                durationMs = frame.durationMs,
                blend = frame.blend,
                disposeToBackground = frame.disposeToBackground,
                staticWebp = buildStaticWebp(bytes, frame),
            )
        }
    }

    /**
     * Gabungkan WebP statis per frame menjadi animated WebP canvas
     * [width] x [height]. Tiap frame full-canvas di (0,0), no-blend,
     * no-disposal; background ANIM transparan; VP8X flag animation
     * (+alpha bila ada frame ber-ALPH atau VP8L ber-alpha).
     *
     * Chunk metadata frame statis (ICCP/EXIF/XMP/dll) dibuang; yang
     * dibawa hanya ALPH (bila ada) dan chunk gambar VP8 /VP8L.
     *
     * Null bila input tidak valid: frame < 2, jumlah durasi tidak sama
     * dengan jumlah frame, durasi di luar 0..0xFFFFFF, loopCount di luar
     * 0..65535, canvas di luar 1..0x1000000, frame bukan WebP statis
     * (termasuk frame yang sendiri animasi), chunk gambar hilang/ganda,
     * atau dimensi frame != canvas sejauh bisa dicek dari header
     * VP8X/VP8/VP8L.
     */
    fun mux(
        width: Int,
        height: Int,
        staticFrames: List<ByteArray>,
        durationsMs: List<Int>,
        loopCount: Int = 0,
    ): ByteArray? {
        if (width !in 1..(MAX_24BIT + 1) || height !in 1..(MAX_24BIT + 1)) return null
        if (staticFrames.size < 2 || durationsMs.size != staticFrames.size) return null
        if (loopCount !in 0..0xFFFF) return null
        if (durationsMs.any { it !in 0..MAX_24BIT }) return null

        val frames = ArrayList<StaticFrame>(staticFrames.size)
        var hasAlpha = false
        for (static in staticFrames) {
            val frame = parseStaticFrame(static, width, height) ?: return null
            if (frame.hasAlpha) hasAlpha = true
            frames.add(frame)
        }

        val body = ByteArrayOutputStream()
        // VP8X
        val vp8x = ByteArray(10)
        val vp8xFlags = FLAG_ANIMATION or (if (hasAlpha) FLAG_ALPHA else 0)
        vp8x[0] = vp8xFlags.toByte()
        writeU24Le(vp8x, 4, width - 1)
        writeU24Le(vp8x, 7, height - 1)
        writeChunk(body, "VP8X", vp8x)
        // ANIM: background transparan (BGRA 0,0,0,0) + loop count.
        val anim = ByteArray(6)
        anim[4] = (loopCount and 0xFF).toByte()
        anim[5] = ((loopCount ushr 8) and 0xFF).toByte()
        writeChunk(body, "ANIM", anim)
        // ANMF per frame.
        for ((index, frame) in frames.withIndex()) {
            val payload = ByteArrayOutputStream()
            val header = ByteArray(16)
            // x/2 = 0, y/2 = 0 (full-canvas).
            writeU24Le(header, 6, width - 1)
            writeU24Le(header, 9, height - 1)
            writeU24Le(header, 12, durationsMs[index])
            header[15] = ANMF_NO_BLEND.toByte() // no-blend, no-disposal
            payload.write(header)
            if (frame.alph != null) writeChunk(payload, "ALPH", frame.alph)
            writeChunk(payload, frame.imageFourCc, frame.image)
            writeChunk(body, "ANMF", payload.toByteArray())
        }
        return wrapRiff(body.toByteArray())
    }

    // ------------------------------------------------------------------
    // Parsing internal
    // ------------------------------------------------------------------

    private class Chunk(val fourCc: String, val payloadOffset: Int, val size: Int)

    private class RawFrame(
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val durationMs: Int,
        val blend: Boolean,
        val disposeToBackground: Boolean,
        val alph: ByteArray?,
        val image: Chunk,
    )

    private class Animated(
        val width: Int,
        val height: Int,
        val hasAlpha: Boolean,
        val loopCount: Int,
        val frames: List<RawFrame>,
    )

    private class StaticFrame(
        val alph: ByteArray?,
        val imageFourCc: String,
        val image: ByteArray,
        val hasAlpha: Boolean,
    )

    private fun parseAnimated(bytes: ByteArray): Animated? {
        val chunks = topLevelChunks(bytes) ?: return null
        var vp8x: Chunk? = null
        var anim: Chunk? = null
        val anmfs = ArrayList<Chunk>()
        for (chunk in chunks) {
            when (chunk.fourCc) {
                "VP8X" -> {
                    if (vp8x != null || chunk.size != 10) return null
                    vp8x = chunk
                }
                "ANIM" -> {
                    if (anim != null || chunk.size != 6) return null
                    anim = chunk
                }
                "ANMF" -> anmfs.add(chunk)
                // Chunk lain (ICCP/EXIF/XMP/...) diabaikan.
            }
        }
        // Animated WebP wajib VP8X (canvas) + ANIM + minimal 1 ANMF.
        // WebP statis tidak punya ANIM/ANMF -> null di sini.
        if (vp8x == null || anim == null || anmfs.isEmpty()) return null

        val flags = bytes[vp8x.payloadOffset].toInt() and 0xFF
        val canvasWidth = readU24Le(bytes, vp8x.payloadOffset + 4) + 1
        val canvasHeight = readU24Le(bytes, vp8x.payloadOffset + 7) + 1
        val loopCount = readU16Le(bytes, anim.payloadOffset + 4)

        var hasAlpha = flags and FLAG_ALPHA != 0
        val frames = ArrayList<RawFrame>(anmfs.size)
        for (anmf in anmfs) {
            val frame = parseAnmf(bytes, anmf, canvasWidth, canvasHeight) ?: return null
            if (frame.alph != null) hasAlpha = true
            if (frame.image.fourCc == "VP8L" &&
                vp8lAlphaUsed(bytes, frame.image.payloadOffset, frame.image.size) == true
            ) {
                hasAlpha = true
            }
            frames.add(frame)
        }
        return Animated(canvasWidth, canvasHeight, hasAlpha, loopCount, frames)
    }

    private fun parseAnmf(bytes: ByteArray, anmf: Chunk, canvasWidth: Int, canvasHeight: Int): RawFrame? {
        if (anmf.size < 16) return null
        val p = anmf.payloadOffset
        // x dan y disimpan dibagi 2.
        val x = readU24Le(bytes, p) * 2
        val y = readU24Le(bytes, p + 3) * 2
        val width = readU24Le(bytes, p + 6) + 1
        val height = readU24Le(bytes, p + 9) + 1
        val durationMs = readU24Le(bytes, p + 12)
        val flags = bytes[p + 15].toInt() and 0xFF
        if (x + width > canvasWidth || y + height > canvasHeight) return null

        val subChunks = chunkList(bytes, p + 16, p + anmf.size) ?: return null
        var alph: ByteArray? = null
        var image: Chunk? = null
        for (sub in subChunks) {
            when (sub.fourCc) {
                "ALPH" -> {
                    if (alph != null) return null
                    alph = bytes.copyOfRange(sub.payloadOffset, sub.payloadOffset + sub.size)
                }
                "VP8 ", "VP8L" -> {
                    if (image != null) return null
                    image = sub
                }
                // ANMF hanya boleh berisi ALPH + VP8/VP8L.
                else -> return null
            }
        }
        if (image == null) return null
        return RawFrame(
            x = x,
            y = y,
            width = width,
            height = height,
            durationMs = durationMs,
            blend = flags and ANMF_NO_BLEND == 0,
            disposeToBackground = flags and ANMF_DISPOSE_TO_BACKGROUND != 0,
            alph = alph,
            image = image,
        )
    }

    /**
     * Ekstrak ALPH + chunk gambar dari satu WebP statis untuk [mux],
     * sekaligus memvalidasi dimensinya terhadap canvas sejauh header
     * memungkinkan. Null bila tidak valid.
     */
    private fun parseStaticFrame(bytes: ByteArray, canvasWidth: Int, canvasHeight: Int): StaticFrame? {
        val chunks = topLevelChunks(bytes) ?: return null
        var alph: ByteArray? = null
        var image: Chunk? = null
        var vp8xAlpha = false
        for (chunk in chunks) {
            when (chunk.fourCc) {
                "VP8X" -> {
                    if (chunk.size != 10) return null
                    val flags = bytes[chunk.payloadOffset].toInt() and 0xFF
                    if (flags and FLAG_ANIMATION != 0) return null // frame animasi
                    vp8xAlpha = flags and FLAG_ALPHA != 0
                    val w = readU24Le(bytes, chunk.payloadOffset + 4) + 1
                    val h = readU24Le(bytes, chunk.payloadOffset + 7) + 1
                    if (w != canvasWidth || h != canvasHeight) return null
                }
                "ANIM", "ANMF" -> return null // bukan statis
                "ALPH" -> {
                    if (alph != null) return null
                    alph = bytes.copyOfRange(chunk.payloadOffset, chunk.payloadOffset + chunk.size)
                }
                "VP8 ", "VP8L" -> {
                    if (image != null) return null
                    image = chunk
                }
                // Metadata (ICCP/EXIF/XMP/...) dibuang.
            }
        }
        if (image == null) return null

        // Cek dimensi dari header bitstream bila bisa dibaca.
        val dims = when (image.fourCc) {
            "VP8 " -> vp8Dimensions(bytes, image.payloadOffset, image.size)
            else -> vp8lDimensions(bytes, image.payloadOffset, image.size)
        }
        if (dims != null && (dims.first != canvasWidth || dims.second != canvasHeight)) return null

        val imageBytes = bytes.copyOfRange(image.payloadOffset, image.payloadOffset + image.size)
        val hasAlpha = alph != null || vp8xAlpha ||
            (image.fourCc == "VP8L" &&
                vp8lAlphaUsed(bytes, image.payloadOffset, image.size) == true)
        return StaticFrame(alph, image.fourCc, imageBytes, hasAlpha)
    }

    // ------------------------------------------------------------------
    // Header bitstream (hanya dimensi + alpha, bukan decode)
    // ------------------------------------------------------------------

    /**
     * Dimensi VP8 lossy: frame tag 3 byte, magic 9D 01 2A, lalu width
     * dan height masing-masing 14 bit (2 bit scale di atasnya).
     * Null bila header tidak bisa dibaca (payload pendek/magic salah).
     */
    private fun vp8Dimensions(bytes: ByteArray, offset: Int, size: Int): Pair<Int, Int>? {
        if (size < 10) return null
        if ((bytes[offset + 3].toInt() and 0xFF) != 0x9D ||
            (bytes[offset + 4].toInt() and 0xFF) != 0x01 ||
            (bytes[offset + 5].toInt() and 0xFF) != 0x2A
        ) {
            return null
        }
        val width = readU16Le(bytes, offset + 6) and 0x3FFF
        val height = readU16Le(bytes, offset + 8) and 0x3FFF
        if (width == 0 || height == 0) return null
        return width to height
    }

    /**
     * Dimensi VP8L lossless: signature 0x2F, lalu width-1 dan height-1
     * masing-masing 14 bit little-endian bit-packed.
     */
    private fun vp8lDimensions(bytes: ByteArray, offset: Int, size: Int): Pair<Int, Int>? {
        val bits = vp8lHeaderBits(bytes, offset, size) ?: return null
        val width = (bits and 0x3FFF) + 1
        val height = ((bits ushr 14) and 0x3FFF) + 1
        return width to height
    }

    /** Bit alpha_is_used VP8L (bit 28 setelah signature), null bila tak terbaca. */
    private fun vp8lAlphaUsed(bytes: ByteArray, offset: Int, size: Int): Boolean? {
        val bits = vp8lHeaderBits(bytes, offset, size) ?: return null
        return (bits ushr 28) and 1 == 1
    }

    private fun vp8lHeaderBits(bytes: ByteArray, offset: Int, size: Int): Int? {
        if (size < 5) return null
        if ((bytes[offset].toInt() and 0xFF) != 0x2F) return null
        return readU32Le(bytes, offset + 1).toInt()
    }

    // ------------------------------------------------------------------
    // RIFF chunk dasar
    // ------------------------------------------------------------------

    /** Chunk level atas; null bila bukan WebP / terpotong / rusak. */
    private fun topLevelChunks(bytes: ByteArray): List<Chunk>? {
        if (!isWebP(bytes)) return null
        val riffSize = readU32Le(bytes, 4)
        val riffEnd = 8L + riffSize
        if (riffSize < 4 || riffEnd > bytes.size) return null
        return chunkList(bytes, 12, riffEnd.toInt())
    }

    /**
     * Daftar chunk dalam rentang [start, end). Null bila ada chunk yang
     * header/payload-nya melewati batas. Padding byte chunk ganjil di
     * akhir rentang boleh hilang (payload pas di batas akhir).
     */
    private fun chunkList(bytes: ByteArray, start: Int, end: Int): List<Chunk>? {
        val chunks = ArrayList<Chunk>()
        var offset = start
        while (offset < end) {
            if (end - offset < 8) return null
            val size = readU32Le(bytes, offset + 4)
            val payloadOffset = offset + 8
            if (size > (end - payloadOffset).toLong()) return null
            chunks.add(Chunk(fourCc(bytes, offset), payloadOffset, size.toInt()))
            val next = payloadOffset + size.toInt() + (size.toInt() and 1)
            offset = if (next > end) end else next
        }
        return chunks
    }

    /**
     * RIFF WebP statis dari satu frame: VP8X ber-flag alpha (canvas =
     * ukuran frame) hanya bila ada ALPH; VP8L/VP8 polos memakai format
     * sederhana tanpa VP8X.
     */
    private fun buildStaticWebp(bytes: ByteArray, frame: RawFrame): ByteArray {
        val body = ByteArrayOutputStream()
        if (frame.alph != null) {
            val vp8x = ByteArray(10)
            vp8x[0] = FLAG_ALPHA.toByte()
            writeU24Le(vp8x, 4, frame.width - 1)
            writeU24Le(vp8x, 7, frame.height - 1)
            writeChunk(body, "VP8X", vp8x)
            writeChunk(body, "ALPH", frame.alph)
        }
        val imageBytes = bytes.copyOfRange(
            frame.image.payloadOffset,
            frame.image.payloadOffset + frame.image.size,
        )
        writeChunk(body, frame.image.fourCc, imageBytes)
        return wrapRiff(body.toByteArray())
    }

    private fun wrapRiff(body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(body.size + 12)
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeU32Le(out, (body.size + 4).toLong())
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        out.write(body)
        return out.toByteArray()
    }

    private fun writeChunk(out: ByteArrayOutputStream, fourCc: String, payload: ByteArray) {
        out.write(fourCc.toByteArray(Charsets.US_ASCII))
        writeU32Le(out, payload.size.toLong())
        out.write(payload)
        if (payload.size and 1 == 1) out.write(0)
    }

    private fun fourCc(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, 4, Charsets.US_ASCII)

    private fun fourCcEquals(bytes: ByteArray, offset: Int, expected: String): Boolean {
        if (offset + 4 > bytes.size) return false
        for (i in 0 until 4) {
            if (bytes[offset + i] != expected[i].code.toByte()) return false
        }
        return true
    }

    private fun readU16Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readU24Le(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16)

    private fun readU32Le(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)

    private fun writeU24Le(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 16) and 0xFF).toByte()
    }

    private fun writeU32Le(out: ByteArrayOutputStream, value: Long) {
        out.write((value and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 24) and 0xFF).toInt())
    }
}
