package app.dandelion.reader.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.dandelion.reader.data.AppTheme
import app.dandelion.reader.data.MangaBackground
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage
import org.jetbrains.skia.Data
import org.jetbrains.skia.svg.SVGDOM

@Immutable
data class AppPalette(
    val background: Color,
    val surface: Color,
    val raised: Color,
    val line: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val warm: Color,
    val error: Color,
    val errorContainer: Color,
    val onAccent: Color,
    val onError: Color,
    val isLight: Boolean,
)

private val GreenPalette = AppPalette(
    background = Color(0xFF0D1011),
    surface = Color(0xFF181D1F),
    raised = Color(0xFF232B2D),
    line = Color(0xFF30383A),
    text = Color(0xFFEEEFE9),
    muted = Color(0xFF9AA5A5),
    accent = Color(0xFFC8D9C1),
    warm = Color(0xFFD7C79E),
    error = Color(0xFFE3AAA0),
    errorContainer = Color(0xFF382724),
    onAccent = Color(0xFF0D1011),
    onError = Color(0xFF0D1011),
    isLight = false,
)

private val PurplePalette = AppPalette(
    background = Color(0xFF100D17),
    surface = Color(0xFF1A1525),
    raised = Color(0xFF262036),
    line = Color(0xFF382F4D),
    text = Color(0xFFF2EFF8),
    muted = Color(0xFFA79DBB),
    accent = Color(0xFFCBB6F2),
    warm = Color(0xFFE3C8A0),
    error = Color(0xFFEB9EA8),
    errorContainer = Color(0xFF3B222A),
    onAccent = Color(0xFF100D17),
    onError = Color(0xFF100D17),
    isLight = false,
)

private val OledBlackPalette = AppPalette(
    background = Color(0xFF000000),
    surface = Color(0xFF0C0D0E),
    raised = Color(0xFF17191C),
    line = Color(0xFF272B2F),
    text = Color(0xFFF3F4F2),
    muted = Color(0xFF90979C),
    accent = Color(0xFFDCE4E8),
    warm = Color(0xFFE0CB9C),
    error = Color(0xFFEB9F95),
    errorContainer = Color(0xFF331D1B),
    onAccent = Color(0xFF000000),
    onError = Color(0xFF000000),
    isLight = false,
)

private val DarkPalette = AppPalette(
    background = Color(0xFF121316),
    surface = Color(0xFF1C1E22),
    raised = Color(0xFF272A30),
    line = Color(0xFF373B42),
    text = Color(0xFFF0F1F4),
    muted = Color(0xFF9B9FA9),
    accent = Color(0xFFCFD6E2),
    warm = Color(0xFFE0C89B),
    error = Color(0xFFE89F98),
    errorContainer = Color(0xFF3A2422),
    onAccent = Color(0xFF121316),
    onError = Color(0xFF121316),
    isLight = false,
)

private val OceanDarkPalette = AppPalette(
    background = Color(0xFF09131C),
    surface = Color(0xFF11202F),
    raised = Color(0xFF1B3044),
    line = Color(0xFF2A445D),
    text = Color(0xFFEBF3F9),
    muted = Color(0xFF90AAC0),
    accent = Color(0xFF8CCAE8),
    warm = Color(0xFFE3CB97),
    error = Color(0xFFEC9E99),
    errorContainer = Color(0xFF3A2226),
    onAccent = Color(0xFF09131C),
    onError = Color(0xFF09131C),
    isLight = false,
)

private val LightPalette = AppPalette(
    background = Color(0xFFF6F5F0),
    surface = Color(0xFFFFFFFF),
    raised = Color(0xFFEAE8E0),
    line = Color(0xFFD4D0C5),
    text = Color(0xFF191D1B),
    muted = Color(0xFF5A6360),
    accent = Color(0xFF2D6647),
    warm = Color(0xFF9A6D22),
    error = Color(0xFFB83B2E),
    errorContainer = Color(0xFFF8DFDC),
    onAccent = Color(0xFFFFFFFF),
    onError = Color(0xFFFFFFFF),
    isLight = true,
)

fun paletteFor(theme: AppTheme): AppPalette = when (theme) {
    AppTheme.GREEN -> GreenPalette
    AppTheme.PURPLE -> PurplePalette
    AppTheme.OLED_BLACK -> OledBlackPalette
    AppTheme.DARK -> DarkPalette
    AppTheme.OCEAN_DARK -> OceanDarkPalette
    AppTheme.LIGHT -> LightPalette
}

fun mangaBackgroundColor(bg: MangaBackground, palette: AppPalette): Color = when (bg) {
    MangaBackground.INK -> palette.background
    MangaBackground.DARK_INK -> Color(0xFF0D1011)
    MangaBackground.BLACK -> Color(0xFF000000)
    MangaBackground.GRAY -> Color(0xFF1E2124)
}

val LocalAppPalette = staticCompositionLocalOf { GreenPalette }

