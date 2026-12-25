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
    fun smsAvailable(context: Context): Boolean = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions?.contains(Manifest.permission.READ_SMS) == true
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
        feature.permissions().filterNot { granted(context, it) }

    fun missingSpecial(context: Context, feature: LinkFeature): List<SpecialAccess> =
        feature.special.filterNot { granted(context, it) }

    fun ready(context: Context, feature: LinkFeature): Boolean =
        missingPermissions(context, feature).isEmpty() && missingSpecial(context, feature).isEmpty()

    /**
     * True when this build declares REQUEST_IGNORE_BATTERY_OPTIMIZATIONS (GitHub build): the exemption is asked
     * directly for this app. The Play build doesn't declare it and opens the general list instead.
     */
    fun batteryRequestAvailable(context: Context): Boolean = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions?.contains(Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) == true
    }.getOrDefault(false)

    /** Opens the system screen for [access]. Battery: a direct prompt for this app where declared, else the list. */
    @android.annotation.SuppressLint("BatteryLife")
    fun settingsIntent(context: Context, access: SpecialAccess): Intent = when (access) {
        SpecialAccess.NotificationListener -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        SpecialAccess.NotificationPolicy -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        SpecialAccess.BatteryOptimization ->
            if (batteryRequestAvailable(context))
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + context.packageName))
            else Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun label(permission: String): String = when (permission) {
        Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_ADVERTISE -> "Nearby devices (Bluetooth)"
        Manifest.permission.NEARBY_WIFI_DEVICES -> "Nearby Wi-Fi devices"
        LOCAL_NETWORK -> "Local network"
        Manifest.permission.POST_NOTIFICATIONS -> "Notifications"
        Manifest.permission.READ_PHONE_STATE -> "Phone (call state)"
        Manifest.permission.READ_SMS, Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS -> "SMS"
        Manifest.permission.CAMERA -> "Camera (pairing QR code)"
        else -> permission.substringAfterLast('.')
    }

    fun label(access: SpecialAccess): String = when (access) {
        SpecialAccess.NotificationListener -> "Notification access"
        SpecialAccess.NotificationPolicy -> "Do Not Disturb access"
        SpecialAccess.BatteryOptimization -> "Unrestricted battery use"
    }
}
