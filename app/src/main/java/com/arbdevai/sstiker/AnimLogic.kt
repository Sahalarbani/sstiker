package com.arbdevai.sstiker

import kotlin.math.roundToInt

/** Satu frame terpilih untuk encode: indeks frame sumber + durasi tampil ms. */
data class FramePlan(val index: Int, val durationMs: Int)

/**
 * Rencana frame dari trim + kecepatan. Murni, di-unit-test.
 *
 * - Hanya frame yang tumpang tindih rentang [trimStartMs, trimEndMs).
 * - Durasi tiap frame dibagi [speed] (0.5..2), minimum 8ms (aturan WA).
 * - Total dipotong ke maks 10 detik: frame sesudah batas dibuang, frame
 *   terakhir yang melewati batas dipendekkan (tetap >= 8ms atau dibuang).
 * - Hasil selalu minimal 2 frame (stiker animasi WA): satu frame hasil trim
 *   diduplikat jadi dua frame identik.
 */
fun planFrames(
    durationsMs: List<Int>,
    trimStartMs: Int,
    trimEndMs: Int,
    speed: Float,
): List<FramePlan> {
    if (durationsMs.isEmpty()) return emptyList()
    val total = durationsMs.sum()
    val start = trimStartMs.coerceIn(0, total)
    val end = trimEndMs.coerceIn(start, total)
    val safeSpeed = speed.coerceIn(0.25f, 4f)
    val out = mutableListOf<FramePlan>()
    var cursor = 0
    var plannedTotal = 0
    for ((i, raw) in durationsMs.withIndex()) {
        val frameStart = cursor
        val frameEnd = cursor + raw
        cursor = frameEnd
        if (frameEnd <= start || frameStart >= end) continue
        val overlap = minOf(frameEnd, end) - maxOf(frameStart, start)
        if (overlap <= 0) continue
        var dur = (overlap / safeSpeed).roundToInt()
            .coerceAtLeast(WaSpec.ANIM_MIN_FRAME_MS)
        if (plannedTotal + dur > WaSpec.ANIM_MAX_MS) {
            dur = WaSpec.ANIM_MAX_MS - plannedTotal
            if (dur < WaSpec.ANIM_MIN_FRAME_MS) break
            out.add(FramePlan(i, dur))
            plannedTotal += dur
            break
        }
        out.add(FramePlan(i, dur))
        plannedTotal += dur
    }
    if (out.isEmpty()) {
        // Trim kosong/tidak valid: pakai frame pertama sebagai animasi 2 frame.
        val dur = durationsMs.first().coerceIn(WaSpec.ANIM_MIN_FRAME_MS, 1000)
        return listOf(FramePlan(0, dur), FramePlan(0, dur))
    }
    if (out.size == 1) {
        val only = out[0]
        val half = (only.durationMs / 2).coerceAtLeast(WaSpec.ANIM_MIN_FRAME_MS)
        return listOf(FramePlan(only.index, half), FramePlan(only.index, half))
    }
    return out
}

/**
 * Lewati frame dengan stride: frame terpilih menyerap durasi frame yang
 * dilewati sesudahnya, total durasi tetap sama. Untuk encode <=499.000 byte.
 */
fun applyStride(plan: List<FramePlan>, stride: Int): List<FramePlan> {
    if (stride <= 1 || plan.size <= 2) return plan
    val out = mutableListOf<FramePlan>()
    var i = 0
    while (i < plan.size) {
        var dur = 0
        var j = i
        while (j < minOf(i + stride, plan.size)) {
            dur += plan[j].durationMs
            j++
        }
        out.add(FramePlan(plan[i].index, dur))
        i += stride
    }
    if (out.size == 1) {
        val half = (out[0].durationMs / 2).coerceAtLeast(WaSpec.ANIM_MIN_FRAME_MS)
        return listOf(FramePlan(out[0].index, half), FramePlan(out[0].index, half))
    }
    return out
}

data class EncodeAttempt(val quality: Int, val stride: Int)

/**
 * Urutan percobaan encode animated WebP sampai <=499.000 byte: turunkan kualitas
 * dulu (frame utuh), lalu lewati frame. Murni, di-unit-test.
 */
fun encodeAttempts(frameCount: Int): List<EncodeAttempt> {
    val out = mutableListOf<EncodeAttempt>()
    for (q in listOf(80, 65, 50, 38, 28, 20, 14, 8, 4)) {
        out.add(EncodeAttempt(q, 1))
    }
    if (frameCount > 12) {
        for (q in listOf(55, 40, 26, 15)) out.add(EncodeAttempt(q, 2))
    }
    if (frameCount > 30) {
        for (q in listOf(45, 30, 18)) out.add(EncodeAttempt(q, 3))
    }
    if (frameCount > 60) {
        for (q in listOf(40, 24)) out.add(EncodeAttempt(q, 4))
    }
    return out
}

/**
 * Stride sampling saat decode supaya jumlah frame tersimpan <= [maxFrames]
 * (memori Helio G35). Durasi frame terpilih = gabungan yang dilewati.
 */
fun decodeStride(frameCount: Int, maxFrames: Int = 100): Int {
    if (frameCount <= maxFrames || maxFrames <= 0) return 1
    var stride = 1
    while ((frameCount + stride - 1) / stride > maxFrames) stride++
    return stride
}

/** Gabungkan durasi mengikuti stride sampling decode. */
fun sampledDurations(durationsMs: List<Int>, stride: Int): List<Int> {
    if (stride <= 1) return durationsMs
    val out = mutableListOf<Int>()
    var i = 0
    while (i < durationsMs.size) {
        var sum = 0
        var j = i
        while (j < minOf(i + stride, durationsMs.size)) {
            sum += durationsMs[j]
            j++
        }
        out.add(sum)
        i += stride
    }
    return out
}
