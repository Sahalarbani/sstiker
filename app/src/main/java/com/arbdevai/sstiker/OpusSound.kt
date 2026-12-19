package com.arbdevai.sstiker

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Suara paket selalu Ogg Opus mono 48 kHz (v1.3.7).
 *
 * Bukti: paket tes "audio tes" (Ogg Opus mono 48 kHz) diterima dan
 * berbunyi di WhatsApp 2.26.48.78 user, sedangkan paket berisi suara
 * .m4a hasil remux HE-AAC (MediaMuxer MPEG-4) ditolak
 * handleStickerPackPreviewResult/failed walau ukuran stiker, tray, dan
 * durasi suara semua di dalam batas. Spesifikasi resmi WhatsApp:
 * .m4a tidak boleh punya edit list, .opus tidak boleh ada gap granule,
 * suara maks 256.000 byte / 10 detik, mono dianjurkan. Jalur remux AAC
 * lama meng-clamp pts pertama ke 0 (audioRemuxBaseUs) sehingga durasi
 * sample pertama menyusut dari 46.440us menjadi 24.626us dan container
 * MPEG-4 hasil MediaMuxer tidak bisa dibuktikan bebas edit list dari
 * code saja; jalur Opus menghilangkan seluruh kelas masalah itu.
 *
 * Encoder: MediaCodec audio/opus (tersedia API 29+). Muxer Ogg ditulis
 * murni Kotlin di sini (bukan MediaMuxer MUXER_OUTPUT_OGG) supaya
 * granule kontinu tanpa gap dan pre-skip eksplisit bisa di-unit-test:
 * halaman BOS OpusHead (granule 0), OpusTags (granule 0), lalu halaman
 * audio maks 50 paket; granule halaman = pre-skip + sample PCM yang
 * bisa diputar sampai paket terakhir halaman itu (RFC 7845), halaman
 * terakhir di-trim ke panjang PCM asli. CRC Ogg (polinomial 0x04c11db7,
 * tanpa refleksi) terverifikasi cocok dengan file paket tes yang
 * terbukti diterima WhatsApp.
 */

const val OPUS_SAMPLE_RATE = 48_000
const val OPUS_BIT_RATE = 64_000
const val OPUS_FRAME_SAMPLES = 960 // 20 ms pada 48 kHz
const val OPUS_DEFAULT_PRE_SKIP = 312 // lookahead libopus 48 kHz
const val OPUS_MAX_PACKETS_PER_PAGE = 50

/** Encoder Opus MediaCodec tersedia mulai API 29 (Android 10). */
fun opusEncoderAvailable(sdkInt: Int): Boolean = sdkInt >= 29

// ------------------------------------------------------------ logika murni

/** CRC-32 Ogg: polinomial 0x04c11db7, init 0, tanpa refleksi/xor akhir. */
fun oggCrc32(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
    var crc = 0
    for (i in offset until offset + length) {
        val index = ((crc ushr 24) xor (data[i].toInt() and 0xFF)) and 0xFF
        crc = (crc shl 8) xor OGG_CRC_TABLE[index]
    }
    return crc
}

private val OGG_CRC_TABLE: IntArray = IntArray(256) { i ->
    var r = i shl 24
    repeat(8) {
        r = if (r and Int.MIN_VALUE != 0) (r shl 1) xor 0x04c11db7 else r shl 1
    }
    r
}

/** Header identifikasi OpusHead mono 48 kHz (19 byte, mapping family 0). */
fun opusHeadPacket(preSkip: Int, channels: Int = 1): ByteArray {
    val out = ByteArray(19)
    "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(out)
    out[8] = 1 // versi
    out[9] = channels.toByte()
    out[10] = (preSkip and 0xFF).toByte()
    out[11] = ((preSkip shr 8) and 0xFF).toByte()
    val rate = OPUS_SAMPLE_RATE
    out[12] = (rate and 0xFF).toByte()
    out[13] = ((rate shr 8) and 0xFF).toByte()
    out[14] = ((rate shr 16) and 0xFF).toByte()
    out[15] = ((rate shr 24) and 0xFF).toByte()
    out[16] = 0 // output gain (Q7.8) = 0
    out[17] = 0
    out[18] = 0 // channel mapping family 0 (mono/stereo)
    return out
}

