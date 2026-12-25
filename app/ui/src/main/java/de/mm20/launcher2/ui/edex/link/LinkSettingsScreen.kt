// SPDX-License-Identifier: AGPL-3.0-or-later
// eDEX Link settings: pairing (QR + companion association), features with a per-feature permissions flow,
// permission status, the notification app list, the connection service and transport switches.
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
import androidx.compose.foundation.layout.height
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
import kotlinx.coroutines.launch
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

/** [withOptional]: when the feature is turned on, its optional permissions are asked once along with the rest. */
private fun nextStep(context: Context, feature: LinkFeature, withOptional: Boolean = false): Step? {
    val optional = if (withOptional) LinkPermissions.missingOptional(context, feature) else emptyList()
    (LinkPermissions.missingPermissions(context, feature) + optional).takeIf { it.isNotEmpty() }?.let { return Step.Runtime(feature, it) }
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
    var pickApps by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val store = remember { dev.nullsect0r.edex.link.net.LinkStore.get(context) }
    val peer by store.peer.collectAsState()
    val linkState by dev.nullsect0r.edex.link.LinkRuntime.state.collectAsState()
    var pairing by remember { mutableStateOf<String?>(null) } // null = idle; "" = connecting; else SAS
    var pairingLink by remember { mutableStateOf("") }
    var confirmUnpair by remember { mutableStateOf(false) }
    // Bumped on resume so permission states re-read after the user comes back from system settings.
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }

    /** The laptop's BT address: from the QR code, else from its link.candidates. */
    fun btAddressOf(o: PairOffer?): String? = o?.bt ?: store.peer.value?.candidates?.let { c -> Regex("\"addr\":\"([^\"]+)\"").find(c)?.groupValues?.get(1) }

    // Set while the companion dialog started right after pairing is open: bond once it's confirmed.
    var pendingBond by remember { mutableStateOf<String?>(null) }
    val companionDialog = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val addr = pendingBond
        pendingBond = null
        if (r.resultCode == Activity.RESULT_OK) {
            message = "Laptop associated."
            if (addr != null && !dev.nullsect0r.edex.link.net.BtLink.bonded(context, addr)) dev.nullsect0r.edex.link.net.BtLink.bond(context, addr)
            refresh++
        } else message = "Association cancelled."
    }

    /**
     * Right after pairing: the CompanionDeviceManager association (system dialog), then the BT bond, when the
     * laptop's BT address is known and Nearby devices is granted. Returns false when it can't run now.
     */
    fun associateNow(addr: String?): Boolean {
        if (addr == null || !LinkCompanion.supported(context) || !dev.nullsect0r.edex.link.net.BtLink.permitted(context)) return false
        if (LinkCompanion.associations(context).isNotEmpty()) return false
        pendingBond = addr
        LinkCompanion.associate(activity, addr,
            onChooser = { companionDialog.launch(IntentSenderRequest.Builder(it).build()) },
            onResult = { _, err ->
                pendingBond = null
                if (err != null) message = "Couldn't associate the laptop: $err (try Associate laptop later)."
                else if (!dev.nullsect0r.edex.link.net.BtLink.bonded(context, addr)) dev.nullsect0r.edex.link.net.BtLink.bond(context, addr)
            })
        return true
    }

    fun startPairing(o: PairOffer) {
        pairing = ""
        scope.launch {
            try {
                val name = dev.nullsect0r.edex.link.net.LinkPairing.pair(context, o) { link, sas ->
                    pairingLink = link; pairing = sas
                }
                settings.setOffer(null)
                LinkService.start(context)
                message = if (associateNow(btAddressOf(o))) "Paired with $name. Android now asks to let eDEX Link wake when the laptop is nearby."
                    else "Paired with $name. To let eDEX Link wake when the laptop is nearby, use Associate laptop (needs Nearby devices and the laptop's Bluetooth address)."
            } catch (e: dev.nullsect0r.edex.link.net.PairingException) {
                message = e.message
            } catch (e: Exception) {
                message = "Pairing failed: ${e.message}"
            } finally { pairing = null }
        }
    }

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
        else { settings.setOffer(o); startPairing(o) }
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
                        is Step.Special -> { step = null; LinkPermissions.openSettings(context, s.access) }
                    }
                }) { Text(action) }
            },
            dismissButton = { TextButton({ step = null }) { Text("Not now") } },
        )
    }
    pairing?.let { sas ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(if (sas.isEmpty()) "Connecting to the laptop…" else "Confirm on the laptop") },
            text = {
                if (sas.isEmpty()) Text("Looking for the laptop on Wi-Fi, Tailscale, then the relay.")
                else androidx.compose.foundation.layout.Column {
                    Text("Check that the laptop shows the same number, then confirm there.")
                    Text(sas.chunked(3).joinToString(" "), style = MaterialTheme.typography.displaySmall,
                        modifier = Modifier.padding(top = 16.dp))
                    Text("via " + LinkService.label(pairingLink), style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = {},
        )
    }
    if (confirmUnpair) AlertDialog(
        onDismissRequest = { confirmUnpair = false },
        title = { Text("Unpair laptop?") },
        text = { Text("eDEX Link stops, the laptop is told, and the keys, Bluetooth pairing and association are removed. Pair again with a new code.") },
        confirmButton = { androidx.compose.material3.Button({ confirmUnpair = false }) { Text("Cancel") } },
        dismissButton = {
            TextButton({
                confirmUnpair = false
                scope.launch { dev.nullsect0r.edex.link.LinkRuntime.unpair(context) }
            }) { Text("Unpair", color = MaterialTheme.colorScheme.error) }
        },
    )
    if (pickApps) {
        val blocked by settings.blockedApps.collectAsState()
        val allowed by settings.allowedApps.collectAsState()
        val mode by settings.notifMode.collectAsState()
        val apps = remember { notifyingApps(context, settings.seenApps) }
        AlertDialog(
            onDismissRequest = { pickApps = false },
            title = { Text("Notifications on the laptop") },
            text = {
                androidx.compose.foundation.layout.Column {
                    for (m in dev.nullsect0r.edex.link.NotifMode.entries) androidx.compose.foundation.layout.Row(
                        Modifier.padding(vertical = 2.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(mode == m, { settings.setNotifMode(m) })
                        Text(m.label, style = MaterialTheme.typography.bodyMedium)
                    }
                    androidx.compose.foundation.lazy.LazyColumn(Modifier.height(380.dp).padding(top = 8.dp)) {
                        items(apps.size) { i ->
                            val (pkg, label) = apps[i]
                            androidx.compose.foundation.layout.Row(
                                Modifier.padding(vertical = 4.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            ) {
                                Text(label, modifier = Modifier.weight(1f))
                                androidx.compose.material3.Switch(
                                    dev.nullsect0r.edex.link.NotifFilter.mirrored(pkg, mode, blocked, allowed),
                                    { settings.setAppMirrored(pkg, it) })
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton({ pickApps = false }) { Text("Done") } },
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
                    else { settings.setOffer(o); startPairing(o) }
                }) { Text("Pair") }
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
                val p = peer
                Preference(
                    title = when {
                        p == null -> "Not paired"
                        linkState is dev.nullsect0r.edex.link.net.LinkState.Connected ->
                            "${p.name} · connected via " + LinkService.label((linkState as dev.nullsect0r.edex.link.net.LinkState.Connected).active)
                        linkState is dev.nullsect0r.edex.link.net.LinkState.Connecting ->
                            "${p.name} · connecting (" + LinkService.label((linkState as dev.nullsect0r.edex.link.net.LinkState.Connecting).link) + ")"
                        else -> "${p.name} · offline"
                    },
                    summary = if (p == null) "On the laptop, open eDEX → PHONE → Pair, then scan the code shown there."
                    else (linkState as? dev.nullsect0r.edex.link.net.LinkState.Connected)?.links?.takeIf { it.size > 1 }
                        ?.let { "Links: " + it.joinToString { l -> LinkService.label(l) } }
                        ?: if (running) "Reconnects on its own over Wi-Fi, Tailscale or the relay" else "Connection service stopped",
                )
                if (p == null) Preference(
                    title = "Scan pairing code",
                    summary = "Uses the camera once; nothing is uploaded",
                    onClick = {
                        scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setPrompt("Scan the eDEX Link code on your laptop").setBeepEnabled(false).setOrientationLocked(false))
                    },
                )
                if (p == null) Preference(
                    title = "Enter pairing link",
                    summary = "If the camera can't read the code, copy the edexlink:// link from eDEX instead",
                    onClick = { enterLink = true },
                )
                if (p != null && linkState is dev.nullsect0r.edex.link.net.LinkState.Connected) {
                    val find = dev.nullsect0r.edex.link.LinkRuntime.features?.find
                    val laptopRinging by (find?.laptopRinging ?: kotlinx.coroutines.flow.MutableStateFlow(false)).collectAsState()
                    Preference(title = if (laptopRinging) "Stop the laptop ringing" else "Ring the laptop",
                        summary = if (laptopRinging) "The laptop is ringing" else "Plays a sound on the laptop to find it",
                        onClick = { find?.toggleLaptopRing() })
                    Preference(title = "Send clipboard to the laptop",
                        onClick = { context.startActivity(android.content.Intent(context, dev.nullsect0r.edex.link.SendClipboardActivity::class.java)) })
                    Preference(title = "Send files to the laptop", summary = "Also from the \"Send to laptop\" quick-settings tile",
                        onClick = { context.startActivity(android.content.Intent(context, dev.nullsect0r.edex.link.SendFileActivity::class.java)) })
                }
                if (p != null) {
                    Preference(
                        title = "Associate laptop (Bluetooth)",
                        summary = if (!LinkCompanion.supported(context)) "This phone has no companion device support"
                        else LinkCompanion.associations(context).takeIf { it.isNotEmpty() }?.let { "Associated: " + it.joinToString() }
                            ?: "Lets Android wake eDEX Link when the laptop is in range",
                        onClick = {
                            val addr = btAddressOf(offer)
                            pendingBond = addr
                            LinkCompanion.associate(activity, addr,
                                onChooser = { companionDialog.launch(IntentSenderRequest.Builder(it).build()) },
                                onResult = { _, err ->
                                    pendingBond = null
                                    message = err ?: "Laptop associated."
                                    if (err == null && addr != null) dev.nullsect0r.edex.link.net.BtLink.bond(context, addr)
                                })
                        },
                    )
                    val btAddr = offer?.bt ?: p.candidates?.let { c -> Regex("\"addr\":\"([^\"]+)\"").find(c)?.groupValues?.get(1) }
                    val btBonded = remember(refresh, btAddr, message) { btAddr != null && dev.nullsect0r.edex.link.net.BtLink.bonded(context, btAddr) }
                    Preference(
                        title = "Pair over Bluetooth",
                        summary = when {
                            btAddr == null -> "Available once the laptop has sent its Bluetooth address (connect once first)"
                            btBonded -> "Paired over Bluetooth"
                            else -> "Lets eDEX Link use Bluetooth when Wi-Fi isn't there. Both screens show the same code"
                        },
                        onClick = {
                            message = when {
                                btAddr == null -> "The laptop hasn't sent its Bluetooth address yet. Connect once over Wi-Fi, Tailscale or the relay, then try again."
                                btBonded -> "Already paired with the laptop over Bluetooth."
                                !dev.nullsect0r.edex.link.net.BtLink.permitted(context) -> "Allow Nearby devices first (Grant for Connection)."
                                dev.nullsect0r.edex.link.net.BtLink.bond(context, btAddr) ->
                                    "Android now shows a 6-digit code. Check that the laptop shows the same code (eDEX notification, or Settings → Bluetooth), then confirm on both."
                                else -> "Bluetooth pairing couldn't start. Make sure Bluetooth is on and the laptop is nearby."
                            }
                        },
                    )
                    Preference(title = "Unpair laptop", onClick = { confirmUnpair = true })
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
                            if (v) step = nextStep(context, f, withOptional = true)
                        },
                    )
                    if (on && !ready) Preference(title = "Grant for ${f.title}", onClick = { step = nextStep(context, f) })
                    if (f == LinkFeature.Notifications && on) Preference(
                        title = "Choose apps",
                        summary = if (settings.notifMode.collectAsState().value == dev.nullsect0r.edex.link.NotifMode.OnlyAllowed)
                            "Only the apps you switch on are mirrored" else "Every app is mirrored unless you switch it off here",
                        onClick = { pickApps = true },
                    )
                }
            }
        }
        item {
            PreferenceCategory(title = "Connection service") {
                Preference(
                    title = if (running) "Running" else "Stopped",
                    summary = serviceError?.let { "Couldn't start: $it" }
                        ?: "Keeps the connection while paired, with a silent notification. Tap to start or stop.",
                    onClick = { if (running) LinkService.stop(context) else LinkService.start(context) },
                )
            }
        }
        item {
            PreferenceCategory(title = "Advanced: transports") {
                for (t in LinkSettings.Transport.entries) {
                    SwitchPreference(
                        title = t.label,
                        summary = if (t == LinkSettings.Transport.WifiDirect && !dev.nullsect0r.edex.link.net.P2pLink.supported()) "Needs Android 13"
                            else if (t in disabled) "Off" else "On (chosen automatically)",
                        value = t !in disabled,
                        onValueChanged = { settings.setTransportDisabled(t, !it) },
                    )
                }
            }
        }
    }
}

/**
 * Apps that can post notifications, not only ones with a launcher icon: launcher apps, apps that request
 * POST_NOTIFICATIONS, apps with a notification showing now, and apps eDEX Link has seen posting.
 */
private fun notifyingApps(context: Context, seen: Set<String>): List<Pair<String, String>> {
    val pm = context.packageManager
    val pkgs = linkedSetOf<String>()
    pm.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0)
        .forEach { pkgs += it.activityInfo.packageName }
    runCatching {
        pm.getInstalledPackages(android.content.pm.PackageManager.GET_PERMISSIONS)
            .filter { it.requestedPermissions?.contains("android.permission.POST_NOTIFICATIONS") == true }
            .forEach { pkgs += it.packageName }
    }
    de.mm20.launcher2.notifications.NotificationHooks.active().forEach { pkgs += it.packageName }
    pkgs += seen
    pkgs -= setOf(context.packageName, "android", "com.android.systemui")
    return pkgs.mapNotNull { p ->
        runCatching { p to pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() }.getOrNull()
    }.sortedBy { it.second.lowercase() }
}
