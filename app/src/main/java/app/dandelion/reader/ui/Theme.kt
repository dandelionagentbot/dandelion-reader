package app.dandelion.reader.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.dandelion.reader.DandelionApplication
import app.dandelion.reader.data.AppTheme
import app.dandelion.reader.i18n.AppI18n
import app.dandelion.reader.i18n.AppLanguage
import app.dandelion.reader.i18n.LocalAppLanguage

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

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun DandelionTheme(
    theme: AppTheme? = null,
    language: AppLanguage? = null,
    darkSystemBars: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as? DandelionApplication
    val resolvedTheme = if (theme != null) {
        theme
    } else if (app != null) {
        app.appThemeFlow.collectAsStateWithLifecycle().value
    } else {
        AppTheme.GREEN
    }
    val resolvedLanguage = if (language != null) {
        language
    } else if (app != null) {
        app.appLanguageFlow.collectAsStateWithLifecycle().value
    } else {
        AppI18n.currentLanguage
    }
    AppI18n.currentLanguage = resolvedLanguage
    val palette = paletteFor(resolvedTheme)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = context.findActivity()?.window
            if (window != null) {
                val bgColor = if (darkSystemBars) Color(0xFF090B0C) else palette.background
                window.decorView.setBackgroundColor(bgColor.toArgb())
                val controller = WindowCompat.getInsetsController(window, view)
                val lightBars = palette.isLight && !darkSystemBars
                controller.isAppearanceLightStatusBars = lightBars
                controller.isAppearanceLightNavigationBars = lightBars
            }
        }
    }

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
            tertiaryContainer = palette.raised,
            onTertiaryContainer = palette.accent,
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
            inverseSurface = palette.text,
            inverseOnSurface = palette.background,
            inversePrimary = palette.accent,
            surfaceContainer = palette.surface,
            surfaceContainerLowest = palette.background,
            surfaceContainerLow = palette.surface,
            surfaceContainerHigh = palette.raised,
            surfaceContainerHighest = palette.raised,
            surfaceBright = palette.surface,
            surfaceDim = palette.raised,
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
            tertiaryContainer = palette.raised,
            onTertiaryContainer = palette.accent,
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
            inverseSurface = palette.raised,
            inverseOnSurface = palette.text,
            inversePrimary = palette.accent,
            surfaceContainer = palette.surface,
            surfaceContainerLowest = palette.background,
            surfaceContainerLow = palette.surface,
            surfaceContainerHigh = palette.raised,
            surfaceContainerHighest = palette.raised,
            surfaceBright = palette.raised,
            surfaceDim = palette.background,
        )
    }

    CompositionLocalProvider(
        LocalAppPalette provides palette,
        LocalAppLanguage provides resolvedLanguage,
        LocalContentColor provides palette.text,
        LocalTextSelectionColors provides TextSelectionColors(palette.accent, palette.accent.copy(alpha = .28f)),
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
            content = content,
        )
    }
}
