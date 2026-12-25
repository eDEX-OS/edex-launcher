// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import android.Manifest
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat

object LinkPermissions {
    const val LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
    /** True when this build declares the SMS permissions (GitHub build); the Play build doesn't. */
    fun smsAvailable(context: Context): Boolean =
        declared(context, Manifest.permission.READ_SMS) && dev.nullsect0r.edex.link.features.TextsRegistry.factory != null

    /** Whether this build's manifest requests [permission] (the Play build lacks SMS and call-log ones). */
    fun declared(context: Context, permission: String): Boolean = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions?.contains(permission) == true
    }.getOrDefault(false)

    fun available(context: Context): List<LinkFeature> =
        LinkFeature.entries.filter { !it.smsOnly || smsAvailable(context) }

    fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    fun granted(context: Context, access: SpecialAccess): Boolean = when (access) {
        SpecialAccess.NotificationListener ->
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        SpecialAccess.NotificationPolicy ->
            context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
        SpecialAccess.BatteryOptimization ->
            context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    }

    fun missingPermissions(context: Context, feature: LinkFeature): List<String> =
        feature.permissions().filter { declared(context, it) }.filterNot { granted(context, it) }

    /** [LinkFeature.optional] permissions this build declares that aren't granted (never block "ready"). */
    fun missingOptional(context: Context, feature: LinkFeature): List<String> =
        feature.optional().filter { declared(context, it) }.filterNot { granted(context, it) }

    fun missingSpecial(context: Context, feature: LinkFeature): List<SpecialAccess> =
        feature.special.filterNot { granted(context, it) }

    fun ready(context: Context, feature: LinkFeature): Boolean =
        missingPermissions(context, feature).isEmpty() && missingSpecial(context, feature).isEmpty()

    /** Opens the system screen for [access]. Battery: the general list (no restricted permission needed). */
    fun settingsIntent(context: Context, access: SpecialAccess): Intent = when (access) {
        SpecialAccess.NotificationListener -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        SpecialAccess.NotificationPolicy -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        SpecialAccess.BatteryOptimization -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun label(permission: String): String = when (permission) {
        Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_ADVERTISE -> "Nearby devices (Bluetooth)"
        Manifest.permission.NEARBY_WIFI_DEVICES -> "Nearby Wi-Fi devices"
        LOCAL_NETWORK -> "Local network"
        Manifest.permission.POST_NOTIFICATIONS -> "Notifications"
        Manifest.permission.READ_PHONE_STATE -> "Phone (call state)"
        Manifest.permission.READ_CALL_LOG -> "Call log (caller's number)"
        Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS -> "SMS"
        Manifest.permission.CAMERA -> "Camera (pairing QR code)"
        else -> permission.substringAfterLast('.')
    }

    fun label(access: SpecialAccess): String = when (access) {
        SpecialAccess.NotificationListener -> "Notification access"
        SpecialAccess.NotificationPolicy -> "Do Not Disturb access"
        SpecialAccess.BatteryOptimization -> "Unrestricted battery use"
    }
}
