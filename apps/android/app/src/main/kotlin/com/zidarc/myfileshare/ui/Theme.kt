// The look from DESIGN.md. The laptop's twin is apps/desktop/src/index.css and ui.tsx.
package com.zidarc.myfileshare.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class Palette(val bg: Color, val surface: Color, val ink: Color, val muted: Color, val line: Color, val good: Color, val bad: Color) {
    val amber = Color(0xFFFFB224)
    val onAmber = Color(0xFF1C1F3A)
}

private val Light = Palette(Color(0xFFF4F5FB), Color.White, Color(0xFF1C1F3A), Color(0xFF595E7E), Color(0xFFD9DCEA), Color(0xFF1B7148), Color(0xFFB3261E))
private val Dark = Palette(Color(0xFF14162B), Color(0xFF1F2242), Color(0xFFECEEFA), Color(0xFFA9AECD), Color(0xFF3A3E66), Color(0xFF74D6A4), Color(0xFFFFB4AB))
private val LocalPalette = staticCompositionLocalOf { Light }

/** Short on purpose: it is on every line of the screens. */
val look @Composable get() = LocalPalette.current

object Type {
    val title = TextStyle(fontSize = 22.sp, lineHeight = 29.sp, fontWeight = FontWeight.SemiBold)
    val body = TextStyle(fontSize = 16.sp, lineHeight = 23.sp)
    val label = TextStyle(fontSize = 14.sp, lineHeight = 19.sp)
    val strong = TextStyle(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
}

val Control = RoundedCornerShape(8.dp)
val Panel = RoundedCornerShape(12.dp)

@Composable fun Theme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val p = if (dark) Dark else Light
    // For the few parts that come from Material: dialogs, switches, progress bars, text selection.
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.amber, onPrimary = p.onAmber, background = p.bg, onBackground = p.ink, surface = p.surface, onSurface = p.ink, onSurfaceVariant = p.muted,
        surfaceContainerHigh = p.surface, surfaceContainerHighest = p.line, outline = p.muted, outlineVariant = p.line, secondaryContainer = p.line, error = p.bad,
    )
    MaterialTheme(colorScheme = scheme) { androidx.compose.runtime.CompositionLocalProvider(LocalPalette provides p, content = content) }
}

private fun icon(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes(path), fill = null, stroke = SolidColor(Color.Black), strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round).build()

object Icons {
    val laptop = icon("laptop", "M4.5 5.5a1 1 0 0 1 1-1h13a1 1 0 0 1 1 1v10h-15zM2.5 18.5h19")
    val phone = icon("phone", "M7 3.5a1 1 0 0 1 1-1h8a1 1 0 0 1 1 1v17a1 1 0 0 1-1 1H8a1 1 0 0 1-1-1zM11 18.5h2")
    val file = icon("file", "M6 3.5h8l4 4v13H6zM14 3.5v4h4")
    val files = icon("files", "M8 6.5h7l3 3v11H8zM5 17.5v-14h8")
    val picture = icon("picture", "M3.5 5.5h17v13h-17zM4 16l4.5-4.5 4 4 2.5-2.5 5 5M15.5 9.5h.01")
    val text = icon("text", "M5 6.5h14M5 11.5h14M5 16.5h8")
    val link = icon("link", "M10 14l4-4M8.5 11.5 6.3 13.7a2.8 2.8 0 0 0 4 4l2.2-2.2M15.5 12.5l2.2-2.2a2.8 2.8 0 0 0-4-4l-2.2 2.2")
    val settings = icon("settings", "M4 7.5h9M17 7.5h3M4 16.5h3M11 16.5h9M13 5.5v4h4v-4zM7 14.5v4h4v-4z")
    val back = icon("back", "M14.5 5.5 8 12l6.5 6.5")
    val tick = icon("tick", "M5 12.5l4.5 4.5L19 7.5")
}
