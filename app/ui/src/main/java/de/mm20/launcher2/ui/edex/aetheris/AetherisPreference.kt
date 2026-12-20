// SPDX-License-Identifier: AGPL-3.0-or-later
package de.mm20.launcher2.ui.edex.aetheris

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import de.mm20.launcher2.ui.R
import de.mm20.launcher2.ui.component.preferences.Preference
import dev.nullsect0r.edex.aetheris.AetherisStore

@Composable
fun AetherisPreference() {
    val context = LocalContext.current
    val store = AetherisStore.get(context)
    val paired by store.paired.collectAsState()
    Preference(
        title = "Aetheris",
        summary = if (paired) "Paired with ${store.instanceName}. Ask from search, status, notifications" else "Pair the launcher with your Aetheris",
        icon = R.drawable.sms_24px,
        onClick = { context.startActivity(Intent(context, AetherisActivity::class.java)) },
    )
}
