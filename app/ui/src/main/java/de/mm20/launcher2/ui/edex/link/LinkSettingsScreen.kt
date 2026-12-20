// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Link settings: pairing (QR + companion association), features with a per-feature permissions flow,
// permission status, the connection service and transport switches. Pairing itself and the session wait for
// PROTOCOL.md v1 from eDEX-DE.
package de.mm20.launcher2.ui.edex.link

import android.app.Activity
import android.content.Context
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import de.mm20.launcher2.ui.base.BaseActivity
import de.mm20.launcher2.ui.component.preferences.Preference
import de.mm20.launcher2.ui.component.preferences.PreferenceCategory
import de.mm20.launcher2.ui.component.preferences.PreferenceScreen
import de.mm20.launcher2.ui.component.preferences.SwitchPreference
import de.mm20.launcher2.ui.theme.LauncherTheme
import dev.nullsect0r.edex.link.LinkCompanion
import dev.nullsect0r.edex.link.LinkFeature
import dev.nullsect0r.edex.link.LinkPermissions
import dev.nullsect0r.edex.link.LinkService
import dev.nullsect0r.edex.link.LinkSettings
import dev.nullsect0r.edex.link.proto.PairUri as PairOffer
import dev.nullsect0r.edex.link.SpecialAccess

@kotlinx.serialization.Serializable
data object LinkSettingsRoute : androidx.navigation3.runtime.NavKey

/** SettingsActivity route name, used by the connection notification. */
const val LINK_ROUTE = "edex_link"

/** One step of the permissions flow for a feature. */
private sealed interface Step {
    data class Runtime(val feature: LinkFeature, val permissions: List<String>) : Step
    data class Special(val feature: LinkFeature, val access: SpecialAccess) : Step
}

private fun nextStep(context: Context, feature: LinkFeature): Step? {
    LinkPermissions.missingPermissions(context, feature).takeIf { it.isNotEmpty() }?.let { return Step.Runtime(feature, it) }
    LinkPermissions.missingSpecial(context, feature).firstOrNull()?.let { return Step.Special(feature, it) }
    return null
}

