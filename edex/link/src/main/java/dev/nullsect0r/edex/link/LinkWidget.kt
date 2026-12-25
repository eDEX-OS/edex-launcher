// SPDX-License-Identifier: AGPL-3.0-or-later
// Home-screen widget: laptop connection state, "ring the laptop" and "send clipboard".
package dev.nullsect0r.edex.link

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import dev.nullsect0r.edex.link.net.LinkState
import dev.nullsect0r.edex.link.net.LinkStore

class LinkWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = refresh(context)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_RING) LinkRuntime.ensure(context)?.find?.toggleLaptopRing()
        super.onReceive(context, intent)
    }

    companion object {
        private const val ACTION_RING = "dev.nullsect0r.edex.link.RING_LAPTOP"

        fun refresh(context: Context, state: LinkState = LinkRuntime.state.value) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, LinkWidget::class.java))
            if (ids.isEmpty()) return
            val peer = LinkStore.get(context).peer.value
            val line = when {
                peer == null -> "Not paired"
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
            val views = RemoteViews(context.packageName, R.layout.link_widget).apply {
                setTextViewText(R.id.link_widget_state, line)
                setOnClickPendingIntent(R.id.link_widget_root, open)
                setOnClickPendingIntent(R.id.link_widget_clip, clip)
                setOnClickPendingIntent(R.id.link_widget_ring, ring)
                setTextViewText(R.id.link_widget_ring, if (LinkRuntime.features?.find?.laptopRinging?.value == true) "STOP" else "RING")
            }
            manager.updateAppWidget(ids, views)
        }
    }
}