/** Header komentar OpusTags dengan vendor Sstiker, tanpa komentar lain. */
fun opusTagsPacket(): ByteArray {
    val vendor = "Sstiker".toByteArray(Charsets.US_ASCII)
    val out = ByteArray(8 + 4 + vendor.size + 4)
    "OpusTags".toByteArray(Charsets.US_ASCII).copyInto(out)
    var pos = 8
    fun putLe32(value: Int) {
        out[pos] = (value and 0xFF).toByte()
        out[pos + 1] = ((value shr 8) and 0xFF).toByte()
        out[pos + 2] = ((value shr 16) and 0xFF).toByte()
        out[pos + 3] = ((value shr 24) and 0xFF).toByte()
        pos += 4
    }
    putLe32(vendor.size)
    vendor.copyInto(out, pos)
    pos += vendor.size
    putLe32(0) // jumlah komentar
    return out
}

/**
 * Durasi satu paket Opus dalam sample 48 kHz dari byte TOC (RFC 6716):
 * config menentukan durasi frame, code menentukan jumlah frame.
 * 0 bila paket kosong/tidak masuk akal.
 */
fun opusPacketSamples(packet: ByteArray): Int {
    if (packet.isEmpty()) return 0
    val toc = packet[0].toInt() and 0xFF
    val config = toc shr 3
    val frameSamples = when {
        config < 12 -> intArrayOf(480, 960, 1920, 2880)[config % 4] // SILK 10/20/40/60ms
        config < 16 -> if (config % 2 == 0) 480 else 960 // Hybrid 10/20ms
        else -> intArrayOf(120, 240, 480, 960)[config % 4] // CELT 2.5/5/10/20ms
    }
    val frames = when (toc and 0x03) {
        0 -> 1
        1, 2 -> 2
        else -> if (packet.size > 1) packet[1].toInt() and 0x3F else 0
    }
    if (frames <= 0) return 0
    return frameSamples * frames
}

/** Segment table Ogg untuk daftar paket utuh dalam satu halaman. */
fun oggSegmentTable(packets: List<ByteArray>): ByteArray {
    var count = 0
    for (packet in packets) count += packet.size / 255 + 1
    val out = ByteArray(count)
    var pos = 0
    for (packet in packets) {
        var remaining = packet.size
        while (remaining >= 255) {
            out[pos++] = 255.toByte()
            remaining -= 255
        }
        out[pos++] = remaining.toByte()
    }
    return out
}

/**
 * Satu halaman Ogg utuh (header 27 byte + segment table + body + CRC).
 * [headerType]: 0x02 BOS, 0x04 EOS, 0x00 biasa. Paket tidak pernah
 * dipecah antar halaman di muxer ini, jadi flag continued (0x01) tidak
 * pernah dipakai.
 */
fun oggPage(
    headerType: Int,
    granulePosition: Long,
    serialNumber: Int,
    sequenceNumber: Int,
    packets: List<ByteArray>,
): ByteArray {
    val segments = oggSegmentTable(packets)
    require(segments.size <= 255) { "segment table Ogg melebihi 255" }
    var bodySize = 0
    for (packet in packets) bodySize += packet.size
    val out = ByteArray(27 + segments.size + bodySize)
    "OggS".toByteArray(Charsets.US_ASCII).copyInto(out)
    out[4] = 0 // versi stream
    out[5] = headerType.toByte()
    var pos = 6
    fun putLe64(value: Long) {
        for (i in 0 until 8) out[pos + i] = ((value shr (8 * i)) and 0xFF).toByte()
        pos += 8
    }
    fun putLe32(value: Int) {
        for (i in 0 until 4) out[pos + i] = ((value shr (8 * i)) and 0xFF).toByte()
        pos += 4
    }
    putLe64(granulePosition)
    putLe32(serialNumber)
    putLe32(sequenceNumber)
    pos += 4 // CRC diisi terakhir, dihitung dengan field ini nol
    out[pos++] = segments.size.toByte()
    segments.copyInto(out, pos)
    pos += segments.size
    for (packet in packets) {
        packet.copyInto(out, pos)
        pos += packet.size
    }
    val crc = oggCrc32(out)
    for (i in 0 until 4) out[22 + i] = ((crc shr (8 * i)) and 0xFF).toByte()
    return out
}

/**
 * Granule halaman audio ke-[pageIndex] dari daftar durasi paket:
 * pre-skip + sample yang bisa diputar sampai akhir halaman, di-trim ke
 * [totalPcmSamples] pada halaman terakhir supaya padding frame akhir
 * tidak memanjangkan durasi. Kontinu tanpa gap selama durasi paket
 * berurutan, persis syarat WhatsApp untuk .opus.
 */
