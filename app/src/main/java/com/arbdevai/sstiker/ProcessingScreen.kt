package com.arbdevai.sstiker

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.style.TextAlign
import kotlin.math.roundToInt

/**
 * Layar proses penuh desain FINAL terkunci user v1.3.6: Gelap Premium,
 * cincin progres KOTAK membulat besar di tengah, garis hijau WA berjalan
 * mengelilingi kotak MULAI DARI POJOK KIRI ATAS searah jarum jam dan
 * ujungnya bertemu menyatu di pojok kiri atas saat 100%, tanpa titik
 * penanda di ujung garis. Persentase besar di dalam kotak, di
 * bawahnya teks tahap nyata + strip frame menyala bergantian.
 * Tanpa maskot, tanpa equalizer (pilihan itu salah pencet, dibuang).
 *
 * Persen selalu NYATA dari callback proses (frame selesai/total,
 * percobaan encode x/total dipetakan ke rentang tahapnya, byte
 * tersalin/total); tidak ada persen karangan. [fraction] null hanya
 * untuk tahap singkat tanpa angka pasti (mis. perkecil statis), ring
 * tampil kosong dan tengahnya "…" sampai tahap berangka mulai.
 *
 * Ringan di Helio G35: animasi strip frame dibaca di fase draw Canvas,
 * cincin hanya digambar ulang saat fraksi berubah; layar berhenti
 * total saat composable keluar (selesai/gagal/batal).
 */

/** Fraksi tahap [start]..[end] dari pekerjaan selesai [done]/[total]. Murni. */
fun stageFraction(start: Float, end: Float, done: Int, total: Int): Float {
    if (total <= 0) return start.coerceIn(0f, 1f)
    val frac = done.toFloat() / total.toFloat()
    return (start + (end - start) * frac).coerceIn(0f, 1f)
}

/** Render frame sebelum encode menempati 0..20% layar simpan animasi. */
fun renderSaveFraction(done: Int, total: Int): Float =
    stageFraction(0f, 0.2f, done, total)

/**
 * Percobaan encode [attempt] dari [total] menempati 20..100%: callback
 * encodeAnimated menyala di AWAL percobaan, jadi yang sudah pasti
 * selesai adalah attempt-1 percobaan sebelumnya.
 */
fun encodeSaveFraction(attempt: Int, total: Int): Float =
    stageFraction(0.2f, 1f, (attempt - 1).coerceAtLeast(0), total)

/** Teks persen besar di dalam cincin kotak. Murni. */
fun percentText(fraction: Float): String =
    "${(fraction.coerceIn(0f, 1f) * 100).roundToInt()}%"

@Composable
fun ProcessingOverlay(
    stage: String,
    detail: String,
    fraction: Float?,
    onCancel: (() -> Unit)? = null,
) {
    Box(
        Modifier.fillMaxSize().background(Tok.Bg)
            .padding(horizontal = Tok.Margin, vertical = Tok.Space24),
    ) {
        Column(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            SquareProgressRing(fraction)
            Text(
                stage,
                style = MaterialTheme.typography.titleMedium,
                color = Tok.Text,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Tok.Space16),
            )
            if (detail.isNotBlank()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = Tok.Muted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = Tok.Space4),
                )
            }
            FrameStrip()
            if (onCancel != null) {
                NeutralButton(
                    text = "Batalkan",
                    contentColor = Tok.Danger,
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth()
                        .padding(top = Tok.Space24),
                )
            }
        }
    }
}

/**
 * Cincin progres kotak membulat: track redup penuh, path progres hijau
 * WA mengikuti keliling kotak dari POJOK KIRI ATAS searah jarum jam,
 * dipotong PathMeasure sesuai fraksi, ujung membulat bertemu menyatu
 * di pojok kiri atas saat 100%, tanpa titik penanda di ujung garis. Persentase besar di tengah kotak.
 */
