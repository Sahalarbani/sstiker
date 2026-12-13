package com.arbdevai.sstiker

import java.io.ByteArrayOutputStream
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixture statis dibangun manual: payload VP8/VP8L palsu dengan header
 * dimensi yang benar (mux/parser tidak men-decode bitstream, hanya
 * membaca header). Dua fixture animated asli dari Pillow (libwebp)
 * di-embed base64 untuk membuktikan parser cocok dengan file nyata,
 * termasuk semantik x/y ANMF yang disimpan dibagi 2.
 */
class WebPAnimTest {

    // --------------------------------------------------------------
    // Pembangun fixture
    // --------------------------------------------------------------

    private fun chunk(fourCc: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(fourCc.toByteArray(Charsets.US_ASCII))
        writeU32Le(out, payload.size)
        out.write(payload)
        if (payload.size and 1 == 1) out.write(0)
        return out.toByteArray()
    }

    private fun riff(vararg chunks: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        for (c in chunks) body.write(c)
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeU32Le(out, body.size() + 4)
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    private fun writeU32Le(out: ByteArrayOutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 24) and 0xFF)
    }

    private fun vp8xPayload(flags: Int, width: Int, height: Int): ByteArray {
        val p = ByteArray(10)
        p[0] = flags.toByte()
        writeU24Le(p, 4, width - 1)
        writeU24Le(p, 7, height - 1)
        return p
    }

    private fun writeU24Le(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        out[offset + 2] = ((value ushr 16) and 0xFF).toByte()
    }

    /** Header VP8 lossy palsu: frame tag + magic 9D 01 2A + dimensi 14-bit. */
    private fun vp8Payload(width: Int, height: Int, extraBytes: Int = 4): ByteArray {
        val p = ByteArray(10 + extraBytes)
        p[3] = 0x9D.toByte()
        p[4] = 0x01
        p[5] = 0x2A
        p[6] = (width and 0xFF).toByte()
        p[7] = ((width ushr 8) and 0x3F).toByte()
        p[8] = (height and 0xFF).toByte()
        p[9] = ((height ushr 8) and 0x3F).toByte()
        return p
    }

    /** Header VP8L palsu: signature 0x2F + (w-1)/(h-1) 14-bit + bit alpha. */
    private fun vp8lPayload(width: Int, height: Int, alpha: Boolean): ByteArray {
        val bits = (width - 1) or ((height - 1) shl 14) or (if (alpha) 1 shl 28 else 0)
        val p = ByteArray(9)
        p[0] = 0x2F
        p[1] = (bits and 0xFF).toByte()
        p[2] = ((bits ushr 8) and 0xFF).toByte()
        p[3] = ((bits ushr 16) and 0xFF).toByte()
        p[4] = ((bits ushr 24) and 0xFF).toByte()
        return p
    }

    /** Statis lossy + alpha: VP8X(alpha) + ALPH (ganjil, uji padding) + VP8. */
    private fun staticLossyAlpha(width: Int = 16, height: Int = 12): ByteArray = riff(
        chunk("VP8X", vp8xPayload(0x10, width, height)),
        chunk("ALPH", byteArrayOf(1, 2, 3, 4, 5)),
        chunk("VP8 ", vp8Payload(width, height)),
    )

    /** Statis lossless tanpa VP8X: VP8L saja. */
    private fun staticLossless(width: Int = 16, height: Int = 12, alpha: Boolean = true): ByteArray =
        riff(chunk("VP8L", vp8lPayload(width, height, alpha)))

    /** Statis lossy tanpa alpha: VP8 saja. */
    private fun staticLossy(width: Int = 16, height: Int = 12): ByteArray =
        riff(chunk("VP8 ", vp8Payload(width, height)))

    private fun containsFourCc(bytes: ByteArray, fourCc: String): Boolean {
        val needle = fourCc.toByteArray(Charsets.US_ASCII)
        outer@ for (i in 0..bytes.size - 4) {
            for (j in 0 until 4) if (bytes[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    // --------------------------------------------------------------
    // mux -> parse balik
    // --------------------------------------------------------------

    @Test
    fun muxLaluParseBalik() {
        val muxed = WebPAnim.mux(
            width = 16,
            height = 12,
            staticFrames = listOf(staticLossyAlpha(), staticLossless(), staticLossy()),
            durationsMs = listOf(100, 250, 0),
            loopCount = 3,
        )
        assertNotNull(muxed)
        muxed!!
        assertTrue(WebPAnim.isWebP(muxed))

        val info = WebPAnim.parseInfo(muxed)
        assertNotNull(info)
        info!!
        assertEquals(16, info.width)
        assertEquals(12, info.height)
        assertEquals(3, info.frameCount)
        assertEquals(listOf(100, 250, 0), info.durationsMs)
        assertEquals(350, info.totalDurationMs)
        assertTrue(info.hasAlpha)
        assertEquals(3, info.loopCount)

        val frames = WebPAnim.parseFrames(muxed)
        assertNotNull(frames)
        frames!!
        assertEquals(3, frames.size)
        for (frame in frames) {
            assertEquals(0, frame.x)
            assertEquals(0, frame.y)
            assertEquals(16, frame.width)
            assertEquals(12, frame.height)
            assertFalse(frame.blend) // mux: no-blend
            assertFalse(frame.disposeToBackground)
            assertTrue(WebPAnim.isWebP(frame.staticWebp))
            assertEquals("RIFF", String(frame.staticWebp, 0, 4, Charsets.US_ASCII))
            assertEquals("WEBP", String(frame.staticWebp, 8, 4, Charsets.US_ASCII))
        }
        assertEquals(listOf(100, 250, 0), frames.map { it.durationMs })
        // Frame 0: ALPH+VP8 dibungkus VP8X; frame 1: VP8L polos; frame 2: VP8 polos.
        assertTrue(containsFourCc(frames[0].staticWebp, "VP8X"))
        assertTrue(containsFourCc(frames[0].staticWebp, "ALPH"))
        assertTrue(containsFourCc(frames[0].staticWebp, "VP8 "))
        assertTrue(containsFourCc(frames[1].staticWebp, "VP8L"))
        assertFalse(containsFourCc(frames[1].staticWebp, "VP8X"))
        assertTrue(containsFourCc(frames[2].staticWebp, "VP8 "))
        assertFalse(containsFourCc(frames[2].staticWebp, "ALPH"))
        assertFalse(containsFourCc(frames[2].staticWebp, "VP8X"))
        // staticWebp hasil parse adalah statis: bukan animasi.
        assertNull(WebPAnim.parseInfo(frames[0].staticWebp))
    }

    @Test
    fun muxTanpaAlphaLoopSelamanya() {
        val muxed = WebPAnim.mux(
            16, 12,
            listOf(staticLossy(), staticLossless(alpha = false)),
            listOf(50, 50),
        )
        assertNotNull(muxed)
        val info = WebPAnim.parseInfo(muxed!!)
        assertNotNull(info)
        assertFalse(info!!.hasAlpha)
        assertEquals(0, info.loopCount)
    }

    @Test
    fun muxMenolakInputTidakValid() {
        val dua = listOf(staticLossy(), staticLossy())
        // < 2 frame
        assertNull(WebPAnim.mux(16, 12, listOf(staticLossy()), listOf(100)))
        assertNull(WebPAnim.mux(16, 12, emptyList(), emptyList()))
        // durasi tidak cocok
        assertNull(WebPAnim.mux(16, 12, dua, listOf(100)))
        assertNull(WebPAnim.mux(16, 12, dua, listOf(100, -1)))
        // loop di luar uint16, canvas tidak valid
        assertNull(WebPAnim.mux(16, 12, dua, listOf(100, 100), loopCount = 65536))
        assertNull(WebPAnim.mux(0, 12, dua, listOf(100, 100)))
        // tanpa chunk gambar (VP8X+ALPH saja / RIFF kosong)
        val tanpaGambar = riff(
            chunk("VP8X", vp8xPayload(0x10, 16, 12)),
            chunk("ALPH", byteArrayOf(1, 2, 3)),
        )
        assertNull(WebPAnim.mux(16, 12, listOf(tanpaGambar, staticLossy()), listOf(100, 100)))
        assertNull(WebPAnim.mux(16, 12, listOf(riff(), staticLossy()), listOf(100, 100)))
        // bukan WebP
        assertNull(WebPAnim.mux(16, 12, listOf(byteArrayOf(1, 2, 3), staticLossy()), listOf(100, 100)))
        // dimensi frame != canvas: dari VP8X, dari header VP8, dari header VP8L
        assertNull(
            WebPAnim.mux(16, 12, listOf(staticLossyAlpha(8, 12), staticLossy()), listOf(100, 100)),
        )
        assertNull(WebPAnim.mux(16, 12, listOf(staticLossy(16, 10), staticLossy()), listOf(100, 100)))
        assertNull(WebPAnim.mux(16, 12, listOf(staticLossless(20, 12), staticLossy()), listOf(100, 100)))
        // frame yang sendiri animasi ditolak
        val animasi = WebPAnim.mux(16, 12, dua, listOf(100, 100))!!
        assertNull(WebPAnim.mux(16, 12, listOf(animasi, staticLossy()), listOf(100, 100)))
    }

    // --------------------------------------------------------------
    // parse: statis / rusak / sub-rect manual
    // --------------------------------------------------------------

    @Test
    fun parseStatisDanRusakNull() {
        assertNull(WebPAnim.parseInfo(staticLossyAlpha()))
        assertNull(WebPAnim.parseFrames(staticLossless()))
        assertNull(WebPAnim.parseInfo(ByteArray(0)))
        assertNull(WebPAnim.parseInfo(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)))
        assertFalse(WebPAnim.isWebP(ByteArray(0)))
        assertTrue(WebPAnim.isWebP(staticLossy()))

        val muxed = WebPAnim.mux(
            16, 12,
            listOf(staticLossyAlpha(), staticLossy()),
            listOf(100, 100),
        )!!
        // Terpotong di tengah chunk terakhir.
        assertNull(WebPAnim.parseInfo(muxed.copyOf(muxed.size - 3)))
        assertNull(WebPAnim.parseFrames(muxed.copyOf(20)))
    }

    @Test
    fun parseAnmfSubRectDanFlags() {
        // ANMF manual: x mentah 2, y mentah 3 -> x=4, y=6 (disimpan /2);
        // flags bit0=1 (dispose), bit1=0 (blend).
        val header = ByteArray(16)
        writeU24Le(header, 0, 2)
        writeU24Le(header, 3, 3)
        writeU24Le(header, 6, 5) // width 6
        writeU24Le(header, 9, 3) // height 4
        writeU24Le(header, 12, 120)
        header[15] = 0x01
        val anmfPayload = ByteArrayOutputStream()
        anmfPayload.write(header)
        anmfPayload.write(chunk("VP8L", vp8lPayload(6, 4, alpha = false)))
        val animPayload = ByteArray(6) // bg transparan, loop 0
        val bytes = riff(
            chunk("VP8X", vp8xPayload(0x02, 32, 24)),
            chunk("ANIM", animPayload),
            chunk("ANMF", anmfPayload.toByteArray()),
        )
        val info = WebPAnim.parseInfo(bytes)
        assertNotNull(info)
        assertEquals(32, info!!.width)
        assertEquals(24, info.height)
        assertEquals(1, info.frameCount)
        assertFalse(info.hasAlpha)

        val frames = WebPAnim.parseFrames(bytes)
        assertNotNull(frames)
        val frame = frames!!.single()
        assertEquals(4, frame.x)
        assertEquals(6, frame.y)
        assertEquals(6, frame.width)
        assertEquals(4, frame.height)
        assertEquals(120, frame.durationMs)
        assertTrue(frame.blend)
        assertTrue(frame.disposeToBackground)
        assertTrue(WebPAnim.isWebP(frame.staticWebp))
    }

    // --------------------------------------------------------------
    // Fixture asli Pillow/libwebp
    // --------------------------------------------------------------

    @Test
    fun parseAnimatedAsliPillowLossyAlpha() {
        // Pillow: 16x12, 2 frame RGBA lossy (frame 0 ALPH+VP8, frame 1
        // VP8 saja), durasi 100/250 ms, loop 3.
        val bytes = Base64.getDecoder().decode(
            "UklGRtYAAABXRUJQVlA4WAoAAAASAAAADwAACwAAQU5JTQYAAAAAAAAAAwBBTk1GXAAAAAAAAAAAAA8A" +
                "AAsAAGQAAAJBTFBICgAAAAEHUMCICERE/wNWUDggMgAAADABAJ0BKhAADAABQCYloAADcAD+8ut///" +
                "mwP/bz/wR6Af//0uD//pcH//S4P/SkAAAAQU5NRkYAAAAAAAAAAAAPAAALAAD6AAAAVlA4IC4AAAA0" +
                "AQCdASoQAAwAAAAmJaAAA3AA/vtV4///S4P/+lwf/9Lg/9Lg//rV5Vesq6AA",
        )
        val info = WebPAnim.parseInfo(bytes)
        assertNotNull(info)
        info!!
        assertEquals(16, info.width)
        assertEquals(12, info.height)
        assertEquals(2, info.frameCount)
        assertEquals(listOf(100, 250), info.durationsMs)
        assertEquals(350, info.totalDurationMs)
        assertTrue(info.hasAlpha)
        assertEquals(3, info.loopCount)

        val frames = WebPAnim.parseFrames(bytes)!!
        assertEquals(2, frames.size)
        // Frame pertama libwebp: no-blend; frame kedua: blend.
        assertFalse(frames[0].blend)
        assertTrue(frames[1].blend)
        assertFalse(frames[0].disposeToBackground)
        assertTrue(containsFourCc(frames[0].staticWebp, "ALPH"))
        assertTrue(containsFourCc(frames[0].staticWebp, "VP8 "))
        assertTrue(containsFourCc(frames[0].staticWebp, "VP8X"))
        assertFalse(containsFourCc(frames[1].staticWebp, "ALPH"))
    }

    @Test
    fun parseAnimatedAsliPillowSubRect() {
        // Pillow lossless 32x24: frame 0 full-canvas, frame 1 sub-rect
        // hasil optimasi libwebp untuk perubahan piksel di (4,6) ukuran
        // 6x4. ANMF mentahnya x=2, y=3 — membuktikan x/y disimpan /2.
        val bytes = Base64.getDecoder().decode(
            "UklGRoQAAABXRUJQVlA4WAoAAAACAAAAHwAAFwAAQU5JTQYAAAAAAAAAAABBTk1GKAAAAAAAAAAAAB8A" +
                "ABcAAGQAAAJWUDhMDwAAAC8fwAUAB9D/iP4HIqL/AQBBTk1GKAAAAAIAAAMAAAUAAAMAAGQAAABWUDhM" +
                "EAAAAC8FwAAAB9D//kf/AxHR/wA=",
        )
        val info = WebPAnim.parseInfo(bytes)
        assertNotNull(info)
        info!!
        assertEquals(32, info.width)
        assertEquals(24, info.height)
        assertEquals(2, info.frameCount)
        assertEquals(listOf(100, 100), info.durationsMs)
        // Semua piksel opak: libwebp tidak memasang flag alpha VP8X
        // maupun bit alpha VP8L, jadi hasAlpha false.
        assertFalse(info.hasAlpha)
        assertEquals(0, info.loopCount)

        val frames = WebPAnim.parseFrames(bytes)!!
        assertEquals(0, frames[0].x)
        assertEquals(32, frames[0].width)
        assertEquals(4, frames[1].x)
        assertEquals(6, frames[1].y)
        assertEquals(6, frames[1].width)
        assertEquals(4, frames[1].height)
        assertTrue(containsFourCc(frames[1].staticWebp, "VP8L"))
    }
}
