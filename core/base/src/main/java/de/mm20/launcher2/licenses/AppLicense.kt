package de.mm20.launcher2.licenses

import android.content.Context
import de.mm20.launcher2.base.R

object AppLicense {
    fun get(context: Context): OpenSourceLibrary {
        return OpenSourceLibrary(
            name = context.getString(R.string.app_name),
            description = context.getString(R.string.preference_about_license),
            // eDEX: the app as a whole is AGPL-3.0-or-later; upstream Kvaesitso files stay GPL-3.0-or-later
            copyrightNote = "Copyright (C) 2026 Ari Cummings. Based on Kvaesitso, Copyright (C) 2021–2026 MM2-0 and the Kvaesitso contributors",
            licenseName = R.string.edex_agpl3_name,
            licenseText = R.raw.license_agpl_3,
            url = "https://github.com/eDEX-OS/edex-launcher"
        )
    }
}
