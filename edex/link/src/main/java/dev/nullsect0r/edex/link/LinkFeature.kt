// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import android.Manifest
import android.os.Build

/** Something the user can grant that isn't a plain runtime permission. */
enum class SpecialAccess { NotificationListener, NotificationPolicy, BatteryOptimization }

/**
 * eDEX Link features. Each one lists exactly what it needs; the permissions flow asks for those only when the
 * feature is turned on, with [why] shown first.
 */
enum class LinkFeature(
    val title: String,
    val why: String,
    /** Runtime permissions for this device's SDK level (ones this build doesn't declare are skipped). */
    val permissions: () -> List<String>,
    val special: List<SpecialAccess> = emptyList(),
    /** Asked for together with [permissions] when the feature is turned on, but the feature works without them. */
    val optional: () -> List<String> = { emptyList() },
    /** Only in builds that declare the SMS permissions (the GitHub build). */
    val smsOnly: Boolean = false,
    val defaultOn: Boolean = false,
) {
    Connection(
        "Connection",
        "Keeps one encrypted connection to your laptop over Wi-Fi, Bluetooth, Tailscale or the relay, and shows a small persistent notification while paired.",
        { buildList {
            if (Build.VERSION.SDK_INT >= 31) { add(Manifest.permission.BLUETOOTH_SCAN); add(Manifest.permission.BLUETOOTH_CONNECT); add(Manifest.permission.BLUETOOTH_ADVERTISE) }
            if (Build.VERSION.SDK_INT >= 33) { add(Manifest.permission.NEARBY_WIFI_DEVICES); add(Manifest.permission.POST_NOTIFICATIONS) }
            // Android 17: dialling the laptop on the home network and mDNS discovery need this; without it
            // LAN sockets fail on the phone and the link stays on Tailscale or the relay.
            if (Build.VERSION.SDK_INT >= 37) add(LinkPermissions.LOCAL_NETWORK)
        } },
        special = listOf(SpecialAccess.BatteryOptimization),
        defaultOn = true,
    ),
    Notifications(
        "Notifications on the laptop",
        "Mirrors your phone's notifications to eDEX, with replies and dismiss in both directions. Uses the launcher's existing notification access.",
        { emptyList() },
        special = listOf(SpecialAccess.NotificationListener),
        defaultOn = true,
    ),
    Calls(
        "Call alerts",
        "Shows incoming calls on the laptop. The caller's name comes from the dialer's notification; the GitHub build also sends the number (call log).",
        { listOf(Manifest.permission.READ_PHONE_STATE) },
        optional = { listOf(Manifest.permission.READ_CALL_LOG) },
        defaultOn = true,
    ),
    FindPhone(
        "Find my phone",
        "Lets the laptop ring your phone at full volume as an alarm (heard in priority-only Do Not Disturb). On Android 14 and older, Do Not Disturb access lets it ring through total silence too.",
        // The Stop notification needs notifications; DND access only matters on Android 14 and older (see FindPhone).
        { if (Build.VERSION.SDK_INT >= 33) listOf(Manifest.permission.POST_NOTIFICATIONS) else emptyList() },
        special = if (Build.VERSION.SDK_INT < 35) listOf(SpecialAccess.NotificationPolicy) else emptyList(),
        defaultOn = true,
    ),
    Files("Files", "Send files both ways; received files go to Download/eDEX Link.", { emptyList() }, defaultOn = true),
    Clipboard("Clipboard", "Laptop → phone automatically; phone → laptop from a tile or the share sheet.", { emptyList() }, defaultOn = true),
    Battery("Battery and status", "Shares battery, network, signal, carrier, Do Not Disturb and ringer mode with eDEX, and shows the laptop's battery here.", { emptyList() }, defaultOn = true),
    Media("Media control", "Control the phone's media from eDEX and the laptop's from the phone.", { emptyList() },
        special = listOf(SpecialAccess.NotificationListener), defaultOn = true),
    Sms(
        "Texts from the phone's SMS database",
        "Fallback for texts when Google Messages pairing on the laptop isn't used: reads SMS and MMS and sends SMS directly. Contact names are added when Contacts access is already granted.",
        { listOf(Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS) },
        smsOnly = true,
    );
}
