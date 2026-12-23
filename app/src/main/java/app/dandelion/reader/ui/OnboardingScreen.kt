package app.dandelion.reader.ui

import android.animation.ValueAnimator
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.dandelion.reader.R
import app.dandelion.reader.i18n.t
import kotlin.coroutines.cancellation.CancellationException

@Composable
fun OnboardingScreen(
    onConnectCalibre: () -> Unit,
    onConnectSuwayomi: () -> Unit,
    onOpenLocalPdf: () -> Unit,
    onConnectShelfmark: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Ink.Background)
            .safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .fillMaxHeight()
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            Spacer(Modifier.height(40.dp))
            Image(
                painterResource(R.drawable.dandelion_mark),
                contentDescription = null,
                modifier = Modifier.size(110.dp).offset(x = (-18).dp),
            )
            Text("Dandelion Reader", style = MaterialTheme.typography.displaySmall, color = Ink.Text)
            Spacer(Modifier.height(10.dp))
            Text(
                t(
                    "Choose how you want to read. You can add more libraries anytime.",
                    "Elige cómo quieres leer. Puedes añadir más bibliotecas cuando quieras.",
                ),
                style = MaterialTheme.typography.bodyLarge,
                color = Ink.Muted,
            )

            Spacer(Modifier.height(34.dp))
            Text(t("GET STARTED", "PARA EMPEZAR"), style = MaterialTheme.typography.labelSmall, letterSpacing = 2.sp, color = Ink.Accent)
            Spacer(Modifier.height(14.dp))

            OnboardingOptionCard(
                icon = Symbols.Library,
                title = "Calibre-Web",
                subtitle = t(
                    "Connect your OPDS library for PDF books and offline reading",
                    "Conecta tu biblioteca OPDS para libros en PDF y lectura sin conexión",
                ),
                accent = true,
                onClick = onConnectCalibre,
            )
            Spacer(Modifier.height(12.dp))
            OnboardingOptionCard(
                icon = Symbols.Manga,
                title = "Suwayomi-Server",
                subtitle = t(
                    "Read manga, manhwa, and manhua with synced shelves and downloads",
                    "Lee manga, manhwa y manhua con estanterías sincronizadas y descargas",
                ),
                accent = false,
                onClick = onConnectSuwayomi,
            )
            Spacer(Modifier.height(12.dp))
            OnboardingOptionCard(
                icon = Symbols.File,
                title = t("Local PDFs", "PDF locales"),
                subtitle = t(
                    "Open PDF files directly from this device — no server required",
                    "Abre archivos PDF directamente desde este dispositivo, sin servidor",
                ),
                accent = false,
                onClick = onOpenLocalPdf,
            )

            Spacer(Modifier.height(22.dp))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onConnectShelfmark)
                    .padding(vertical = 12.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Symbols.Browse, null, Modifier.size(19.dp), tint = Ink.Accent)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(t("Connect Shelfmark", "Conectar Shelfmark"), style = MaterialTheme.typography.bodyMedium, color = Ink.Text)
                    Text(
                        t(
                            "Browse and send new books to Calibre-Web-Automated",
                            "Explora y envía nuevos libros a Calibre-Web-Automated",
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = Ink.Muted,
                    )
                }
                Icon(Symbols.Forward, null, Modifier.size(16.dp), tint = Ink.Muted)
            }

            Spacer(Modifier.height(28.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Symbols.Lock, null, Modifier.size(13.dp), tint = Ink.Muted)
                Spacer(Modifier.width(7.dp))
                Text(
                    t(
                        "Private by design. Credentials stay encrypted on this device.",
                        "Privado por diseño. Las credenciales permanecen cifradas en este dispositivo.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Muted,
                )
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun OnboardingOptionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = if (accent) Ink.Accent.copy(alpha = .13f) else Ink.Surface,
        border = BorderStroke(
            width = if (accent) 1.dp else .5.dp,
            color = if (accent) Ink.Accent.copy(alpha = .48f) else Ink.Line.copy(alpha = .7f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 18.dp, vertical = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (accent) Ink.Accent else Ink.Raised,
                modifier = Modifier.size(42.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        icon,
                        contentDescription = null,
                        modifier = Modifier.size(21.dp),
                        tint = if (accent) Ink.OnAccent else Ink.Accent,
                    )
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Ink.Text,
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = Ink.Muted,
                )
            }
            Spacer(Modifier.width(10.dp))
            Icon(Symbols.Forward, null, Modifier.size(18.dp), tint = if (accent) Ink.Accent else Ink.Muted)
        }
    }
}

/**
 * Animated slide/fade overlay with interactive Android 14+ Predictive Back support.
 * Retains the last non-null value while animating out so exit transitions stay seamless.
 */
@Composable
fun <T : Any> AnimatedOverlayScreen(
    state: T?,
    modifier: Modifier = Modifier,
    content: @Composable (T) -> Unit,
) {
    var retained by remember { mutableStateOf(state) }
    if (state != null) retained = state
    val animEnabled = remember { ValueAnimator.areAnimatorsEnabled() }
    val enterDuration = if (animEnabled) 220 else 0
    val exitDuration = if (animEnabled) 180 else 0

    LaunchedEffect(state) {
        if (state == null && retained != null) {
            kotlinx.coroutines.delay(exitDuration.toLong() + 50L)
            retained = null
        }
    }

    AnimatedVisibility(
        visible = state != null,
        modifier = modifier,
        enter = slideInHorizontally(tween(enterDuration)) { fullWidth -> (fullWidth * 0.14f).toInt() } +
            fadeIn(tween(enterDuration)),
        exit = slideOutHorizontally(tween(exitDuration)) { fullWidth -> (fullWidth * 0.14f).toInt() } +
            fadeOut(tween(exitDuration)),
    ) {
        retained?.let { current -> content(current) }
    }
}

/**
 * Wraps an overlay screen root with interactive Predictive Back visual feedback (subtle slide & scale).
 */
@Composable
fun PredictiveBackContainer(
    enabled: Boolean = true,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var backProgress by remember { mutableFloatStateOf(0f) }
    var swipeEdge by remember { mutableIntStateOf(0) }
    val currentOnBack by rememberUpdatedState(onBack)

    PredictiveBackHandler(enabled = enabled) { progressFlow ->
        try {
            progressFlow.collect { event ->
                backProgress = event.progress.coerceIn(0f, 1f)
                swipeEdge = event.swipeEdge
            }
            backProgress = 0f
            currentOnBack()
        } catch (e: CancellationException) {
            backProgress = 0f
            throw e
        }
    }

    val animEnabled = remember { ValueAnimator.areAnimatorsEnabled() }
    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                if (animEnabled && backProgress > 0f) {
                    val scale = 1f - backProgress * 0.06f
                    scaleX = scale
                    scaleY = scale
                    val dir = if (swipeEdge == 1) -1f else 1f
                    translationX = dir * backProgress * size.width * 0.08f
                    alpha = 1f - backProgress * 0.15f
                }
            },
    ) {
        content()
    }
}
