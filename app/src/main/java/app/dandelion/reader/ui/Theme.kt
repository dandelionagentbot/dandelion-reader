package app.dandelion.reader.ui

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object Ink {
    val Background = Color(0xFF0D1011)
    val Surface = Color(0xFF181D1F)
    val Raised = Color(0xFF232B2D)
    val Line = Color(0xFF30383A)
    val Text = Color(0xFFEEEFE9)
    val Muted = Color(0xFF9AA5A5)
    val Accent = Color(0xFFC8D9C1)
    val Warm = Color(0xFFD7C79E)
    val Error = Color(0xFFE3AAA0)
}

private val typography = Typography(
    displaySmall = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal, fontSize = 36.sp, lineHeight = 42.sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal, fontSize = 34.sp, lineHeight = 40.sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.Serif, fontSize = 28.sp, lineHeight = 34.sp),
    titleLarge = TextStyle(fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun DandelionTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides Ink.Text,
        LocalTextSelectionColors provides TextSelectionColors(Ink.Accent, Ink.Accent.copy(alpha = .28f))) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = Ink.Accent, onPrimary = Ink.Background, primaryContainer = Ink.Raised, onPrimaryContainer = Ink.Accent,
                secondary = Ink.Warm, onSecondary = Ink.Background, secondaryContainer = Ink.Raised, onSecondaryContainer = Ink.Warm,
                tertiary = Ink.Accent, onTertiary = Ink.Background, tertiaryContainer = Ink.Raised, onTertiaryContainer = Ink.Accent,
                surface = Ink.Surface, onSurface = Ink.Text,
                surfaceVariant = Ink.Raised, onSurfaceVariant = Ink.Muted, background = Ink.Background, onBackground = Ink.Text,
                outline = Ink.Line, outlineVariant = Ink.Line, error = Ink.Error, onError = Ink.Background,
                errorContainer = Color(0xFF382724), onErrorContainer = Ink.Error,
                inverseSurface = Ink.Raised, inverseOnSurface = Ink.Text, inversePrimary = Ink.Accent,
                surfaceContainer = Ink.Surface, surfaceContainerLowest = Ink.Background, surfaceContainerLow = Ink.Surface,
                surfaceContainerHigh = Ink.Raised, surfaceContainerHighest = Ink.Raised, surfaceBright = Ink.Raised, surfaceDim = Ink.Background,
            ), typography = typography, content = content,
        )
    }
}
