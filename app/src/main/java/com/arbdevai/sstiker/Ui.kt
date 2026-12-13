package com.arbdevai.sstiker

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import kotlin.math.roundToInt

/**
 * Komponen bersama redesign B (Bagian 1, dipakai juga Bagian 2).
 * Hijau hanya aksi utama + state terpilih; sisanya netral.
 */

/** Aksi utama: hijau penuh, teks gelap, pill, ikon+label di tengah sebagai grup. */
@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = Tok.ButtonHeight,
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(height),
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Tok.Accent,
            contentColor = Tok.OnAccent,
            disabledContainerColor = Tok.Surface2,
            disabledContentColor = Tok.Muted,
        ),
        contentPadding = PaddingValues(horizontal = Tok.Space24),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = Tok.Space4, pressedElevation = Tok.Space4,
        ),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(Tok.Icon))
            Spacer(Modifier.width(Tok.Space8))
        }
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Aksi biasa: surface, teks putih, border tipis, pill. */
@Composable
fun NeutralButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    height: Dp = Tok.ButtonHeight,
    contentColor: Color = Tok.Text,
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(height)
            .border(Tok.BorderWidth, Tok.Border, CircleShape),
        enabled = enabled,
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Tok.Surface,
            contentColor = contentColor,
            disabledContainerColor = Tok.Surface,
            disabledContentColor = Tok.Muted,
        ),
        contentPadding = PaddingValues(horizontal = Tok.Space16),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = Tok.Space4, pressedElevation = Tok.Space4,
        ),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(Tok.Icon))
            Spacer(Modifier.width(Tok.Space8))
        }
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Tombol ikon bulat netral untuk header/menu. */
@Composable
fun AppIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Tok.Muted,
    containerColor: Color = Tok.Surface,
) {
    Box(
        modifier.size(Tok.IconBtn).clip(CircleShape)
            .background(containerColor)
            .border(Tok.BorderWidth, Tok.Border, CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(Tok.Icon),
        )
    }
}

/** Judul seksi kecil: muted, huruf besar. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = Tok.Muted,
        modifier = modifier,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Badge teks kecil netral, mis. ANIMASI/STATIS. Bukan hijau. */
@Composable
fun SmallBadge(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier.clip(CircleShape).background(Tok.Surface2)
            .padding(horizontal = Tok.Space8, vertical = Tok.Space4),
    ) {
        Text(
            text.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = Tok.Muted,
            maxLines = 1,
        )
    }
}

/** Status teks biasa: hijau kecil bila positif, muted bila belum. Tanpa badge/dot. */
@Composable
fun StatusText(text: String, positive: Boolean, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (positive) Tok.Accent else Tok.Muted,
        modifier = modifier,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** Baris menu dialog: ikon muted + label putih, target sentuh penuh. */
@Composable
fun MenuRow(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    contentColor: Color = Tok.Text,
) {
    Row(
        modifier.fillMaxWidth().height(Tok.ButtonHeightS)
            .clip(RoundedCornerShape(Tok.RadiusS))
            .then(if (enabled) Modifier.clickable { onClick() } else Modifier)
            .padding(horizontal = Tok.Space12)
            .alpha(if (enabled) 1f else 0.4f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tok.Space12),
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (contentColor == Tok.Danger) Tok.Danger else Tok.Muted,
            modifier = Modifier.size(Tok.Icon),
        )
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Pilihan tersegmentasi: terpilih hijau penuh, sisanya netral. */
@Composable
fun SegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().clip(CircleShape)
            .background(Tok.Surface)
            .border(Tok.BorderWidth, Tok.Border, CircleShape)
            .padding(Tok.Space4),
        horizontalArrangement = Arrangement.spacedBy(Tok.Space4),
    ) {
        options.forEachIndexed { index, option ->
            val selected = index == selectedIndex
            Box(
                Modifier.weight(1f).height(Tok.ChipHeight).clip(CircleShape)
                    .background(if (selected) Tok.Accent else Color.Transparent)
                    .clickable { onSelect(index) }
                    .padding(horizontal = Tok.Space8),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    option,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (selected) Tok.OnAccent else Tok.Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Slider compact buatan sendiri: track tipis, thumb bulat normal,
 * label + nilai sejajar di atas. Digambar sendiri (bukan Slider Material3)
 * supaya thumb tidak jadi pill raksasa; tap + geser horizontal + semantik
 * progress untuk aksesibilitas. Tanpa coroutine di pointerInput.
 */
@Composable
fun CompactSlider(
    label: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    steps: Int = 0,
) {
    val density = LocalDensity.current
    val thumbPx = with(density) { Tok.SliderThumb.toPx() }
    var widthPx by remember { mutableFloatStateOf(0f) }
    val span = valueRange.endInclusive - valueRange.start
    val fraction = if (span > 0f) {
        ((value - valueRange.start) / span).coerceIn(0f, 1f)
    } else {
        0f
    }

    fun updateFromX(x: Float) {
        if (!enabled || widthPx <= thumbPx || span <= 0f) return
        val f = ((x - thumbPx / 2f) / (widthPx - thumbPx)).coerceIn(0f, 1f)
        var next = valueRange.start + f * span
        if (steps > 0) {
            val stepSize = span / (steps + 1)
            next = valueRange.start +
                ((next - valueRange.start) / stepSize).roundToInt() * stepSize
        }
        onValueChange(next.coerceIn(valueRange.start, valueRange.endInclusive))
    }

    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = MaterialTheme.typography.bodySmall,
                color = Tok.Muted,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                valueText,
                style = MaterialTheme.typography.titleSmall,
                color = Tok.Text,
                maxLines = 1,
            )
        }
        Box(
            Modifier.fillMaxWidth().height(Tok.SliderHeight)
                .onSizeChanged { widthPx = it.width.toFloat() }
                .semantics {
                    contentDescription = label
                    progressBarRangeInfo = ProgressBarRangeInfo(value, valueRange, steps)
                    setProgress { target ->
                        if (enabled) {
                            onValueChange(
                                target.coerceIn(valueRange.start, valueRange.endInclusive),
                            )
                            true
                        } else {
                            false
                        }
                    }
                }
                .then(
                    if (enabled) {
                        Modifier
                            .pointerInput(valueRange, steps) {
                                detectTapGestures { offset -> updateFromX(offset.x) }
                            }
                            .pointerInput(valueRange, steps) {
                                detectHorizontalDragGestures(
                                    onDragStart = { offset -> updateFromX(offset.x) },
                                    onHorizontalDrag = { change, _ ->
                                        updateFromX(change.position.x)
                                        change.consume()
                                    },
                                )
                            }
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(
                Modifier.fillMaxWidth()
                    .padding(horizontal = Tok.SliderThumb / 2)
                    .height(Tok.SliderTrack)
                    .clip(CircleShape)
                    .background(Tok.Surface2),
            ) {
                Box(
                    Modifier.fillMaxWidth(fraction).fillMaxHeight()
                        .clip(CircleShape)
                        .background(if (enabled) Tok.Accent else Tok.Muted),
                )
            }
            val thumbOffset = with(density) {
                ((widthPx - thumbPx).coerceAtLeast(0f) * fraction).toDp()
            }
            Box(
                Modifier.offset(x = thumbOffset).size(Tok.SliderThumb)
                    .clip(CircleShape)
                    .background(if (enabled) Tok.Accent else Tok.Muted)
                    .border(Tok.BorderWidth, Tok.Bg, CircleShape),
            )
        }
    }
}
