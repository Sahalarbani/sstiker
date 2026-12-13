package com.arbdevai.sstiker

/**
 * Decoder GIF87a/GIF89a murni Kotlin (tanpa Android) supaya bisa di-unit-test di JVM.
 *
 * Hasil tiap frame adalah canvas penuh [GifImage.width] x [GifImage.height] piksel ARGB
 * yang sudah di-compositing (transparansi + disposal diterapkan), siap diubah jadi Bitmap
 * oleh pemanggil. Piksel transparan bernilai 0x00000000.
 *
 * Semantik yang dipilih:
 * - Delay Graphic Control Extension dalam centisecond; delay 0 atau 1 cs dibaca 100 ms
 *   (konvensi browser), frame tanpa GCE juga 100 ms.
 * - [GifImage.loopCount] dari ekstensi NETSCAPE2.0: 0 = loop selamanya, N = N kali loop.
 *   Tanpa ekstensi itu loopCount = 1 (putar sekali).
 * - Disposal 2 membersihkan rect frame ke transparan setelah frame ditampilkan,
 *   disposal 3 memulihkan canvas sebelum frame itu digambar, disposal 0/1 (dan nilai
 *   reserved 4-7) membiarkan canvas apa adanya.
 * - Data rusak sebelum frame pertama lengkap -> null. Kerusakan setelah minimal satu
 *   frame lengkap mengembalikan frame yang sudah terbaca (lenient seperti browser).
 * - Batas keamanan: dimensi canvas dan frame maks 4096x4096 dan maks 16 MP piksel;
 *   di atas itu null, bukan OOM. Semua akses byte tercek bounds; [decode] tidak
 *   melempar exception untuk input apa pun.
 */
class GifFrame(val pixels: IntArray, val delayMs: Int)

class GifImage(
    val width: Int,
    val height: Int,
    val frames: List<GifFrame>,
    val loopCount: Int,
)

object GifDecoder {

    private const val MAX_DIM = 4096
    private const val MAX_PIXELS = 16 * 1024 * 1024

    fun isGif(bytes: ByteArray): Boolean {
        if (bytes.size < 6) return false
        // "GIF8" + '7'/'9' + 'a'
        return bytes[0] == 'G'.code.toByte() &&
            bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() &&
            bytes[3] == '8'.code.toByte() &&
            (bytes[4] == '7'.code.toByte() || bytes[4] == '9'.code.toByte()) &&
            bytes[5] == 'a'.code.toByte()
    }

    /** Decode GIF; berhenti setelah [maxFrames] frame. Null bila bukan GIF/rusak/0 frame. */
    fun decode(bytes: ByteArray, maxFrames: Int = 200): GifImage? {
        if (!isGif(bytes) || maxFrames <= 0) return null
        return try {
            decodeInternal(bytes, maxFrames)
        } catch (e: Exception) {
            // Jaring pengaman terakhir; jalur normal sudah tercek bounds semua.
            null
        }
    }

