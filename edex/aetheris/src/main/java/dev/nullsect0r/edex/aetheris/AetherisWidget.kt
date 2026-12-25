// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.aetheris

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Home-screen status: agents working and the weekly budget, tap to chat. */
class AetherisWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { refreshAll(context) } finally { pending.finish() }
        }
    }

    companion object {
        private const val FETCH_TIMEOUT_MS = 8_000L

        suspend fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, AetherisWidget::class.java))
            if (ids.isEmpty()) return
            val store = AetherisStore.get(context)
            val (title, line, color) = if (!store.paired.value) {
                Triple("AETHERIS", "Not paired. Tap to set up", 0xFFE3E8E6.toInt())
            } else try {
                // Bounded: onUpdate runs under goAsync(), and past ~10 s the system calls it an ANR of the launcher.
                withTimeout(FETCH_TIMEOUT_MS) { summary(AetherisClient.get(store).threads().map { it.jsonObject }, store.instanceName) }
            } catch (e: Exception) {
                Triple(store.instanceName.uppercase(), "Offline", 0xFF9AA4A0.toInt())
            }
            val pi = PendingIntent.getActivity(
                context, 1, AetherisLinks.openIntent(context, "main"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val views = RemoteViews(context.packageName, R.layout.aetheris_widget).apply {
                setTextViewText(R.id.aetheris_widget_title, title)
                setTextViewText(R.id.aetheris_widget_line, line)
                setTextColor(R.id.aetheris_widget_line, color)
                setOnClickPendingIntent(R.id.aetheris_widget_root, pi)
            }
            manager.updateAppWidget(ids, views)
        }

        fun summary(threads: List<JsonObject>, name: String): Triple<String, String, Int> {
            val working = threads.count {
                val s = (it["worker"] as? JsonObject)?.str("state")
                s == "running" || s == "background"
            }
            val questions = threads.sumOf { (it["pending_questions"]?.jsonPrimitive?.doubleOrNull ?: 0.0).toInt() }
            val usage = threads.firstOrNull { it.str("id") == "main" }?.get("usage") as? JsonObject
            val parts = mutableListOf("$working working")
            if (questions > 0) parts += "$questions waiting"
            var color = 0xFFE3E8E6.toInt()
            if (usage != null && usage.str("enabled") == "true") {
                val used = usage["used"]?.jsonPrimitive?.doubleOrNull
                // The level as a word too, not only as a colour.
                val level = when (usage.str("level")) {
                    "green" -> "on track"
                    "yellow" -> "a bit high"
                    "orange" -> "high"
                    "red" -> "very high"
                    else -> null
                }
                if (used != null) parts += "week ${used.toInt()}%" + (level?.let { " ($it)" } ?: "")
                color = when (usage.str("level")) {
                    "green" -> 0xFF5FD7A0.toInt()
                    "yellow" -> 0xFFE6C26E.toInt()
                    "orange" -> 0xFFFF9F1C.toInt()
                    "red" -> 0xFFFF5C5C.toInt()
                    else -> color
                }
            }
            return Triple(name.uppercase(), parts.joinToString(" · "), color)
        }
    }
}