fun oggGranuleForPage(
    packetSamples: List<Int>,
    packetsPerPage: Int,
    pageIndex: Int,
    preSkip: Int,
    totalPcmSamples: Long,
): Long {
    val endPacket = minOf((pageIndex + 1) * packetsPerPage, packetSamples.size)
    var cumulative = 0L
    for (i in 0 until endPacket) cumulative += packetSamples[i]
    val playable = minOf(cumulative - preSkip, totalPcmSamples).coerceAtLeast(0)
    return preSkip + playable
}

/** Rakit file Ogg Opus utuh dari paket encoder + panjang PCM asli. */
fun buildOggOpus(
    packets: List<ByteArray>,
    preSkip: Int,
    totalPcmSamples: Long,
    serialNumber: Int = 0x5353544B, // "SSTK"
): ByteArray {
    require(packets.isNotEmpty()) { "tidak ada paket Opus" }
    val packetSamples = packets.map { opusPacketSamples(it) }
    require(packetSamples.all { it > 0 }) { "paket Opus tanpa durasi terbaca" }
    val pages = mutableListOf<ByteArray>()
    pages.add(oggPage(0x02, 0, serialNumber, 0, listOf(opusHeadPacket(preSkip))))
    pages.add(oggPage(0x00, 0, serialNumber, 1, listOf(opusTagsPacket())))
    var sequence = 2
    var pageIndex = 0
    var start = 0
    while (start < packets.size) {
        val end = minOf(start + OPUS_MAX_PACKETS_PER_PAGE, packets.size)
        val isLast = end == packets.size
        val granule = oggGranuleForPage(
            packetSamples, OPUS_MAX_PACKETS_PER_PAGE, pageIndex,
            preSkip, totalPcmSamples,
        )
        pages.add(
            oggPage(
                if (isLast) 0x04 else 0x00, granule, serialNumber,
                sequence++, packets.subList(start, end),
            )
        )
        start = end
        pageIndex++
    }
    var total = 0
    for (page in pages) total += page.size
    val out = ByteArray(total)
    var pos = 0
    for (page in pages) {
        page.copyInto(out, pos)
        pos += page.size
    }
    return out
}

/** Format suara dari magic bytes awal file; null bila tidak dikenal. */
enum class SoundMagic { OGG_OPUS, MP4_FTYP }

fun soundMagic(header: ByteArray): SoundMagic? {
    if (header.size >= 4 &&
        header[0] == 'O'.code.toByte() && header[1] == 'g'.code.toByte() &&
        header[2] == 'g'.code.toByte() && header[3] == 'S'.code.toByte()
    ) {
        // OpusHead harus ada di halaman pertama (awal file).
        val text = String(header, Charsets.ISO_8859_1)
        return if (text.contains("OpusHead")) SoundMagic.OGG_OPUS else null
    }
    if (header.size >= 8 &&
        header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
        header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
    ) {
        return SoundMagic.MP4_FTYP
    }
    return null
}

/** Kanal dari OpusHead di awal file .opus; 0 bila tidak terbaca. */
fun opusHeadChannels(header: ByteArray): Int {
    val marker = "OpusHead".toByteArray(Charsets.US_ASCII)
    if (header.size < marker.size + 10) return 0
    for (start in 0..header.size - marker.size - 10) {
        var match = true
        for (i in marker.indices) {
            if (header[start + i] != marker[i]) {
                match = false
                break
            }
        }
        if (match) return header[start + 9].toInt() and 0xFF
    }
    return 0
}

/**
 * Nama file suara aman untuk WhatsApp/provider: maks 128 karakter,
 * tanpa '/', '\\', "..", atau karakter kontrol, ekstensi .opus/.m4a.
 */
fun soundFileNameSafe(name: String): Boolean {
    if (name.isBlank() || name.length > WaSpec.NAME_MAX) return false
    if (name.contains('/') || name.contains('\\') || name.contains("..")) return false
    if (name.any { it.code < 0x20 || it.code == 0x7F }) return false
    val ext = name.substringAfterLast('.', "").lowercase()
    return ext == "opus" || ext == "m4a"
}

/** Alasan suara lama harus dikonversi ke Opus; null = sudah sesuai. */
enum class SoundConvertReason { BUKAN_OPUS, MAGIC_TIDAK_COCOK, KEGEDEAN, BUKAN_MONO }