    private fun decodeInternal(bytes: ByteArray, maxFrames: Int): GifImage? {
        val reader = Reader(bytes)
        reader.pos = 6 // header sudah divalidasi isGif

        // Logical Screen Descriptor
        val width = reader.u16()
        val height = reader.u16()
        val packed = reader.byte()
        reader.byte() // background color index, tidak dipakai (canvas mulai transparan)
        reader.byte() // aspect ratio
        if (width <= 0 || height <= 0 || packed < 0) return null
        if (width > MAX_DIM || height > MAX_DIM) return null
        if (width.toLong() * height.toLong() > MAX_PIXELS) return null

        var globalPalette: IntArray? = null
        if (packed and 0x80 != 0) {
            globalPalette = reader.palette(2 shl (packed and 0x07)) ?: return null
        }

        val canvas = IntArray(width * height)
        val frames = ArrayList<GifFrame>()
        var loopCount = 1

        // State Graphic Control Extension, berlaku untuk satu image berikutnya.
        var delayCs = 0
        var transparentIndex = -1
        var disposal = 0

        while (frames.size < maxFrames) {
            val block = reader.byte()
            if (block < 0 || block == 0x3B) break // EOF atau trailer

            if (block == 0x21) { // extension
                val label = reader.byte()
                if (label < 0) break
                val subs = reader.subBlocks() ?: break
                when (label) {
                    0xF9 -> { // Graphic Control Extension
                        if (subs.isEmpty() || subs[0].size < 4) break
                        val gce = subs[0]
                        disposal = (gce[0].toInt() shr 2) and 0x07
                        delayCs = (gce[1].toInt() and 0xFF) or ((gce[2].toInt() and 0xFF) shl 8)
                        transparentIndex =
                            if (gce[0].toInt() and 0x01 != 0) gce[3].toInt() and 0xFF else -1
                    }
                    0xFF -> { // Application Extension: cari NETSCAPE2.0 untuk loop count
                        if (subs.size >= 2 && subs[1].size >= 3 && subs[1][0].toInt() == 1 &&
                            isNetscape(subs[0])
                        ) {
                            loopCount =
                                (subs[1][1].toInt() and 0xFF) or ((subs[1][2].toInt() and 0xFF) shl 8)
                        }
                    }
                    // 0xFE comment, 0x01 plain text, label lain: sub-block sudah dilewati.
                }
                continue
            }

            if (block != 0x2C) break // byte tak dikenal: rusak

            // Image Descriptor
            val left = reader.u16()
            val top = reader.u16()
            val imageWidth = reader.u16()
            val imageHeight = reader.u16()
            val imagePacked = reader.byte()
            if (left < 0 || top < 0 || imageWidth <= 0 || imageHeight <= 0 || imagePacked < 0) break
            if (imageWidth > MAX_DIM || imageHeight > MAX_DIM) break
            if (imageWidth.toLong() * imageHeight.toLong() > MAX_PIXELS) break

            var palette = globalPalette
            if (imagePacked and 0x80 != 0) {
                palette = reader.palette(2 shl (imagePacked and 0x07)) ?: break
            }
            if (palette == null) break // tidak ada color table sama sekali

            val minCodeSize = reader.byte()
            if (minCodeSize < 0) break
            val subs = reader.subBlocks() ?: break
            val indices = lzwDecode(concat(subs), minCodeSize, imageWidth * imageHeight) ?: break

            // Disposal 3 butuh canvas sebelum frame ini digambar.
            val savedCanvas = if (disposal == 3) canvas.copyOf() else null

            drawFrame(
                canvas, width, height, indices, imageWidth, imageHeight,
                left, top, imagePacked and 0x40 != 0, palette, transparentIndex,
            )

            val delayMs = if (delayCs <= 1) 100 else delayCs * 10
            frames.add(GifFrame(canvas.copyOf(), delayMs))

            when (disposal) {
                2 -> clearRect(canvas, width, height, left, top, imageWidth, imageHeight)
                3 -> if (savedCanvas != null) savedCanvas.copyInto(canvas)
                // 0/1/reserved: biarkan
            }
            delayCs = 0
            transparentIndex = -1
            disposal = 0
        }

        if (frames.isEmpty()) return null
        return GifImage(width, height, frames, loopCount)
    }

    private fun isNetscape(identifier: ByteArray): Boolean {
        val expected = "NETSCAPE2.0"
        if (identifier.size != expected.length) return false
        for (i in expected.indices) {
            if (identifier[i] != expected[i].code.toByte()) return false
        }
        return true
    }

    private fun drawFrame(
        canvas: IntArray,
        canvasWidth: Int,
        canvasHeight: Int,
        indices: ByteArray,
        imageWidth: Int,
        imageHeight: Int,
        left: Int,
        top: Int,
        interlaced: Boolean,
        palette: IntArray,
        transparentIndex: Int,
    ) {
        // Urutan baris sumber: interlace = pass (0,8), (4,8), (2,4), (1,2).
        val rowOrder = IntArray(imageHeight)
        if (interlaced) {
            var seq = 0
            val starts = intArrayOf(0, 4, 2, 1)
            val steps = intArrayOf(8, 8, 4, 2)
            for (pass in 0 until 4) {
                var row = starts[pass]
                while (row < imageHeight) {
                    rowOrder[seq] = row
                    seq++
                    row += steps[pass]
                }
            }
        } else {
            for (row in 0 until imageHeight) rowOrder[row] = row
        }

        for (seq in 0 until imageHeight) {
            val destY = top + rowOrder[seq]
            if (destY < 0 || destY >= canvasHeight) continue
            val srcBase = seq * imageWidth
            val destBase = destY * canvasWidth
            for (x in 0 until imageWidth) {
                val destX = left + x
                if (destX < 0 || destX >= canvasWidth) continue
                val index = indices[srcBase + x].toInt() and 0xFF
                if (index == transparentIndex) continue
                if (index >= palette.size) continue // indeks di luar palet: lewati piksel
                canvas[destBase + destX] = palette[index]
            }
        }
    }

    private fun clearRect(
        canvas: IntArray,
        canvasWidth: Int,
        canvasHeight: Int,
        left: Int,
        top: Int,
        rectWidth: Int,
        rectHeight: Int,
    ) {
        for (row in 0 until rectHeight) {
            val destY = top + row
            if (destY < 0 || destY >= canvasHeight) continue
            val destBase = destY * canvasWidth
            for (x in 0 until rectWidth) {
                val destX = left + x
                if (destX < 0 || destX >= canvasWidth) continue
                canvas[destBase + destX] = 0
            }
        }
    }