object Ink {
    val Background: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.background
    val Surface: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.surface
    val Raised: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.raised
    val Line: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.line
    val Text: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.text
    val Muted: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.muted
    val Accent: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.accent
    val OnAccent: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.onAccent
    val Warm: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.warm
    val Error: Color @Composable @ReadOnlyComposable get() = LocalAppPalette.current.error
}

private val desktopTypography = Typography(
    displaySmall = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal, fontSize = 34.sp, lineHeight = 40.sp),
    headlineLarge = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Normal, fontSize = 30.sp, lineHeight = 36.sp),
    headlineMedium = TextStyle(fontFamily = FontFamily.Serif, fontSize = 24.sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontSize = 19.sp, lineHeight = 25.sp, fontWeight = FontWeight.Medium),
    titleMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Medium),
    bodyLarge = TextStyle(fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontSize = 13.5.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 13.5.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium),
)

@Composable
fun DesktopDandelionTheme(
    theme: AppTheme = AppTheme.GREEN,
    language: AppLanguage = AppLanguage.ENGLISH,
    content: @Composable () -> Unit,
) {
    AppI18n.currentLanguage = language
    val palette = paletteFor(theme)
    val colorScheme = if (palette.isLight) {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.raised,
            onPrimaryContainer = palette.accent,
            secondary = palette.warm,
            onSecondary = palette.onAccent,
            secondaryContainer = palette.raised,
            onSecondaryContainer = palette.warm,
            tertiary = palette.accent,
            onTertiary = palette.onAccent,
            surface = palette.surface,
            onSurface = palette.text,
            surfaceVariant = palette.raised,
            onSurfaceVariant = palette.muted,
            background = palette.background,
            onBackground = palette.text,
            outline = palette.line,
            outlineVariant = palette.line,
            error = palette.error,
            onError = palette.onError,
            errorContainer = palette.errorContainer,
            onErrorContainer = palette.error,
            surfaceContainer = palette.surface,
            surfaceContainerLowest = palette.background,
            surfaceContainerLow = palette.surface,
            surfaceContainerHigh = palette.raised,
            surfaceContainerHighest = palette.raised,
        )
    } else {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.onAccent,
            primaryContainer = palette.raised,
            onPrimaryContainer = palette.accent,
            secondary = palette.warm,
            onSecondary = palette.onAccent,
            secondaryContainer = palette.raised,
            onSecondaryContainer = palette.warm,
            tertiary = palette.accent,
            onTertiary = palette.onAccent,
            surface = palette.surface,
            onSurface = palette.text,
            surfaceVariant = palette.raised,
            onSurfaceVariant = palette.muted,
            background = palette.background,
            onBackground = palette.text,
            outline = palette.line,
            outlineVariant = palette.line,
            error = palette.error,
            onError = palette.onError,
            errorContainer = palette.errorContainer,
            onErrorContainer = palette.error,
            surfaceContainer = palette.surface,
            surfaceContainerLowest = palette.background,
            surfaceContainerLow = palette.surface,
            surfaceContainerHigh = palette.raised,
            surfaceContainerHighest = palette.raised,
        )
    }

    CompositionLocalProvider(
        LocalAppPalette provides palette,
        LocalAppLanguage provides language,
        LocalContentColor provides palette.text,
        LocalTextSelectionColors provides TextSelectionColors(palette.accent, palette.accent.copy(alpha = 0.28f)),
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = desktopTypography,
            content = content,
        )
    }
}

private val brandSvgBytes: ByteArray? by lazy {
    AppPalette::class.java.getResourceAsStream("/dandelion-reader.svg")?.use { it.readBytes() }
}

/**
 * Renders the exact official Android Dandelion Reader SVG (`dandelion-reader.svg`),
 * framed to the Android adaptive icon safe viewport (`18..90` of the `108x108` canvas)
 * so Android, Windows, and Linux all share the exact same crisp vector mark.
 */
@Composable
fun DandelionBrandMark(modifier: Modifier = Modifier) {
    val svgDom = remember {
        brandSvgBytes?.let { bytes ->
            runCatching { SVGDOM(Data.makeFromBytes(bytes)) }.getOrNull()
        }
    }
    DisposableEffect(svgDom) {
        onDispose { svgDom?.close() }
    }
    Canvas(modifier = modifier) {
        val dom = svgDom ?: return@Canvas
        val side = minOf(size.width, size.height)
        if (side <= 0f) return@Canvas
        val dx = (size.width - side) / 2f
        val dy = (size.height - side) / 2f
        // Map Android's 72x72 adaptive viewport (18..90 inside 0..108) onto the full canvas.
        val scale = side / 72f
        drawIntoCanvas { canvas ->
            val sk = canvas.nativeCanvas
            val saveCount = sk.save()
            try {
                sk.clipRect(org.jetbrains.skia.Rect.makeXYWH(dx, dy, side, side))
                sk.translate(dx - 18f * scale, dy - 18f * scale)
                sk.scale(scale, scale)
                dom.setContainerSize(108f, 108f)
                dom.render(sk)
            } finally {
                sk.restoreToCount(saveCount)
            }
        }
    }
}
