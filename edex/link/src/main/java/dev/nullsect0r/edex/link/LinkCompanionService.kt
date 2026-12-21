// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.os.Build

/** The system binds this when the associated laptop comes into or leaves Bluetooth range. */
class LinkCompanionService : CompanionDeviceService() {
    @Deprecated("Deprecated in Java")
    override fun onDeviceAppeared(address: String) {
        if (Build.VERSION.SDK_INT < 33) LinkService.start(this)
    }

    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        LinkService.start(this)
    }
}