    private fun concat(chunks: List<ByteArray>): ByteArray {
        var total = 0
        for (chunk in chunks) total += chunk.size
        val out = ByteArray(total)
        var pos = 0
        for (chunk in chunks) {
            chunk.copyInto(out, pos)
            pos += chunk.size
        }
        return out
    }

    /**
     * LZW GIF: code size variabel mulai minCodeSize+1, naik saat dictionary menyentuh
     * batas 2^codeSize, maks 12 bit; clear code me-reset dictionary, EOI mengakhiri.
     * Mengembalikan tepat [expected] indeks, atau null bila stream rusak/terpotong.
     */
    private fun lzwDecode(data: ByteArray, minCodeSize: Int, expected: Int): ByteArray? {
        if (minCodeSize < 2 || minCodeSize > 8) return null
        val clearCode = 1 shl minCodeSize
        val eoiCode = clearCode + 1

        // Dictionary sebagai rantai prefix+suffix; entri < clearCode adalah literal.
        val prefix = IntArray(4096) { -1 }
        val suffix = ByteArray(4096)
        for (i in 0 until clearCode) suffix[i] = i.toByte()

        val out = ByteArray(expected)
        var outPos = 0
        val stack = ByteArray(4097)

        var bitBuffer = 0
        var bitCount = 0
        var bytePos = 0

        var codeSize = minCodeSize + 1
        var nextCode = eoiCode + 1
        var prevCode = -1
        var prevFirst = 0

        while (outPos < expected) {
            // Baca satu code LSB-first.
            while (bitCount < codeSize) {
                if (bytePos >= data.size) return null
                bitBuffer = bitBuffer or ((data[bytePos].toInt() and 0xFF) shl bitCount)
                bytePos++
                bitCount += 8
            }
            val code = bitBuffer and ((1 shl codeSize) - 1)
            bitBuffer = bitBuffer ushr codeSize
            bitCount -= codeSize

            if (code == clearCode) {
                codeSize = minCodeSize + 1
                nextCode = eoiCode + 1
                prevCode = -1
                continue
            }
            if (code == eoiCode) break

            if (prevCode < 0) {
                // Code pertama setelah clear harus literal.
                if (code >= clearCode) return null
                out[outPos] = suffix[code]
                outPos++
                prevFirst = suffix[code].toInt() and 0xFF
                prevCode = code
                continue
            }

            // KwKwK: code == nextCode berarti string(prev) + first(prev).
            val entryCode: Int
            var extra = -1
            if (code < nextCode) {
                entryCode = code
            } else if (code == nextCode) {
                entryCode = prevCode
                extra = prevFirst
            } else {
                return null
            }

            var stackPos = 0
            var chain = entryCode
            while (chain >= 0) {
                stack[stackPos] = suffix[chain]
                stackPos++
                chain = prefix[chain]
            }
            val first = stack[stackPos - 1].toInt() and 0xFF
            while (stackPos > 0) {
                stackPos--
                if (outPos < expected) {
                    out[outPos] = stack[stackPos]
                    outPos++
                }
            }
            if (extra >= 0 && outPos < expected) {
                out[outPos] = extra.toByte()
                outPos++
            }

            if (nextCode < 4096) {
                prefix[nextCode] = prevCode
                suffix[nextCode] = first.toByte()
                nextCode++
                if (nextCode == (1 shl codeSize) && codeSize < 12) codeSize++
            }
            prevFirst = first
            prevCode = code
        }

        return if (outPos >= expected) out else null
    }

    /** Pembaca byte tercek bounds: -1/null saat EOF, tidak pernah throw. */
    private class Reader(private val bytes: ByteArray) {
        var pos = 0

        fun byte(): Int {
            if (pos >= bytes.size) return -1
            val value = bytes[pos].toInt() and 0xFF
            pos++
            return value
        }

        fun u16(): Int {
            val lo = byte()
            val hi = byte()
            if (lo < 0 || hi < 0) return -1
            return lo or (hi shl 8)
        }

        fun take(count: Int): ByteArray? {
            if (count < 0 || pos + count > bytes.size) return null
            val out = bytes.copyOfRange(pos, pos + count)
            pos += count
            return out
        }

        /** Color table [entries] warna RGB -> ARGB opak, atau null bila terpotong. */
        fun palette(entries: Int): IntArray? {
            val raw = take(entries * 3) ?: return null
            val colors = IntArray(entries)
            for (i in 0 until entries) {
                val r = raw[i * 3].toInt() and 0xFF
                val g = raw[i * 3 + 1].toInt() and 0xFF
                val b = raw[i * 3 + 2].toInt() and 0xFF
                colors[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
            return colors
        }

        /** Semua sub-block sampai terminator 0; null bila terpotong di tengah. */
        fun subBlocks(): List<ByteArray>? {
            val chunks = ArrayList<ByteArray>()
            while (true) {
                val size = byte()
                if (size < 0) return null
                if (size == 0) return chunks
                chunks.add(take(size) ?: return null)
            }
        }
    }
}
