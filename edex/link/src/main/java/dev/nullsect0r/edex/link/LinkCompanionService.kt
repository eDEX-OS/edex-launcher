// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import android.os.Build

/**
 * The system binds this when the associated laptop comes into or leaves Bluetooth range: appearing starts the
 * link (allowed from the background thanks to the association), disappearing lets the manager drop the BT
 * standby. Android 16+ reports presence through onDevicePresenceEvent (observed by association id); the
 * older callbacks only run below that, so an event is never handled twice.
 */
class LinkCompanionService : CompanionDeviceService() {
    @Deprecated("Deprecated in Java")
    override fun onDeviceAppeared(address: String) {
        if (Build.VERSION.SDK_INT < 33) LinkRuntime.onCompanionPresence(this, true)
    }

    @Deprecated("Deprecated in Java")
    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        if (Build.VERSION.SDK_INT < 36) LinkRuntime.onCompanionPresence(this, true)
    }

    @Deprecated("Deprecated in Java")
    override fun onDeviceDisappeared(address: String) {
        if (Build.VERSION.SDK_INT < 33) LinkRuntime.onCompanionPresence(this, false)
    }

    @Deprecated("Deprecated in Java")
    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        if (Build.VERSION.SDK_INT < 36) LinkRuntime.onCompanionPresence(this, false)
    }

    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        when (event.event) {
            DevicePresenceEvent.EVENT_BLE_APPEARED, DevicePresenceEvent.EVENT_BT_CONNECTED ->
                LinkRuntime.onCompanionPresence(this, true)
            DevicePresenceEvent.EVENT_BLE_DISAPPEARED, DevicePresenceEvent.EVENT_BT_DISCONNECTED ->
                LinkRuntime.onCompanionPresence(this, false)
            else -> {}
        }
    }
}
