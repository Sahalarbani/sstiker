package com.arbdevai.sstiker

import kotlin.math.roundToLong

/**
 * Logika murni jendela potong garis waktu video (v1.4.0 Bagian 3).
 * Tanpa Android API supaya bisa di-unit-test di JVM. UI-nya di
 * VideoTimeline.kt, sesi videonya dipertahankan AppRoot.
 *
 * Aturan: jendela maks 10 detik (batas WA), min 0,5 detik (sama
 * seperti slider lama), semua tepi di-snap ke kelipatan 0,1 detik
 * supaya angka mulai-akhir yang ditampilkan persis sama dengan
 * rentang yang diekstrak mesin.
 */
const val TRIM_MIN_MS = 500L
const val TRIM_MAX_MS = 10_000L
const val TRIM_STEP_MS = 100L

/** Jendela potong [startMs, startMs + durationMs). */
data class TrimWindow(val startMs: Long, val durationMs: Long) {
    val endMs: Long get() = startMs + durationMs
}

/** Snap ke kelipatan 0,1 detik terdekat. */
fun snapTrimMs(ms: Long): Long =
    (ms.toDouble() / TRIM_STEP_MS).roundToLong() * TRIM_STEP_MS

/**
 * Normalisasi jendela ke durasi video: durasi di-clamp
 * [min(0,5dtk, durasi video), min(10dtk, durasi video)], tepi
 * di-snap 0,1 detik, jendela digeser masuk bila melewati akhir.
 * Video lebih pendek dari 0,5 detik: seluruh video jadi jendela.
 */
fun normalizeTrimWindow(
    videoDurationMs: Long,
    startMs: Long,
    durationMs: Long,
): TrimWindow {
    if (videoDurationMs <= 0) return TrimWindow(0, 0)
    val maxDur = minOf(TRIM_MAX_MS, videoDurationMs)
    val minDur = minOf(TRIM_MIN_MS, maxDur)
    var duration = snapTrimMs(durationMs).coerceIn(minDur, maxDur)
    // Snap bisa mendorong durasi melewati sisa video di tepi akhir;
    // durasi akhir video yang tidak kelipatan 0,1 tetap dihormati.
    if (duration > videoDurationMs) duration = videoDurationMs
    val maxStart = (videoDurationMs - duration).coerceAtLeast(0)
    val start = snapTrimMs(startMs).coerceIn(0, maxStart)
    return TrimWindow(start, duration)
}

/** Geser badan jendela sebesar [deltaMs] (di-snap, durasi tetap). */
fun moveTrimWindow(
    window: TrimWindow,
    deltaMs: Long,
    videoDurationMs: Long,
): TrimWindow = normalizeTrimWindow(
    videoDurationMs, window.startMs + deltaMs, window.durationMs,
)

/**
 * Tarik ujung kiri ke [newStartMs]: ujung kanan tetap, durasi
 * berubah di antara min dan maks 10 detik. Menarik melewati batas
 * maks berhenti di end-10dtk, bukan menggeser ujung kanan.
 */
fun resizeTrimStart(
    window: TrimWindow,
    newStartMs: Long,
    videoDurationMs: Long,
): TrimWindow {
    if (videoDurationMs <= 0) return window
    val end = window.endMs.coerceAtMost(videoDurationMs)
    val minDur = minOf(TRIM_MIN_MS, end)
    val earliest = maxOf(0L, end - TRIM_MAX_MS)
    val latest = (end - minDur).coerceAtLeast(earliest)
    val start = snapTrimMs(newStartMs).coerceIn(earliest, latest)
    return TrimWindow(start, end - start)
}

/** Tarik ujung kanan ke [newEndMs]: ujung kiri tetap. */
fun resizeTrimEnd(
    window: TrimWindow,
    newEndMs: Long,
    videoDurationMs: Long,
): TrimWindow {
    if (videoDurationMs <= 0) return window
    val start = window.startMs.coerceIn(0, videoDurationMs)
    val minDur = minOf(TRIM_MIN_MS, videoDurationMs - start)
    val earliestEnd = start + minDur
    val latestEnd = minOf(videoDurationMs, start + TRIM_MAX_MS)
    val end = snapTrimMs(newEndMs)
        .coerceIn(earliestEnd, latestEnd.coerceAtLeast(earliestEnd))
    return TrimWindow(start, end - start)
}

/**
 * Jendela potongan berikutnya sesudah [window] tersimpan: mulai
 * persis di akhir jendela lama, durasi sama (di-clamp sisa video).
 * Null bila sisa video sesudah jendela lama kurang dari durasi
 * minimum, artinya tidak ada potongan berikutnya yang layak.
 */
fun nextTrimWindow(window: TrimWindow, videoDurationMs: Long): TrimWindow? {
    val remaining = videoDurationMs - window.endMs
    if (remaining < minOf(TRIM_MIN_MS, videoDurationMs)) return null
    // Durasi dipotong ke sisa video, BUKAN jendela digeser mundur
    // (normalizeTrimWindow menggeser masuk; di sini awal harus
    // persis akhir potongan lama).
    return normalizeTrimWindow(
        videoDurationMs, window.endMs,
        minOf(window.durationMs, remaining),
    )
}