fun soundConvertReason(
    fileName: String,
    sizeBytes: Long,
    header: ByteArray,
    sdkInt: Int,
): SoundConvertReason? {
    // API 26-28 tidak punya encoder Opus: suara lama dibiarkan apa
    // adanya (fallback jujur, dicatat di log) dan validasi biasa yang
    // menilai; konversi paksa di sana hanya akan gagal.
    if (!opusEncoderAvailable(sdkInt)) return null
    val ext = fileName.substringAfterLast('.', "").lowercase()
    if (ext != "opus") return SoundConvertReason.BUKAN_OPUS
    if (soundMagic(header) != SoundMagic.OGG_OPUS) {
        return SoundConvertReason.MAGIC_TIDAK_COCOK
    }
    if (sizeBytes > WaSpec.SOUND_MAX_BYTES) return SoundConvertReason.KEGEDEAN
    val channels = opusHeadChannels(header)
    if (channels != 1) return SoundConvertReason.BUKAN_MONO
    return null
}

// ------------------------------------------------------------ encode/decode

object OpusSoundOps {

    /**
     * Encode PCM mono 48 kHz menjadi file Ogg Opus di [destTmp]
     * (belum di-rename final; pemanggil yang memvalidasi + commit).
     * Mengembalikan jumlah paket. Gagal = IllegalStateException jujur.
     */
    fun encodePcmToOggOpus(
        pcm: ShortArray,
        destTmp: File,
        isCancelled: () -> Boolean = { false },
    ): Int {
        if (!opusEncoderAvailable(Build.VERSION.SDK_INT)) {
            throw IllegalStateException(
                "Encoder Opus tidak tersedia di Android versi ini " +
                    "(butuh Android 10 ke atas)."
            )
        }
        if (pcm.isEmpty()) throw IllegalStateException("Suara kosong, tidak ada yang diencode.")
        val capped = if (pcm.size > OPUS_SAMPLE_RATE * 10) {
            pcm.copyOf(OPUS_SAMPLE_RATE * 10)
        } else {
            pcm
        }
        // Pad ke kelipatan frame 20 ms; granule akhir di-trim ke
        // panjang asli di buildOggOpus.
        val paddedSize =
            ((capped.size + OPUS_FRAME_SAMPLES - 1) / OPUS_FRAME_SAMPLES) *
                OPUS_FRAME_SAMPLES
        val padded = if (paddedSize == capped.size) capped else capped.copyOf(paddedSize)

        var codec: MediaCodec? = null
        try {
            val encoder = try {
                MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            } catch (e: Exception) {
                throw IllegalStateException(
                    "Encoder Opus tidak tersedia di HP ini: ${e.javaClass.simpleName}"
                )
            }
            codec = encoder
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_OPUS, OPUS_SAMPLE_RATE, 1,
            )
            format.setInteger(MediaFormat.KEY_BIT_RATE, OPUS_BIT_RATE)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, OPUS_FRAME_SAMPLES * 2)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            encoder.start()

