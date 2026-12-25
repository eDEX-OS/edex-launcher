// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX: lets other modules (eDEX Link) observe the launcher's one notification listener instead of
// registering a second one (a single notification-access toggle for the user).
package de.mm20.launcher2.notifications

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

object NotificationHooks {
    interface Listener {
        fun onPosted(sbn: StatusBarNotification)
        fun onRemoved(sbn: StatusBarNotification)
    }

    @Volatile var listener: Listener? = null

    /** The connected listener service (cancel by key, active media sessions), or null. */
    val service: NotificationListenerService? get() = NotificationService.getInstance()

    fun active(): List<StatusBarNotification> = runCatching { service?.activeNotifications?.toList() }.getOrNull() ?: emptyList()
}