/** Rentang waktu yang terlihat di garis waktu saat zoom. */
data class VisibleRange(val startMs: Long, val endMs: Long) {
    val spanMs: Long get() = (endMs - startMs).coerceAtLeast(1)
}

/**
 * Rentang terlihat selebar [spanMs] (<=0 atau >= durasi video =
 * seluruh video) yang memuat [window] utuh bila muat, digeser
 * seminimal mungkin dari [previous] supaya garis waktu tidak
 * melompat-lompat saat jendela digeser di dalam rentang.
 */
fun visibleRangeFor(
    videoDurationMs: Long,
    window: TrimWindow,
    spanMs: Long,
    previous: VisibleRange? = null,
): VisibleRange {
    if (videoDurationMs <= 0) return VisibleRange(0, 1)
    if (spanMs <= 0 || spanMs >= videoDurationMs) {
        return VisibleRange(0, videoDurationMs)
    }
    var start = previous?.startMs
        ?: (window.startMs + window.durationMs / 2 - spanMs / 2)
    // Jendela harus terlihat: geser rentang hanya bila perlu.
    if (window.startMs < start) start = window.startMs
    if (window.endMs > start + spanMs) start = window.endMs - spanMs
    start = start.coerceIn(0, videoDurationMs - spanMs)
    // Clamp di tepi video bisa mengeluarkan jendela dari rentang
    // hanya bila jendela lebih lebar dari span; pusatkan jendela.
    if (window.durationMs > spanMs) {
        start = (window.startMs + window.durationMs / 2 - spanMs / 2)
            .coerceIn(0, videoDurationMs - spanMs)
    }
    return VisibleRange(start, start + spanMs)
}

/** Posisi x (px) untuk waktu [ms] di lebar [widthPx]. */
fun timelineXForMs(ms: Long, range: VisibleRange, widthPx: Float): Float {
    if (widthPx <= 0f) return 0f
    val fraction = (ms - range.startMs).toDouble() / range.spanMs
    return (fraction * widthPx).toFloat().coerceIn(0f, widthPx)
}

/** Waktu (ms) untuk posisi x (px); kebalikan [timelineXForMs]. */
fun timelineMsForX(xPx: Float, range: VisibleRange, widthPx: Float): Long {
    if (widthPx <= 0f) return range.startMs
    val fraction = (xPx / widthPx).coerceIn(0f, 1f).toDouble()
    return range.startMs + (fraction * range.spanMs).roundToLong()
}

enum class TrimDragMode { START, END, BODY }

/**
 * Bagian jendela yang kena sentuhan di [xPx]: ujung kiri/kanan
 * dalam [handlePx] dari tepi (ujung menang atas badan, dan ujung
 * terdekat menang bila jendela sempit), selain itu badan. Sentuhan
 * di luar jendela juga BODY: jendela melompat mengikuti sentuhan,
 * cara tercepat pindah jauh di video menit panjang.
 */
fun trimDragModeAt(
    xPx: Float,
    window: TrimWindow,
    range: VisibleRange,
    widthPx: Float,
    handlePx: Float,
): TrimDragMode {
    val startX = timelineXForMs(window.startMs, range, widthPx)
    val endX = timelineXForMs(window.endMs, range, widthPx)
    val distStart = kotlin.math.abs(xPx - startX)
    val distEnd = kotlin.math.abs(xPx - endX)
    return when {
        distStart <= handlePx && distStart <= distEnd -> TrimDragMode.START
        distEnd <= handlePx -> TrimDragMode.END
        else -> TrimDragMode.BODY
    }
}

/**
 * Terapkan seretan: [anchorMs] waktu sentuhan awal, [currentMs]
 * waktu sentuhan sekarang, [origin] jendela saat sentuhan mulai.
 * BODY menggeser sebesar selisih sentuhan (bukan melompat ke jari)
 * kecuali sentuhan awal di luar jendela: jendela dipusatkan ke
 * sentuhan awal dulu, baru mengikuti selisihnya.
 */
fun applyTrimDrag(
    mode: TrimDragMode,
    origin: TrimWindow,
    anchorMs: Long,
    currentMs: Long,
    videoDurationMs: Long,
): TrimWindow = when (mode) {
    TrimDragMode.START ->
        resizeTrimStart(origin, origin.startMs + (currentMs - anchorMs), videoDurationMs)
    TrimDragMode.END ->
        resizeTrimEnd(origin, origin.endMs + (currentMs - anchorMs), videoDurationMs)
    TrimDragMode.BODY -> {
        val base = if (anchorMs in origin.startMs until origin.endMs) {
            origin
        } else {
            normalizeTrimWindow(
                videoDurationMs,
                anchorMs - origin.durationMs / 2,
                origin.durationMs,
            )
        }
        moveTrimWindow(base, currentMs - anchorMs, videoDurationMs)
    }
}