@Composable
private fun SquareProgressRing(fraction: Float?) {
    val animated by animateFloatAsState(
        targetValue = (fraction ?: 0f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 250),
        label = "cincinKotak",
    )
    Box(
        Modifier.size(Tok.ProcessingRing),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = Tok.RingStroke.toPx()
            val inset = stroke / 2f
            val rect = Rect(
                inset, inset,
                size.width - inset, size.height - inset,
            )
            val radius = size.minDimension * 0.18f
            // Track kotak membulat redup.
            val track = Path().apply {
                addRoundRect(RoundRect(rect, CornerRadius(radius, radius)))
            }
            drawPath(
                track, Tok.Surface2,
                style = Stroke(width = stroke, cap = StrokeCap.Round),
            )
            val frac = animated.coerceIn(0f, 1f)
            if (frac > 0f) {
                // Path keliling mulai tepat di pojok kiri atas (titik
                // tengah busur sudutnya, -135 derajat), searah jarum jam,
                // berakhir kembali di titik yang sama (ujung menyatu
                // di pojok kiri atas saat 100%).
                val cornerRect = Rect(
                    rect.left, rect.top,
                    rect.left + 2 * radius, rect.top + 2 * radius,
                )
                val startX = cornerRect.center.x - radius * 0.7071f
                val startY = cornerRect.center.y - radius * 0.7071f
                val path = Path().apply {
                    moveTo(startX, startY)
                    arcTo(cornerRect, -135f, 45f, false)
                    lineTo(rect.right - radius, rect.top)
                    arcTo(
                        Rect(
                            rect.right - 2 * radius, rect.top,
                            rect.right, rect.top + 2 * radius,
                        ),
                        -90f, 90f, false,
                    )
                    lineTo(rect.right, rect.bottom - radius)
                    arcTo(
                        Rect(
                            rect.right - 2 * radius, rect.bottom - 2 * radius,
                            rect.right, rect.bottom,
                        ),
                        0f, 90f, false,
                    )
                    lineTo(rect.left + radius, rect.bottom)
                    arcTo(
                        Rect(
                            rect.left, rect.bottom - 2 * radius,
                            rect.left + 2 * radius, rect.bottom,
                        ),
                        90f, 90f, false,
                    )
                    lineTo(rect.left, rect.top + radius)
                    arcTo(cornerRect, 180f, 45f, false)
                }
                val measure = PathMeasure()
                measure.setPath(path, false)
                val segment = Path()
                measure.getSegment(0f, measure.length * frac, segment, true)
                drawPath(
                    segment, Tok.Accent,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
            }
        }
        Text(
            if (fraction == null) "…" else percentText(animated),
            style = MaterialTheme.typography.displayMedium,
            color = Tok.Text,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Strip frame: deretan kotak kecil seperti lubang film, highlight hijau
 * berjalan bergantian (jejak sebelumnya hijau gelap). Fase dibaca di
 * fase draw Canvas saja, tanpa recomposition per frame.
 */
@Composable
private fun FrameStrip() {
    val transition = rememberInfiniteTransition(label = "stripFrame")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = FRAME_STRIP_COUNT.toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "highlight",
    )
    Canvas(
        Modifier.padding(top = Tok.Space16)
            .width(Tok.ProcessingRing).height(Tok.FrameStripHeight),
    ) {
        val gap = size.width * 0.03f
        val boxWidth = (size.width - gap * (FRAME_STRIP_COUNT - 1)) /
            FRAME_STRIP_COUNT
        val active = phase.toInt() % FRAME_STRIP_COUNT
        for (i in 0 until FRAME_STRIP_COUNT) {
            val color = when (i) {
                active -> Tok.Accent
                (active - 1 + FRAME_STRIP_COUNT) % FRAME_STRIP_COUNT ->
                    Tok.AccentDark
                else -> Tok.Surface2
            }
            drawRoundRect(
                color,
                topLeft = Offset(i * (boxWidth + gap), 0f),
                size = Size(boxWidth, size.height),
                cornerRadius = CornerRadius(boxWidth * 0.3f, boxWidth * 0.3f),
            )
        }
    }
}

private const val FRAME_STRIP_COUNT = 12
