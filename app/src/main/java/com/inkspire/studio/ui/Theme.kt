package com.inkspire.studio.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * The chrome stays free of colour so it never shifts how the artwork reads. The one accent is the
 * vermilion of a seal pressed next to a signature, used only for what is active.
 */
class InkColors(
    val dark: Boolean, val shell: Color, val panel: Color, val raised: Color, val field: Color, val line: Color,
    val text: Color, val dim: Color, val faint: Color, val accent: Color, val onAccent: Color, val accentSoft: Color, val warn: Color
)

private val Dark = InkColors(true, Color(0xFF1C1C1E), Color(0xFF29292B), Color(0xFF363639), Color(0xFF202022), Color(0xFF3B3B3E),
    Color(0xFFE9E9EA), Color(0xFFA9A9AD), Color(0xFF737378), Color(0xFFE8573A), Color.White, Color(0xFF4A2C26), Color(0xFFE5A93B))
private val Grey = InkColors(true, Color(0xFF3F3F42), Color(0xFF535356), Color(0xFF636367), Color(0xFF48484B), Color(0xFF6C6C70),
    Color(0xFFF6F6F6), Color(0xFFCACACD), Color(0xFF9B9BA0), Color(0xFFF26A4B), Color.White, Color(0xFF7A493D), Color(0xFFF2BC55))
private val Light = InkColors(false, Color(0xFFD2D2D5), Color(0xFFEDEDEF), Color(0xFFFFFFFF), Color(0xFFF9F9FA), Color(0xFFCDCDD1),
    Color(0xFF1D1D20), Color(0xFF55555B), Color(0xFF85858C), Color(0xFFCE4327), Color.White, Color(0xFFF8D9D1), Color(0xFF9A6A08))

private val Local = staticCompositionLocalOf { Dark }

object Ink {
    val c: InkColors @Composable @ReadOnlyComposable get() = Local.current
    val body = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val small = TextStyle(fontSize = 11.5.sp, lineHeight = 15.sp)
    val number = TextStyle(fontSize = 12.sp, lineHeight = 15.sp, fontFeatureSettings = "tnum")
    val strong = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    val title = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
    val display = TextStyle(fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp)
}

@Composable
fun InkTheme(theme: Int, content: @Composable () -> Unit) {
    val c = when (theme) { 0 -> Dark; 1 -> Grey; else -> Light }
    val scheme = if (c.dark) darkColorScheme(primary = c.accent, onPrimary = c.onAccent, surface = c.panel, onSurface = c.text, background = c.shell, onBackground = c.text, outline = c.line, surfaceVariant = c.raised, onSurfaceVariant = c.dim)
    else lightColorScheme(primary = c.accent, onPrimary = c.onAccent, surface = c.panel, onSurface = c.text, background = c.shell, onBackground = c.text, outline = c.line, surfaceVariant = c.raised, onSurfaceVariant = c.dim)
    CompositionLocalProvider(Local provides c) { MaterialTheme(colorScheme = scheme, content = content) }
}
