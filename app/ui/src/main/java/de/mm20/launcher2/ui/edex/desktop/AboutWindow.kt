// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX desktop: "SYSTEM" window — what the desktop knows about the display it runs on (diagnostics for testing).
package de.mm20.launcher2.ui.edex.desktop

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
fun AboutWindow(displayId: Int) {
    val context = LocalContext.current
    val text = remember(displayId) {
        val dm = context.getSystemService(DisplayManager::class.java)
        val d = dm.getDisplay(displayId)
        val metrics = context.resources.displayMetrics
        val intent = (context as? Activity)?.intent
        val asHome = intent?.hasCategory(Intent.CATEGORY_SECONDARY_HOME) == true
        val pm = context.packageManager
        buildString {
            appendLine("eDEX DESKTOP")
            appendLine()
            appendLine("display     #$displayId  ${d?.name ?: "?"}")
            appendLine("size        ${metrics.widthPixels}×${metrics.heightPixels} px  ${metrics.densityDpi} dpi")
            appendLine("started as  " + if (asHome) "SECONDARY_HOME (system)" else "window on display (fallback)")
            appendLine("freeform    " + pm.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT))
            if (Build.VERSION.SDK_INT >= 30) appendLine("pc feature  " + pm.hasSystemFeature(PackageManager.FEATURE_PC))
            appendLine("android     ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("displays    " + dm.displays.joinToString { "#${it.displayId} ${it.name}" })
        }
    }
    Column(Modifier.fillMaxSize().padding(10.dp).verticalScroll(rememberScrollState())) {
        BasicText(text, style = DeskStyle.body)
    }
}
