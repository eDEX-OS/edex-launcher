// SPDX-License-Identifier: AGPL-3.0-or-later
// CompanionDeviceManager association with the laptop (system dialog during pairing). It lets Android wake the
// link service when the laptop comes into Bluetooth range and start the foreground service from the background.
package dev.nullsect0r.edex.link

import android.app.Activity
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import java.util.concurrent.Executor
import java.util.regex.Pattern

object LinkCompanion {
    fun supported(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)

    private fun cdm(context: Context) = context.getSystemService(CompanionDeviceManager::class.java)

    /**
     * Asks the system to associate the laptop. [address]: its Bluetooth address from the pairing QR (`bt=`);
     * null lets the user pick from nearby devices. [onChooser] receives the system dialog to launch
     * (startIntentSenderForResult); [onResult] gets the association id once confirmed, or an error text.
     */
    fun associate(
        activity: Activity,
        address: String?,
        onChooser: (IntentSender) -> Unit,
        onResult: (Int?, String?) -> Unit,
    ) {
        if (!supported(activity)) { onResult(null, "This phone has no companion device support"); return }
        val filter = BluetoothDeviceFilter.Builder().apply {
            if (address != null) setAddress(address) else setNamePattern(Pattern.compile(".*"))
        }.build()
        val request = AssociationRequest.Builder()
            .addDeviceFilter(filter)
            .setSingleDevice(address != null)
            .apply { if (Build.VERSION.SDK_INT >= 33) setDisplayName("eDEX laptop") }
            .build()
        val main: Executor = activity.mainExecutor
        if (Build.VERSION.SDK_INT >= 33) {
            cdm(activity).associate(request, main, object : CompanionDeviceManager.Callback() {
                override fun onAssociationPending(intentSender: IntentSender) = onChooser(intentSender)
                override fun onAssociationCreated(associationInfo: AssociationInfo) {
                    LinkSettings.get(activity).associationId = associationInfo.id
                    observe(activity, associationInfo)
                    onResult(associationInfo.id, null)
                }
                override fun onFailure(error: CharSequence?) = onResult(null, error?.toString() ?: "Association failed")
            })
        } else {
            @Suppress("DEPRECATION")
            cdm(activity).associate(request, object : CompanionDeviceManager.Callback() {
                @Deprecated("Deprecated in Java")
                override fun onDeviceFound(chooserLauncher: IntentSender) = onChooser(chooserLauncher)
                override fun onFailure(error: CharSequence?) = onResult(null, error?.toString() ?: "Association failed")
            }, null)
        }
    }

    /** Wake the link service (LinkCompanionService) when the laptop appears or disappears. */
    private fun observe(context: Context, info: AssociationInfo) {
        if (Build.VERSION.SDK_INT >= 33) runCatching {
            @Suppress("DEPRECATION")
            info.deviceMacAddress?.toString()?.let { cdm(context).startObservingDevicePresence(it.uppercase()) }
        }
    }

    fun associations(context: Context): List<String> = if (!supported(context)) emptyList() else when {
        Build.VERSION.SDK_INT >= 33 -> cdm(context).myAssociations.map { it.displayName?.toString() ?: it.deviceMacAddress.toString() }
        else -> @Suppress("DEPRECATION") cdm(context).associations
    }

    /** Removes every association this app holds (unpair). */
    fun disassociateAll(context: Context) {
        if (!supported(context)) return
        if (Build.VERSION.SDK_INT >= 33) cdm(context).myAssociations.forEach { cdm(context).disassociate(it.id) }
        else @Suppress("DEPRECATION") cdm(context).associations.forEach { cdm(context).disassociate(it) }
        LinkSettings.get(context).associationId = -1
    }
}
