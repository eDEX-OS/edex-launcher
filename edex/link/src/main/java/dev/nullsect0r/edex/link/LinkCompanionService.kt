// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build

/**
 * The system binds this when the associated laptop comes into or leaves Bluetooth range: appearing starts the
 * link (allowed from the background thanks to the association), disappearing lets the manager drop the BT
 * standby.
 */
class LinkCompanionService : CompanionDeviceService() {
    @Deprecated("Deprecated in Java")
    override fun onDeviceAppeared(address: String) {
        if (Build.VERSION.SDK_INT < 33) LinkRuntime.onCompanionPresence(this, true)
    }

    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        LinkRuntime.onCompanionPresence(this, true)
    }

    @Deprecated("Deprecated in Java")
    override fun onDeviceDisappeared(address: String) {
        if (Build.VERSION.SDK_INT < 33) LinkRuntime.onCompanionPresence(this, false)
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        LinkRuntime.onCompanionPresence(this, false)
    }
}