            val packets = mutableListOf<ByteArray>()
            var preSkip = OPUS_DEFAULT_PRE_SKIP
            var inputOffset = 0
            var inputDone = false
            var outputDone = false
            var lastActivityMs = System.currentTimeMillis()
            val bufferInfo = MediaCodec.BufferInfo()
            while (!outputDone) {
                if (isCancelled()) throw IllegalStateException("Konversi suara dibatalkan.")
                if (System.currentTimeMillis() - lastActivityMs > 15_000) {
                    throw IllegalStateException("Encoder Opus macet di tengah jalan.")
                }
                if (!inputDone) {
                    val inputIndex = encoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        lastActivityMs = System.currentTimeMillis()
                        val buffer = encoder.getInputBuffer(inputIndex)
                        if (buffer == null || inputOffset >= padded.size) {
                            encoder.queueInputBuffer(
                                inputIndex, 0, 0,
                                padded.size.toLong() * 1_000_000 / OPUS_SAMPLE_RATE,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            buffer.clear()
                            buffer.order(ByteOrder.nativeOrder())
                            val take = minOf(
                                OPUS_FRAME_SAMPLES, padded.size - inputOffset,
                                buffer.remaining() / 2,
                            )
                            buffer.asShortBuffer().put(padded, inputOffset, take)
                            val ptsUs =
                                inputOffset.toLong() * 1_000_000 / OPUS_SAMPLE_RATE
                            encoder.queueInputBuffer(
                                inputIndex, 0, take * 2, ptsUs, 0,
                            )
                            inputOffset += take
                        }
                    }
                }
                val outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outputIndex >= 0 -> {
                        lastActivityMs = System.currentTimeMillis()
                        val isEos = bufferInfo.flags and
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        val isConfig = bufferInfo.flags and
                            MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                        if (bufferInfo.size > 0 && !isConfig) {
                            val buffer = encoder.getOutputBuffer(outputIndex)
                            if (buffer != null) {
                                val packet = ByteArray(bufferInfo.size)
                                val slice = buffer.duplicate()
                                slice.position(bufferInfo.offset)
                                slice.limit(bufferInfo.offset + bufferInfo.size)
                                slice.get(packet)
                                packets.add(packet)
                            }
                        }
                        encoder.releaseOutputBuffer(outputIndex, false)
                        if (isEos) outputDone = true
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        lastActivityMs = System.currentTimeMillis()
                        // csd-1 encoder Opus Android = pre-skip (int64 LE).
                        preSkip = readPreSkip(encoder.outputFormat) ?: preSkip
                    }
                }
            }
            if (packets.isEmpty()) {
                throw IllegalStateException("Encoder Opus tidak menghasilkan paket suara.")
            }
            val bytes = buildOggOpus(packets, preSkip, capped.size.toLong())
            destTmp.parentFile?.mkdirs()
            destTmp.writeBytes(bytes)
            if (destTmp.length() != bytes.size.toLong()) {
                throw IllegalStateException("File suara hasil konversi tidak tertulis utuh.")
            }
            return packets.size
        } finally {
            try {
                codec?.stop()
            } catch (ignored: Exception) {
            }
            try {
                codec?.release()
            } catch (ignored: Exception) {
            }
        }
    }

    private fun readPreSkip(format: MediaFormat): Int? = try {
        val buffer = format.getByteBuffer("csd-1") ?: return null
        val copy = ByteArray(buffer.remaining())
        buffer.duplicate().get(copy)
        if (copy.size < 2) {
            null
        } else {
            var value = 0L
            for (i in copy.indices.reversed()) {
                value = (value shl 8) or (copy[i].toLong() and 0xFF)
            }
            if (value in 0..4800) value.toInt() else null
        }
    } catch (ignored: Exception) {
        null
    }

    /**
     * Decode file audio apa pun yang extractor+decoder HP bisa baca
     * (m4a/AAC termasuk yang ber-edit-list, opus, mp3, dst) menjadi PCM
     * mono 48 kHz, maks 10 detik. Sample disusun berurutan dari urutan
     * container (pts/edit list tidak dipakai untuk menata ulang), jadi
     * priming HE-AAC tidak menggeser atau memotong awal suara secara
     * diam-diam. Gagal = IllegalStateException jujur.
     */
    fun decodeFileToPcm48kMono(
        file: File,
        isCancelled: () -> Boolean = { false },
    ): ShortArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            try {
                extractor.setDataSource(file.absolutePath)
            } catch (e: Exception) {
                throw IllegalStateException(
                    "File suara tidak bisa dibaca: ${e.javaClass.simpleName}"
                )
            }
            var trackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    trackFormat = format
                    break
                }
            }
            val format = trackFormat
                ?: throw IllegalStateException("File ini tidak punya track audio.")
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalStateException("Format audio file ini tidak dikenal.")
            extractor.selectTrack(trackIndex)
            val decoder = try {
                MediaCodec.createDecoderByType(mime)
            } catch (e: Exception) {
                throw IllegalStateException(
                    "Codec $mime tidak didukung HP ini untuk dikonversi."
                )
            }
            codec = decoder
            val inputRate = try {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } catch (e: Exception) {
                0
            }
            val inputChannels = try {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } catch (e: Exception) {
                1
            }
            val decoderFormat = MediaFormat.createAudioFormat(
                mime,
                inputRate.coerceAtLeast(8_000),
                inputChannels.coerceAtLeast(1),
            )
            for (key in listOf("csd-0", "csd-1", "csd-2")) {
                try {
                    val buffer = format.getByteBuffer(key)
                    if (buffer != null) {
                        val copy = ByteBuffer.allocate(buffer.remaining())
                        copy.put(buffer.duplicate())
                        copy.flip()
                        decoderFormat.setByteBuffer(key, copy)
                    }
                } catch (ignored: Exception) {
                }
            }
            if (mime == "audio/mp4a-latm") {
                try {
                    val profile = format.getInteger(MediaFormat.KEY_AAC_PROFILE)
                    decoderFormat.setInteger(MediaFormat.KEY_AAC_PROFILE, profile)
                } catch (ignored: Exception) {
                }
                decoderFormat.setInteger(MediaFormat.KEY_IS_ADTS, 0)
            }
            decoderFormat.setInteger(
                MediaFormat.KEY_PCM_ENCODING,
                android.media.AudioFormat.ENCODING_PCM_16BIT,
            )
            try {
                decoder.configure(decoderFormat, null, null, 0)
                decoder.start()
            } catch (e: Exception) {
                throw IllegalStateException(
                    "Decoder $mime gagal mulai: ${e.javaClass.simpleName}"
                )
            }

            var outputRate = inputRate
            var outputChannels = inputChannels.coerceAtLeast(1)
            var pcmEncoding = android.media.AudioFormat.ENCODING_PCM_16BIT
            val chunks = mutableListOf<ShortArray>()
            var totalSamples = 0
            val maxSamples = OPUS_SAMPLE_RATE * 10
            var inputDone = false
            var outputDone = false
            var fed = 0
            var syntheticPtsUs = 0L
            var lastActivityMs = System.currentTimeMillis()
            val bufferInfo = MediaCodec.BufferInfo()
            while (!outputDone) {
                if (isCancelled()) throw IllegalStateException("Konversi suara dibatalkan.")
                if (System.currentTimeMillis() - lastActivityMs > 15_000) {
                    throw IllegalStateException(
                        "Decoder suara macet (terumpan $fed sample)."
                    )
                }
                if (!inputDone) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        lastActivityMs = System.currentTimeMillis()
                        val buffer = decoder.getInputBuffer(inputIndex)
                        if (buffer == null || extractor.sampleTrackIndex < 0) {
                            decoder.queueInputBuffer(
                                inputIndex, 0, 0, syntheticPtsUs,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            buffer.clear()
                            val size = extractor.readSampleData(buffer, 0)
                            if (size < 0) {
                                decoder.queueInputBuffer(
                                    inputIndex, 0, 0, syntheticPtsUs,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            } else {
                                // Pts sintesis naik tegas dari urutan
                                // sample; pts container (negatif/edit
                                // list) sengaja tidak diteruskan.
                                decoder.queueInputBuffer(
                                    inputIndex, 0, size, syntheticPtsUs, 0,
                                )
                                syntheticPtsUs += 20_000
                                fed++
                                extractor.advance()
                            }
                        }
                    }
                }
                val outputIndex = decoder.dequeueOutputBuffer(bufferInfo, 10_000)
                when {
                    outputIndex >= 0 -> {
                        lastActivityMs = System.currentTimeMillis()
                        val isEos = bufferInfo.flags and
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (bufferInfo.size > 0 && outputRate > 0 &&
                            totalSamples < maxSamples
                        ) {
                            val buffer = decoder.getOutputBuffer(outputIndex)
                            if (buffer != null) {
                                val mono = outputBufferToMono(
                                    buffer, bufferInfo, outputChannels, pcmEncoding,
                                )
                                if (mono.isNotEmpty()) {
                                    val resampled = resampleMono(
                                        mono, outputRate, OPUS_SAMPLE_RATE,
                                    )
                                    val room = maxSamples - totalSamples
                                    val piece = if (resampled.size > room) {
                                        resampled.copyOf(room)
                                    } else {
                                        resampled
                                    }
                                    if (piece.isNotEmpty()) {
                                        chunks.add(piece)
                                        totalSamples += piece.size
                                    }
                                }
                            }
                        }
                        decoder.releaseOutputBuffer(outputIndex, false)
                        if (isEos) outputDone = true
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        lastActivityMs = System.currentTimeMillis()
                        val outFormat = decoder.outputFormat
                        try {
                            val sr = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            if (sr > 0) outputRate = sr
                        } catch (ignored: Exception) {
                        }
                        try {
                            val ch = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                            if (ch > 0) outputChannels = ch
                        } catch (ignored: Exception) {
                        }
                        try {
                            val enc = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            if (enc > 0) pcmEncoding = enc
                        } catch (ignored: Exception) {
                        }
                    }
                }
            }
            if (totalSamples == 0) {
                throw IllegalStateException(
                    "Suara tidak menghasilkan bunyi saat didecode " +
                        "(terumpan $fed sample); file mungkin rusak."
                )
            }
            val out = ShortArray(totalSamples)
            var offset = 0
            for (chunk in chunks) {
                chunk.copyInto(out, offset)
                offset += chunk.size
            }
            return out
        } finally {
            try {
                codec?.stop()
            } catch (ignored: Exception) {
            }
            try {
                codec?.release()
            } catch (ignored: Exception) {
            }
            extractor.release()
        }
    }

    private fun outputBufferToMono(
        buffer: ByteBuffer,
        info: MediaCodec.BufferInfo,
        channels: Int,
        pcmEncoding: Int,
    ): ShortArray {
        val slice = buffer.duplicate()
        slice.position(info.offset)
        slice.limit(info.offset + info.size)
        slice.order(ByteOrder.nativeOrder())
        return if (pcmEncoding == android.media.AudioFormat.ENCODING_PCM_FLOAT) {
            val floats = slice.asFloatBuffer()
            val frames = floats.remaining() / channels.coerceAtLeast(1)
            val out = ShortArray(frames)
            for (i in 0 until frames) {
                var sum = 0f
                for (c in 0 until channels) sum += floats.get(i * channels + c)
                out[i] = (sum / channels.coerceAtLeast(1) * 32767)
                    .toInt().coerceIn(-32768, 32767).toShort()
            }
            out
        } else {
            val shorts = slice.asShortBuffer()
            val interleaved = ShortArray(shorts.remaining())
            shorts.get(interleaved)
            downmixToMono(interleaved, channels)
        }
    }

    /**
     * Konversi satu file suara ke Ogg Opus mono 48 kHz di [destTmp],
     * lalu validasi hasil (magic, ukuran <=255.000 target aman, durasi
     * terbaca <=10 detik). Mengembalikan SoundInfo hasil.
     */
    fun convertFileToOpus(
        context: Context,
        source: File,
        destTmp: File,
        isCancelled: () -> Boolean = { false },
    ): SoundInfo {
        val pcm = decodeFileToPcm48kMono(source, isCancelled)
        val packets = encodePcmToOggOpus(pcm, destTmp, isCancelled)
        val header = readHeader(destTmp)
        if (soundMagic(header) != SoundMagic.OGG_OPUS ||
            opusHeadChannels(header) != 1
        ) {
            destTmp.delete()
            throw IllegalStateException("Hasil konversi Opus tidak valid (header rusak).")
        }
        // Durasi yang bisa diputar = panjang PCM asli. Durasi dari
        // retriever bisa ikut menghitung pre-skip (10 detik persis
        // terbaca 10.006 ms) dan menggagalkan validasi batas WA.
        val durationMs = (pcm.size.toLong() * 1000 / OPUS_SAMPLE_RATE)
            .coerceAtLeast(1)
        val error = validateSound(
            "opus", destTmp.length(), durationMs, WaSpec.SOUND_ENCODE_MAX_BYTES,
        )
        if (error != null) {
            destTmp.delete()
            throw IllegalStateException("Hasil konversi Opus tidak lolos: $error")
        }
        DebugLog.log(
            context, "suara",
            "konversi opus ok sumber=${source.extension.lowercase()} " +
                "ukuranLama=${source.length()} ukuranBaru=${destTmp.length()} " +
                "durasiMs=$durationMs paket=$packets sampel=${pcm.size}",
        )
        return SoundInfo("opus", destTmp.length(), durationMs)
    }

    /** Baca maks 512 byte pertama file untuk cek magic/OpusHead. */
    fun readHeader(file: File): ByteArray {
        if (!file.exists()) return ByteArray(0)
        return try {
            file.inputStream().use { stream ->
                val buffer = ByteArray(512)
                var read = 0
                while (read < buffer.size) {
                    val n = stream.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                buffer.copyOf(read)
            }
        } catch (e: Exception) {
            ByteArray(0)
        }
    }
}

