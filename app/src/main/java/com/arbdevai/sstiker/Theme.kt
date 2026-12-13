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

// Token desain Sstiker: netral murni R=G=B, aksen hijau WhatsApp solid.
object Tok {
    val Bg = Color(0xFF121212)
    val Surface = Color(0xFF1E1E1E)
    val Surface2 = Color(0xFF242424)
    val Outline = Color(0xFF333333)
    val Text = Color(0xFFF2F2F2)
    val Muted = Color(0xFFAAAAAA)
    val Accent = Color(0xFF25D366)
    val AccentDark = Color(0xFF128C4B)
    val OnAccent = Color(0xFF0B1F12)
    val Danger = Color(0xFFE5534B)

    val Margin = 16.dp
    val Gap = 12.dp
    val GapS = 8.dp
    val Radius = 16.dp
    val RadiusS = 10.dp
    val IconBtn = 40.dp
    val ToolBtn = 56.dp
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
    outline = Tok.Outline,
    error = Tok.Danger,
)

private val Type = Typography(
    headlineSmall = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    bodyMedium = TextStyle(fontSize = 14.sp),
    bodySmall = TextStyle(fontSize = 12.sp),
    labelMedium = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp),
)

@Composable
fun SstikerTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, typography = Type, content = content)
}
