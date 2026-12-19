package com.arbdevai.sstiker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrimLogicTest {

    @Test
    fun snapKeSepersepuluhDetik() {
        assertEquals(0L, snapTrimMs(0))
        assertEquals(0L, snapTrimMs(49))
        assertEquals(100L, snapTrimMs(50))
        assertEquals(12_300L, snapTrimMs(12_340))
        assertEquals(12_400L, snapTrimMs(12_360))
    }

    @Test
    fun normalisasiClampDurasiDanTepi() {
        // durasi > 10 detik dipotong 10, start di-snap
        assertEquals(
            TrimWindow(5_000, 10_000),
            normalizeTrimWindow(180_000, 5_040, 30_000),
        )
        // durasi di bawah minimum naik ke 0,5 detik
        assertEquals(
            TrimWindow(0, 500),
            normalizeTrimWindow(180_000, 0, 100),
        )
        // jendela melewati akhir digeser masuk, durasi dipertahankan
        assertEquals(
            TrimWindow(170_000, 10_000),
            normalizeTrimWindow(180_000, 175_000, 10_000),
        )
        // video pendek: seluruh video jadi jendela
        assertEquals(
            TrimWindow(0, 3_200),
            normalizeTrimWindow(3_200, 1_000, 10_000),
        )
        // video di bawah minimum: apa adanya
        assertEquals(
            TrimWindow(0, 300),
            normalizeTrimWindow(300, 0, 10_000),
        )
        assertEquals(TrimWindow(0, 0), normalizeTrimWindow(0, 0, 10_000))
    }

    @Test
    fun geserBadanDurasiTetapBerhentiDiTepi() {
        val w = TrimWindow(10_000, 8_000)
        assertEquals(
            TrimWindow(15_000, 8_000),
            moveTrimWindow(w, 5_000, 180_000),
        )
        assertEquals(
            TrimWindow(0, 8_000),
            moveTrimWindow(w, -60_000, 180_000),
        )
        assertEquals(
            TrimWindow(172_000, 8_000),
            moveTrimWindow(w, 600_000, 180_000),
        )
        // geser halus 0,1 detik persis
        assertEquals(
            TrimWindow(10_100, 8_000),
            moveTrimWindow(w, 100, 180_000),
        )
    }

    @Test
    fun tarikUjungKiriKananTetap() {
        val w = TrimWindow(20_000, 6_000) // 20-26 dtk
        // tarik kiri ke 18: durasi 8, kanan tetap 26
        assertEquals(
            TrimWindow(18_000, 8_000),
            resizeTrimStart(w, 18_000, 180_000),
        )
        // tarik kiri melewati maks 10 detik: berhenti di 16
        assertEquals(
            TrimWindow(16_000, 10_000),
            resizeTrimStart(w, 0, 180_000),
        )
        // tarik kiri melewati kanan: durasi minimum 0,5
        assertEquals(
            TrimWindow(25_500, 500),
            resizeTrimStart(w, 40_000, 180_000),
        )
        // tarik kanan ke 30: durasi maks 10 berhenti di 30 persis
        assertEquals(
            TrimWindow(20_000, 10_000),
            resizeTrimEnd(w, 60_000, 180_000),
        )
        // tarik kanan ke dalam: durasi minimum
        assertEquals(
            TrimWindow(20_000, 500),
            resizeTrimEnd(w, 20_100, 180_000),
        )
        // tarik kanan melewati akhir video: berhenti di akhir
        assertEquals(
            TrimWindow(175_000, 5_000),
            resizeTrimEnd(TrimWindow(175_000, 3_000), 999_000, 180_000),
        )
    }

    @Test
    fun jendelaBerikutnyaMajuDanHabisDiAkhir() {
        // potongan berikutnya mulai persis di akhir potongan lama
        assertEquals(
            TrimWindow(10_000, 10_000),
            nextTrimWindow(TrimWindow(0, 10_000), 180_000),
        )
        assertEquals(
            TrimWindow(20_000, 10_000),
            nextTrimWindow(TrimWindow(10_000, 10_000), 180_000),
        )
        // sisa lebih pendek dari durasi: durasi ikut sisa
        assertEquals(
            TrimWindow(175_000, 5_000),
            nextTrimWindow(TrimWindow(165_000, 10_000), 180_000),
        )
        // sisa di bawah minimum: tidak ada potongan berikutnya
        assertNull(nextTrimWindow(TrimWindow(170_000, 9_800), 180_000))
        assertNull(nextTrimWindow(TrimWindow(170_000, 10_000), 180_000))
    }

    @Test
    fun rentangTerlihatZoomMemuatJendela() {
        val video = 300_000L
        // span >= durasi = seluruh video
        assertEquals(
            VisibleRange(0, video),
            visibleRangeFor(video, TrimWindow(0, 10_000), 0),
        )
        assertEquals(
            VisibleRange(0, video),
            visibleRangeFor(video, TrimWindow(0, 10_000), 600_000),
        )
        // zoom 60 detik di sekitar jendela tengah
        val mid = visibleRangeFor(video, TrimWindow(150_000, 10_000), 60_000)
        assertEquals(60_000L, mid.spanMs)
        assertTrue(mid.startMs <= 150_000 && mid.endMs >= 160_000)
        // jendela di awal: rentang mulai 0
        assertEquals(
            VisibleRange(0, 60_000),
            visibleRangeFor(video, TrimWindow(0, 10_000), 60_000),
        )
        // jendela di akhir: rentang berakhir di akhir video
        assertEquals(
            VisibleRange(240_000, 300_000),
            visibleRangeFor(video, TrimWindow(290_000, 10_000), 60_000),
        )
        // rentang lama dipertahankan selama jendela masih di dalamnya
        val prev = VisibleRange(100_000, 160_000)
        assertEquals(
            prev,
            visibleRangeFor(video, TrimWindow(120_000, 10_000), 60_000, prev),
        )
        // jendela keluar kanan: rentang geser seminimal mungkin
        assertEquals(
            VisibleRange(105_000, 165_000),
            visibleRangeFor(video, TrimWindow(155_000, 10_000), 60_000, prev),
        )
    }

    @Test
    fun konversiXPikselBolakBalik() {
        val range = VisibleRange(60_000, 120_000)
        assertEquals(0f, timelineXForMs(60_000, range, 360f), 0.01f)
        assertEquals(360f, timelineXForMs(120_000, range, 360f), 0.01f)
        assertEquals(180f, timelineXForMs(90_000, range, 360f), 0.01f)
        assertEquals(60_000L, timelineMsForX(0f, range, 360f))
        assertEquals(120_000L, timelineMsForX(360f, range, 360f))
        assertEquals(90_000L, timelineMsForX(180f, range, 360f))
        // di luar lebar di-clamp
        assertEquals(120_000L, timelineMsForX(999f, range, 360f))
        assertEquals(60_000L, timelineMsForX(-5f, range, 360f))
    }

    @Test
    fun modeSeretUjungMenangAtasBadan() {
        val range = VisibleRange(0, 60_000)
        val w = TrimWindow(20_000, 10_000) // x 120..180 di lebar 360
        val handle = 24f
        assertEquals(
            TrimDragMode.START,
            trimDragModeAt(122f, w, range, 360f, handle),
        )
        assertEquals(
            TrimDragMode.END,
            trimDragModeAt(178f, w, range, 360f, handle),
        )
        assertEquals(
            TrimDragMode.BODY,
            trimDragModeAt(150f, w, range, 360f, handle),
        )
        // di luar jendela: badan (jendela melompat ke sentuhan)
        assertEquals(
            TrimDragMode.BODY,
            trimDragModeAt(300f, w, range, 360f, handle),
        )
        // jendela sempit: ujung terdekat menang
        val narrow = TrimWindow(20_000, 500) // x 120..123
        assertEquals(
            TrimDragMode.START,
            trimDragModeAt(120f, narrow, range, 360f, handle),
        )
        assertEquals(
            TrimDragMode.END,
            trimDragModeAt(124f, narrow, range, 360f, handle),
        )
    }

    @Test
    fun terapkanSeretanSemuaMode() {
        val video = 180_000L
        val w = TrimWindow(20_000, 10_000)
        // badan: geser sebesar selisih sentuhan, bukan ke jari
        assertEquals(
            TrimWindow(25_000, 10_000),
            applyTrimDrag(TrimDragMode.BODY, w, 24_000, 29_000, video),
        )
        // sentuhan awal di luar jendela: jendela dipusatkan ke
        // sentuhan lalu mengikuti selisih
        assertEquals(
            TrimWindow(95_000, 10_000),
            applyTrimDrag(TrimDragMode.BODY, w, 100_000, 100_000, video),
        )
        assertEquals(
            TrimWindow(100_000, 10_000),
            applyTrimDrag(TrimDragMode.BODY, w, 100_000, 105_000, video),
        )
        // ujung kiri ditarik masuk 2 detik
        assertEquals(
            TrimWindow(22_000, 8_000),
            applyTrimDrag(TrimDragMode.START, w, 20_000, 22_000, video),
        )
        // ujung kanan ditarik masuk 3 detik
        assertEquals(
            TrimWindow(20_000, 7_000),
            applyTrimDrag(TrimDragMode.END, w, 30_000, 27_000, video),
        )
    }
}
