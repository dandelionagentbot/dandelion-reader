package app.dandelion.reader.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.text.format.DateFormat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import app.dandelion.reader.i18n.t
import app.dandelion.reader.ui.Ink
import java.util.Date

/**
 * Minimal, unobtrusive always-on corner HUD showing page progress, local time, and battery level.
 * Uses Android's sticky ACTION_BATTERY_CHANGED intent and ACTION_TIME_TICK — no extra permissions required.
 * Pass [visible] instead of conditionally unmounting so the receiver stays registered across HUD toggles.
 */
@Composable
fun ReaderMiniHud(
    progressText: String,
    visible: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var clockText by remember { mutableStateOf(formatLocalClock(context)) }
    var batteryPct by remember { mutableStateOf<Int?>(null) }

    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_TIME_TICK, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> {
                        clockText = formatLocalClock(ctx)
                    }
                    Intent.ACTION_BATTERY_CHANGED -> {
                        batteryPct = parseBatteryPercent(intent)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        val sticky = runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.getOrNull()
        if (sticky != null && sticky.action == Intent.ACTION_BATTERY_CHANGED) {
            batteryPct = parseBatteryPercent(sticky)
        } else {
            batteryPct = readBatteryPercent(context)
        }
        clockText = formatLocalClock(context)
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }

    val label = buildList {
        if (progressText.isNotBlank()) add(progressText)
        if (clockText.isNotBlank()) add(clockText)
        batteryPct?.let { add("$it%") }
    }.joinToString(" · ")

    val alpha by animateFloatAsState(
        targetValue = if (visible && label.isNotBlank()) 1f else 0f,
        animationSpec = tween(140),
        label = "miniHudAlpha",
    )
    if (alpha <= 0.01f) return

    val hudDesc = t("Reading status: $label", "Estado de lectura: $label")
    Surface(
        color = Ink.Background.copy(alpha = .62f),
        shape = RoundedCornerShape(8.dp),
        modifier = modifier
            .alpha(alpha)
            .semantics { contentDescription = hudDesc },
    ) {
        Text(
            text = label,
            color = Ink.Text.copy(alpha = .78f),
            fontSize = 10.5.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

private fun formatLocalClock(context: Context): String =
    runCatching { DateFormat.getTimeFormat(context).format(Date()) }.getOrDefault("")

private fun readBatteryPercent(context: Context): Int? {
    val intent = runCatching {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }.getOrNull()
    return intent?.let(::parseBatteryPercent)
}

private fun parseBatteryPercent(intent: Intent): Int? {
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (level < 0 || scale <= 0) return null
    return ((level * 100f) / scale).toInt().coerceIn(0, 100)
}