/** Hasil migrasi suara satu paket; [error] menyebut nomor stiker. */
data class SoundMigrationResult(
    val stickers: List<StickerItem>,
    val convertedCount: Int,
    val error: String?,
)

/**
 * Migrasi suara lama satu paket ke Ogg Opus, atomik per paket: semua
 * konversi ditulis ke file tmp dulu dan divalidasi; satu saja gagal =
 * semua tmp dibuang, file + metadata lama utuh (rollback), error
 * menyebut nomor stiker. Semua lolos = rename final, file lama format
 * lain dihapus, metadata baru dikembalikan untuk disimpan pemanggil
 * (yang juga menaikkan image_data_version + notifyChange).
 * [onProgress] menerima (selesai, totalKonversi).
 */
fun migratePackSoundsToOpus(
    context: Context,
    pack: StickerPack,
    store: PackStore,
    onProgress: (Int, Int) -> Unit = { _, _ -> },
): SoundMigrationResult {
    val sdkInt = Build.VERSION.SDK_INT
    // Salinan: migrasi jalan di IO, UI bisa menghapus stiker bersamaan.
    val snapshot = pack.stickers.toList()
    class Job(
        val index: Int,
        val sticker: StickerItem,
        val source: File,
        val reason: SoundConvertReason,
    )
    val jobs = mutableListOf<Job>()
    for ((index, sticker) in snapshot.withIndex()) {
        val soundName = sticker.soundFileName ?: continue
        val source = store.stickerFile(pack.id, soundName)
        if (!source.exists() || source.length() <= 0) continue // validasi yang menilai
        val reason = soundConvertReason(
            soundName, source.length(), OpusSoundOps.readHeader(source), sdkInt,
        ) ?: continue
        jobs.add(Job(index, sticker, source, reason))
    }
    if (jobs.isEmpty()) {
        if (!opusEncoderAvailable(sdkInt) &&
            snapshot.any { it.soundFileName != null }
        ) {
            DebugLog.log(
                context, "suara",
                "konversi opus dilewati sebab=encoder_tidak_tersedia_api$sdkInt " +
                    "fallback=suara_lama_apa_adanya",
            )
        }
        return SoundMigrationResult(snapshot, 0, null)
    }
    val dir = store.packDir(pack.id)
    val tmpFiles = mutableListOf<File>()
    val converted = mutableMapOf<Int, SoundInfo>()
    try {
        for ((done, job) in jobs.withIndex()) {
            onProgress(done, jobs.size)
            DebugLog.log(
                context, "suara",
                "konversi opus mulai stiker=${job.index + 1} " +
                    "sebab=${job.reason.name.lowercase()} " +
                    "formatLama=${job.source.extension.lowercase()} " +
                    "ukuranLama=${job.source.length()}",
            )
            val tmp = File(dir, "sound_${job.sticker.id}.opus.convert.tmp")
            tmpFiles.add(tmp)
            if (tmp.exists()) tmp.delete()
            val info = try {
                OpusSoundOps.convertFileToOpus(context, job.source, tmp)
            } catch (e: Exception) {
                throw IllegalStateException(
                    "Stiker ${job.index + 1}: suara lama gagal diubah ke Opus. " +
                        (e.message ?: "Sebab tidak dikenal.") +
                        " Paket tidak diubah; perbaiki lewat menu Suara stiker itu."
                )
            }
            converted[job.index] = info
            onProgress(done + 1, jobs.size)
        }
    } catch (e: Exception) {
        tmpFiles.forEach { it.delete() }
        DebugLog.log(
            context, "suara",
            "konversi opus gagal rollback=utuh sebab=${e.message?.take(160)}",
        )
        return SoundMigrationResult(
            snapshot, 0,
            e.message ?: "Konversi suara ke Opus gagal. Paket tidak diubah.",
        )
    }
    // Commit: rename tmp ke final, hapus file lama format lain.
    val updated = snapshot.toMutableList()
    for (job in jobs) {
        val info = converted.getValue(job.index)
        val tmp = File(dir, "sound_${job.sticker.id}.opus.convert.tmp")
        val dest = File(dir, "sound_${job.sticker.id}.opus")
        if (dest.exists() && dest != job.source) dest.delete()
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        if (job.source != dest) job.source.delete()
        listOf("m4a").forEach { ext ->
            File(dir, "sound_${job.sticker.id}.$ext").delete()
        }
        updated[job.index] = job.sticker.copy(
            soundFileName = dest.name,
            soundSizeBytes = info.sizeBytes,
            soundDurationMs = info.durationMs,
        )
    }
    DebugLog.log(
        context, "suara",
        "konversi opus selesai paket=${jobs.size} stiker " +
            "nomor=[${jobs.joinToString(",") { (it.index + 1).toString() }}]",
    )
    return SoundMigrationResult(updated, jobs.size, null)
}
