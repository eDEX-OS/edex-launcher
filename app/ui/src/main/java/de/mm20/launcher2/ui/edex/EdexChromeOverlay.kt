// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Launcher: home-screen chrome (corner brackets, scanlines, glow, HUD strip). Never consumes touches.
package de.mm20.launcher2.ui.edex

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import de.mm20.launcher2.preferences.edex.EdexChrome
import dev.nullsect0r.edex.wallpaper.EdexWallpaperPrefs
import de.mm20.launcher2.preferences.edex.EdexLookSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.util.Locale

@Composable
fun BoxScope.EdexChromeOverlay() {
    val settings: EdexLookSettings = koinInject()
    val chrome by settings.chrome.collectAsState(EdexChrome())
    val scheme = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val bgArgb = scheme.background.toArgb()
    val accentArgb = scheme.primary.toArgb()
    // The chrome sits over the wallpaper and the search scrim, not over a themed surface. A light
    // scheme's primary is a dark tone that vanishes there; its inversePrimary is the light tone, which
    // reads like the dark schemes' accent (with the HUD's shadow behind it).
    val accent = if (scheme.background.luminance() > 0.5f) scheme.inversePrimary else scheme.primary
    LaunchedEffect(bgArgb, accentArgb) {
        withContext(Dispatchers.IO) { EdexWallpaperPrefs.setColors(ctx, bgArgb, accentArgb) }
    }
    // Minimal: freeze the live background. Wait for the real value so it does not flicker on start.
    val still by remember { settings.chrome.map { it.still } }.collectAsState(null)
    LaunchedEffect(still) {
        val s = still ?: return@LaunchedEffect
        withContext(Dispatchers.IO) { EdexWallpaperPrefs.setStill(ctx, s) }
    }
    if (chrome.isEmpty) return

    if (chrome.scanlines) {
        Canvas(Modifier.fillMaxSize()) {
            val step = 3.dp.toPx()
            // Light enough not to dim the home-screen text underneath.
            val c = Color.Black.copy(alpha = 0.08f)
            var y = 0f
            while (y < size.height) {
                drawLine(c, Offset(0f, y), Offset(size.width, y), strokeWidth = 1f)
                y += step
            }
        }
    }

    if (chrome.brackets) {
        Canvas(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .padding(10.dp)
        ) {
            val len = 28.dp.toPx()
            val w = 2.dp.toPx()
            // The bottom pair fades with the HUD: an open search or drawer list scrolls underneath it.
            val bottom = EdexScaffoldProgress.hudAlpha(EdexScaffoldProgress.value)
            val corners = listOf(
                Offset(0f, 0f) to Offset(1f, 1f),
                Offset(size.width, 0f) to Offset(-1f, 1f),
                Offset(0f, size.height) to Offset(1f, -1f),
                Offset(size.width, size.height) to Offset(-1f, -1f),
            )
            for ((p, d) in corners) {
                val a = if (d.y < 0f) bottom else 1f
                if (a <= 0f) continue
                val tint = accent.copy(alpha = accent.alpha * a)
                if (chrome.glow > 0f) {
                    for (i in 1..3) {
                        val gw = w + i * 3.dp.toPx()
                        val ga = tint.copy(alpha = tint.alpha * 0.10f * chrome.glow / i)
                        drawLine(ga, p, Offset(p.x + d.x * len, p.y), gw, StrokeCap.Round)
                        drawLine(ga, p, Offset(p.x, p.y + d.y * len), gw, StrokeCap.Round)
                    }
                }
                drawLine(tint, p, Offset(p.x + d.x * len, p.y), w, StrokeCap.Square)
                drawLine(tint, p, Offset(p.x, p.y + d.y * len), w, StrokeCap.Square)
            }
        }
    }

    // Search, drawer and widgets draw their own lists over the bottom of the screen: the HUD steps aside.
    // (Per-frame progress is read only in the layer below, not in composition.)
    val hudShown by remember { derivedStateOf { EdexScaffoldProgress.hudAlpha(EdexScaffoldProgress.value) > 0f } }
    if (chrome.hud && hudShown) {
        val context = LocalContext.current
        val lifecycleOwner = LocalLifecycleOwner.current
        var line by remember { mutableStateOf(hudLine(context)) }
        // Poll only while the launcher is resumed: no binder calls every 5 s with another app in front.
        LaunchedEffect(lifecycleOwner) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    line = hudLine(context)
                    delay(5000)
                }
            }
        }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .systemBarsPadding()
                .padding(horizontal = 24.dp, vertical = 14.dp)
                .graphicsLayer { alpha = EdexScaffoldProgress.hudAlpha(EdexScaffoldProgress.value) }
        ) {
            // Decorative: TalkBack should not read the raw "EDEX // MEM …" string as a focus stop.
            Text(
                line,
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {},
                textAlign = TextAlign.Center,
                color = accent.copy(alpha = 0.85f),
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                letterSpacing = 1.sp,
                // Keeps the strip legible over picture/video/animated wallpapers.
                style = LocalTextStyle.current.copy(shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 4f)),
            )
        }
    }
}

private fun hudLine(context: Context): String {
    val am = context.getSystemService(ActivityManager::class.java)
    val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    val gb = 1024.0 * 1024 * 1024
    val used = (mi.totalMem - mi.availMem) / gb
    val bm = context.getSystemService(BatteryManager::class.java)
    val bat = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    val up = SystemClock.elapsedRealtime() / 60000
    return String.format(
        Locale.ROOT, "EDEX // MEM %.1f/%.1fG // BAT %d%% // UP %dh%02dm",
        used, mi.totalMem / gb, bat, up / 60, up % 60,
    )
}
