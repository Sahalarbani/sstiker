package com.arbdevai.sstiker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimLogicTest {

    @Test
    fun trimDanKecepatan() {
        val durations = listOf(100, 100, 100, 100) // total 400ms
        val plan = planFrames(durations, trimStartMs = 100, trimEndMs = 300, speed = 1f)
        assertEquals(listOf(1, 2), plan.map { it.index })
        assertEquals(200, plan.sumOf { it.durationMs })
        // kecepatan 2x: durasi separuh
        val fast = planFrames(durations, 0, 400, speed = 2f)
        assertEquals(200, fast.sumOf { it.durationMs })
        // kecepatan 0.5x: durasi dobel
        val slow = planFrames(durations, 0, 400, speed = 0.5f)
        assertEquals(800, slow.sumOf { it.durationMs })
        // trim sebagian frame
        val partial = planFrames(durations, 50, 250, speed = 1f)
        assertEquals(listOf(0, 1, 2), partial.map { it.index })
        assertEquals(200, partial.sumOf { it.durationMs })
    }

    @Test
    fun totalDipotongSepuluhDetik() {
        val durations = List(200) { 100 } // 20 detik
        val plan = planFrames(durations, 0, 20_000, speed = 1f)
        assertTrue(plan.sumOf { it.durationMs } <= WaSpec.ANIM_MAX_MS)
        assertTrue(plan.all { it.durationMs >= WaSpec.ANIM_MIN_FRAME_MS })
    }

    @Test
    fun minimalDuaFrame() {
        val plan = planFrames(listOf(500), 0, 500, speed = 1f)
        assertEquals(2, plan.size)
        // trim kosong tetap 2 frame
        val empty = planFrames(listOf(100, 100), 100, 100, speed = 1f)
        assertEquals(2, empty.size)
    }

    @Test
    fun strideMenggabungDurasi() {
        val plan = (0 until 6).map { FramePlan(it, 100) }
        val strided = applyStride(plan, 2)
        assertEquals(listOf(0, 2, 4), strided.map { it.index })
        assertEquals(600, strided.sumOf { it.durationMs })
        assertEquals(plan, applyStride(plan, 1))
    }

    @Test
    fun percobaanEncode() {
        val few = encodeAttempts(5)
        assertTrue(few.all { it.stride == 1 })
        assertEquals(few.map { it.quality }.sortedDescending(), few.map { it.quality })
        val many = encodeAttempts(80)
        assertTrue(many.any { it.stride == 2 })
        assertTrue(many.any { it.stride == 4 })
    }

    @Test
    fun samplingDecode() {
        assertEquals(1, decodeStride(50))
        assertEquals(2, decodeStride(150))
        assertEquals(4, decodeStride(400))
        assertEquals(listOf(200, 200), sampledDurations(listOf(100, 100, 100, 100), 2))
        assertEquals(listOf(100, 100), sampledDurations(listOf(100, 100), 1))
    }

    @Test
    fun validasiPaketAnimasi() {
        val animPack = StickerPack(
            id = "p1", name = "Anim", publisher = "Saya", animated = true,
            stickers = mutableListOf(
                StickerItem("a", "a.webp", 400_000, animated = true, frameCount = 10, durationMs = 1000),
                StickerItem("b", "b.webp", 500_000, animated = true, frameCount = 2, durationMs = 10_000),
                StickerItem("c", "c.webp", 10_000, animated = true, frameCount = 3, durationMs = 300),
            ),
        )
        assertNull(validatePackContents(animPack, listOf(400_000, 500_000, 10_000)))
        // file animasi lewat batas resmi 500.000 byte ditolak,
        // termasuk 508.156 byte kasus user dan 512.000 batas lama
        assertNotNull(validatePackContents(animPack, listOf(400_000, 500_001, 10_000)))
        assertNotNull(validatePackContents(animPack, listOf(400_000, 508_156, 10_000)))
        assertNotNull(validatePackContents(animPack, listOf(400_000, 500L * 1024, 10_000)))
        // file hilang ditolak
        assertNotNull(validatePackContents(animPack, listOf(400_000, -1, 10_000)))
        // campur statis di paket animasi ditolak
        val mixed = StickerPack(
            id = "p2", name = "Campur", publisher = "Saya", animated = true,
            stickers = mutableListOf(
                StickerItem("a", "a.webp", 10_000, animated = false),
                StickerItem("b", "b.webp", 10_000, animated = true, frameCount = 2, durationMs = 200),
                StickerItem("c", "c.webp", 10_000, animated = true, frameCount = 2, durationMs = 200),
            ),
        )
        assertNotNull(validatePackContents(mixed, listOf(10_000, 10_000, 10_000)))
        // paket statis: batas 100.000 byte, bukan 500.000
        val staticPack = StickerPack(
            id = "p3", name = "Statis", publisher = "Saya", animated = false,
            stickers = mutableListOf(
                StickerItem("a", "a.webp", 150_000),
                StickerItem("b", "b.webp", 10_000),
                StickerItem("c", "c.webp", 10_000),
            ),
        )
        assertNotNull(validatePackContents(staticPack, listOf(150_000, 10_000, 10_000)))
        assertEquals(500_000, stickerSizeLimit(true))
        assertEquals(100_000, stickerSizeLimit(false))
    }

    @Test
    fun dataLamaDefaultStatis() {
        // packs.json v1.0.1 tidak punya field animated/frames/durationMs;
        // model default-nya statis (PackStore memakai optBoolean/optInt default).
        val pack = StickerPack(id = "lama", name = "Lama", publisher = "Saya")
        assertEquals(false, pack.animated)
        val sticker = StickerItem("a", "a.webp", 10_000)
        assertEquals(false, sticker.animated)
        assertEquals(0, sticker.frameCount)
        assertEquals(0, sticker.durationMs)
    }
}
