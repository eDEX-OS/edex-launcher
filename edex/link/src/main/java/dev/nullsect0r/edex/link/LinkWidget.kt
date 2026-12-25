// SPDX-License-Identifier: AGPL-3.0-or-later
// Home-screen widget: laptop connection state, "ring the laptop" and "send clipboard". Not paired: only the
// state, and a tap opens eDEX Link settings. Offline: both buttons stay (a ring is queued for the laptop;
// SendClipboardActivity says when the laptop isn't connected).
package dev.nullsect0r.edex.link

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import dev.nullsect0r.edex.link.net.LinkState
import dev.nullsect0r.edex.link.net.LinkStore

class LinkWidget : AppWidgetProvider() {
    // The store read and (for RING) starting the link are disk and setup work: off the main thread.
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = async { refresh(context) }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_RING) async { LinkRuntime.ensure(context)?.find?.toggleLaptopRing(); refresh(context) }
        else super.onReceive(context, intent)
    }

    private fun async(block: () -> Unit) {
        val pending = goAsync()
        Thread { try { runCatching(block) } finally { pending.finish() } }.start()
    }

    companion object {
        private const val ACTION_RING = "dev.nullsect0r.edex.link.RING_LAPTOP"

        fun refresh(context: Context, state: LinkState = LinkRuntime.state.value) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, LinkWidget::class.java))
            if (ids.isEmpty()) return
            val peer = LinkStore.get(context).peer.value
            val line = when {
                peer == null -> "Not paired. Tap to set up"
                state is LinkState.Connected -> "${peer.name} · ${LinkService.label(state.active)}" +
                    (LaptopStatus.state.value?.line?.takeIf { it.isNotEmpty() }?.let { " · ${it.removePrefix("laptop ")}" } ?: "")
                state is LinkState.Connecting -> "${peer.name} · connecting"
                else -> "${peer.name} · offline"
            }
            val open = PendingIntent.getActivity(context, 4790,
                Intent().setClassName(context.packageName, "de.mm20.launcher2.ui.settings.SettingsActivity")
                    .putExtra("de.mm20.launcher2.settings.ROUTE", "edex_link").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val clip = PendingIntent.getActivity(context, 4791,
                Intent(context, SendClipboardActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
            val ring = PendingIntent.getBroadcast(context, 4792,
                Intent(context, LinkWidget::class.java).setAction(ACTION_RING), PendingIntent.FLAG_IMMUTABLE)
            val ringing = LinkRuntime.features?.find?.laptopRinging?.value == true
            val buttons = if (peer == null) View.GONE else View.VISIBLE
            val views = RemoteViews(context.packageName, R.layout.link_widget).apply {
                setTextViewText(R.id.link_widget_state, line)
                setOnClickPendingIntent(R.id.link_widget_root, open)
                setViewVisibility(R.id.link_widget_clip, buttons)
                setViewVisibility(R.id.link_widget_ring, buttons)
                setOnClickPendingIntent(R.id.link_widget_clip, clip)
                setOnClickPendingIntent(R.id.link_widget_ring, ring)
                setTextViewText(R.id.link_widget_ring, if (ringing) "STOP" else "RING")
                setContentDescription(R.id.link_widget_ring, if (ringing) "Stop the laptop ringing" else "Ring the laptop")
            }
            manager.updateAppWidget(ids, views)
        }
    }
}