@Composable
fun LinkSettingsScreen() {
    val context = LocalContext.current
    val activity = context as Activity
    val settings = remember { LinkSettings.get(context) }
    val features by settings.features.collectAsState()
    val disabled by settings.disabledTransports.collectAsState()
    val offer by settings.offer.collectAsState()
    val running by LinkService.running.collectAsState()
    val serviceError by LinkService.lastError.collectAsState()
    var step by remember { mutableStateOf<Step?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var enterLink by remember { mutableStateOf(false) }
    // Bumped on resume so permission states re-read after the user comes back from system settings.
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }

    val requestPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val s = step
        step = null
        refresh++
        if (s is Step.Runtime) step = nextStep(context, s.feature)
    }
    val scan = rememberLauncherForActivityResult(ScanContract()) { r ->
        val text = r.contents ?: return@rememberLauncherForActivityResult
        val o = PairOffer.parse(text)
        if (o == null) message = "That isn't an eDEX Link pairing code."
        else { settings.setOffer(o); message = "Laptop found. Pairing will finish once eDEX Link's protocol v1 is in this build." }
    }
    val companionDialog = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) { message = "Laptop associated."; refresh++ }
        else message = "Association cancelled."
    }

    // The flow's explanation before each system prompt.
    step?.let { s ->
        val (title, body, action) = when (s) {
            is Step.Runtime -> Triple(s.feature.title, s.feature.why + "\n\nAndroid will ask for: " +
                s.permissions.map { LinkPermissions.label(it) }.distinct().joinToString(", ") + ".", "Continue")
            is Step.Special -> Triple(s.feature.title, s.feature.why + "\n\nThis needs " +
                LinkPermissions.label(s.access) + ", which you turn on in system settings.", "Open settings")
        }
        AlertDialog(
            onDismissRequest = { step = null },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                TextButton({
                    when (s) {
                        is Step.Runtime -> requestPermissions.launch(s.permissions.toTypedArray())
                        is Step.Special -> { step = null; context.startActivity(LinkPermissions.settingsIntent(context, s.access)) }
                    }
                }) { Text(action) }
            },
            dismissButton = { TextButton({ step = null }) { Text("Not now") } },
        )
    }
    if (enterLink) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { enterLink = false },
            title = { Text("Pairing link") },
            text = {
                androidx.compose.material3.OutlinedTextField(text, { text = it }, singleLine = true,
                    placeholder = { Text("edexlink://pair?…") })
            },
            confirmButton = {
                TextButton({
                    enterLink = false
                    val o = PairOffer.parse(text)
                    if (o == null) message = "That isn't an eDEX Link pairing link."
                    else { settings.setOffer(o); message = "Laptop found. Pairing will finish once eDEX Link's protocol v1 is in this build." }
                }) { Text("Use") }
            },
            dismissButton = { TextButton({ enterLink = false }) { Text("Cancel") } },
        )
    }
    message?.let { m ->
        AlertDialog(onDismissRequest = { message = null }, text = { Text(m) },
            confirmButton = { TextButton({ message = null }) { Text("OK") } })
    }

    val available = remember(refresh) { LinkPermissions.available(context) }
    PreferenceScreen(title = "eDEX Link") {
        item {
            PreferenceCategory(title = "Laptop") {
                @Suppress("UNUSED_VARIABLE") val r = refresh
                Preference(
                    title = if (offer == null) "Not paired" else "Laptop found (pairing pending)",
                    summary = offer?.let { o ->
                        listOfNotNull(
                            o.hosts.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { "$it:${o.port}" },
                            o.bt?.let { "Bluetooth $it" },
                            o.relay?.let { "relay" },
                        ).joinToString(" · ") + "\nPairing, the connection and status arrive with eDEX Link protocol v1."
                    } ?: "On the laptop, open eDEX → PHONE → Pair, then scan the code shown there.",
                )
                Preference(
                    title = "Scan pairing code",
                    summary = "Uses the camera once; nothing is uploaded",
                    onClick = {
                        scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setPrompt("Scan the eDEX Link code on your laptop").setBeepEnabled(false).setOrientationLocked(false))
                    },
                )
                Preference(
                    title = "Enter pairing link",
                    summary = "If the camera can't read the code, copy the edexlink:// link from eDEX instead",
                    onClick = { enterLink = true },
                )
                if (offer != null) {
                    Preference(
                        title = "Associate laptop (Bluetooth)",
                        summary = if (!LinkCompanion.supported(context)) "This phone has no companion device support"
                        else LinkCompanion.associations(context).takeIf { it.isNotEmpty() }?.let { "Associated: " + it.joinToString() }
                            ?: "Lets Android wake eDEX Link when the laptop is in range",
                        onClick = {
                            LinkCompanion.associate(activity, offer?.bt,
                                onChooser = { companionDialog.launch(IntentSenderRequest.Builder(it).build()) },
                                onResult = { _, err -> message = err ?: "Laptop associated." })
                        },
                    )
                    Preference(
                        title = "Forget laptop",
                        onClick = { settings.setOffer(null); LinkCompanion.disassociateAll(context); LinkService.stop(context); refresh++ },
                    )
                }
            }
        }
        item {
            PreferenceCategory(title = "Features") {
                @Suppress("UNUSED_VARIABLE") val r = refresh
                for (f in available) {
                    val on = f in features
                    val ready = LinkPermissions.ready(context, f)
                    val missing = LinkPermissions.missingPermissions(context, f).map { LinkPermissions.label(it) }.distinct() +
                        LinkPermissions.missingSpecial(context, f).map { LinkPermissions.label(it) }
                    SwitchPreference(
                        title = f.title,
                        summary = if (on && !ready) "Needs: " + missing.joinToString(", ") + " (tap to grant)" else f.why,
                        value = on,
                        onValueChanged = { v ->
                            settings.setEnabled(f, v)
                            if (v) step = nextStep(context, f)
                        },
                    )
                    if (on && !ready) Preference(title = "Grant for ${f.title}", onClick = { step = nextStep(context, f) })
                }
            }
        }
        item {
            PreferenceCategory(title = "Connection service") {
                Preference(
                    title = if (running) "Running" else "Stopped",
                    summary = serviceError?.let { "Couldn't start: $it" }
                        ?: "Runs only while paired once pairing exists. Start it here to test the persistent notification.",
                    onClick = { if (running) LinkService.stop(context) else LinkService.start(context) },
                )
            }
        }
        item {
            PreferenceCategory(title = "Advanced: transports") {
                for (t in LinkSettings.Transport.entries) {
                    SwitchPreference(
                        title = t.label,
                        summary = if (t in disabled) "Off" else "On (chosen automatically)",
                        value = t !in disabled,
                        onValueChanged = { settings.setTransportDisabled(t, !it) },
                    )
                }
            }
        }
    }
}
