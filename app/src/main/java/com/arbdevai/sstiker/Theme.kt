package com.arbdevai.sstiker

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Token desain Sstiker varian B (Gelap Premium, redesign v1.2.0 Bagian 1).
 *
 * Netral murni R=G=B. Hijau [Accent] HANYA untuk aksi utama dan state
 * terpilih; teks/ikon biasa memakai [Text] atau [Muted].
 * Semua ukuran teks hanya di Typography di file ini; semua ukuran layout
 * memakai token di sini, bukan literal dp/sp di layar.
 */
object Tok {
    val Bg = Color(0xFF0F0F0F)
    val Surface = Color(0xFF1A1A1A)
    val Surface2 = Color(0xFF222222)
    val Border = Color(0xFF2A2A2A)

    /** Alias lama untuk [Border]; kode Bagian 2 memakai nama ini. */
    val Outline = Border
    val Text = Color(0xFFF5F5F5)
    val Muted = Color(0xFF9E9E9E)
    val Accent = Color(0xFF25D366)
    val AccentDark = Color(0xFF128C4B)
    val OnAccent = Color(0xFF0B1F12)
    val Danger = Color(0xFFE5534B)

    // Skala spasi 4/8/12/16/24/32.
    val Space4 = 4.dp
    val Space8 = 8.dp
    val Space12 = 12.dp
    val Space16 = 16.dp
    val Space24 = 24.dp
    val Space32 = 32.dp

    /** Margin layar dan gap standar. */
    val Margin = Space16
    val Gap = Space12
    val GapS = Space8

    /**
     * Radius kartu 20 (premium, satu lapis), permukaan kecil 16,
     * thumbnail 14 agar sudut tidak terlalu bulat di ukuran kecil.
     * Tombol selalu pill (CircleShape), bukan radius ini.
     */
    val Radius = 20.dp
    val RadiusS = 16.dp
    val ThumbRadius = 14.dp

    val BorderWidth = 1.dp
    val IconBtn = 40.dp
    val ToolBtn = 48.dp
    val ButtonHeight = 48.dp
    val ButtonHeightS = 40.dp
    val ChipHeight = 32.dp
    val Icon = 20.dp
    val IconS = 16.dp
    val IconXL = 64.dp
    val TraySize = 56.dp
    val TraySizeS = 48.dp

    /** Layar proses: cincin kotak besar + strip frame. */
    val ProcessingRing = 200.dp
    val RingStroke = 10.dp
    val FrameStripHeight = 18.dp

    /** Slider compact: thumb bulat 18, track tipis 4, tinggi baris 32. */
    val SliderThumb = 18.dp
    val SliderTrack = 4.dp
    val SliderHeight = 32.dp
}

private val Scheme = darkColorScheme(
    primary = Tok.Accent,
    onPrimary = Tok.OnAccent,
    background = Tok.Bg,
    onBackground = Tok.Text,
    surface = Tok.Surface,
    onSurface = Tok.Text,
    surfaceVariant = Tok.Surface2,
    onSurfaceVariant = Tok.Muted,
    outline = Tok.Border,
    outlineVariant = Tok.Border,
    error = Tok.Danger,
)

// Maksimal 6 level teks UI: 20 judul, 16 nama, 14 kuat, 14 isi, 12 meta,
// 11 kecil. displayMedium 40 khusus persentase besar layar proses.
private val Type = Typography(
    displayMedium = TextStyle(fontSize = 40.sp, fontWeight = FontWeight.Bold),
    headlineSmall = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun SstikerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = Type, content = content)
}
