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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
import dev.nullsect0r.edex.link.net.BtLink
import dev.nullsect0r.edex.link.net.LinkStore
import dev.nullsect0r.edex.link.net.Peer
import dev.nullsect0r.edex.link.proto.PairUri as PairOffer
import dev.nullsect0r.edex.link.SpecialAccess

@kotlinx.serialization.Serializable
data object LinkSettingsRoute : androidx.navigation3.runtime.NavKey

/** SettingsActivity route name, used by the connection notification. */
const val LINK_ROUTE = "edex_link"

/**
 * One step of the permissions flow for a feature. [fromToggle]: the user just switched the feature on, so it's
 * switched back off if they decline what it needs. [startService]: start the connection service once done.
 */
private sealed interface Step {
    val feature: LinkFeature
    val fromToggle: Boolean
    val startService: Boolean
    data class Runtime(override val feature: LinkFeature, val permissions: List<String>,
        override val fromToggle: Boolean, override val startService: Boolean) : Step
    data class Special(override val feature: LinkFeature, val access: SpecialAccess,
        override val fromToggle: Boolean, override val startService: Boolean) : Step
}

/** [withOptional]: when the feature is turned on, its optional permissions are asked once along with the rest. */
private fun nextStep(context: Context, feature: LinkFeature, withOptional: Boolean = false,
                     fromToggle: Boolean = false, startService: Boolean = false): Step? {
    val optional = if (withOptional) LinkPermissions.missingOptional(context, feature) else emptyList()
    (LinkPermissions.missingPermissions(context, feature) + optional).takeIf { it.isNotEmpty() }
        ?.let { return Step.Runtime(feature, it, fromToggle, startService) }
    LinkPermissions.missingSpecial(context, feature).firstOrNull()?.let { return Step.Special(feature, it, fromToggle, startService) }
    return null
}

/** "A", "A and B", "A, B and C". */
private fun andList(items: List<String>) =
    if (items.size <= 1) items.joinToString() else items.dropLast(1).joinToString(", ") + " and " + items.last()

/** Companion-device and Bluetooth state for the Bluetooth row (binder calls, so read off the main thread). */
private data class BtInfo(val supported: Boolean = false, val associated: Boolean = false, val bonded: Boolean = false)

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
    var messageAction by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var enterLink by remember { mutableStateOf(false) }
    var pickApps by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // Opening the store reads SQLite: not on the main thread.
    val store by produceState<LinkStore?>(null) { value = withContext(Dispatchers.IO) { LinkStore.get(context) } }
    val peer by (store?.peer ?: remember { MutableStateFlow<Peer?>(null) }).collectAsState()
    val linkState by dev.nullsect0r.edex.link.LinkRuntime.state.collectAsState()
    var pairing by remember { mutableStateOf<String?>(null) } // null = idle; "" = connecting; else SAS
    var pairingLink by remember { mutableStateOf("") }
    var pairingName by remember { mutableStateOf("") }
    var pairingConfirmed by remember { mutableStateOf(false) }
    var pairJob by remember { mutableStateOf<Job?>(null) }
    var phoneConfirm by remember { mutableStateOf(CompletableDeferred<Unit>()) }
    var confirmUnpair by remember { mutableStateOf(false) }
    // Bumped on resume so permission states re-read after the user comes back from system settings.
    var refresh by remember { mutableIntStateOf(0) }
    // A special-access step whose system settings page is open: checked when the user comes back.
    var pendingSpecial by remember { mutableStateOf<Step?>(null) }

    fun say(text: String?, action: Pair<String, () -> Unit>? = null) { message = text; messageAction = action }
    // The pairing was reset behind the user's back (link key lost): say so once.
    LaunchedEffect(Unit) { settings.takeResetReason()?.let { say(it) } }

    /** The laptop's BT address: from the QR code, else from its link.candidates. */
    fun btAddressOf(o: PairOffer?): String? = o?.bt ?: peer?.candidates?.let { c -> Regex("\"addr\":\"([^\"]+)\"").find(c)?.groupValues?.get(1) }
    val btAddr = btAddressOf(offer)
    val bt by produceState(BtInfo(), refresh, btAddr, message, peer) {
        value = withContext(Dispatchers.IO) {
            BtInfo(
                supported = LinkCompanion.supported(context),
                associated = runCatching { LinkCompanion.associations(context).isNotEmpty() }.getOrDefault(false),
                bonded = btAddr != null && runCatching { BtLink.bonded(context, btAddr) }.getOrDefault(false),
            )
        }
    }

    /** Starts the OS Bluetooth bond if needed; returns what to tell the user about it ("" when nothing to say). */
    fun bondStep(addr: String?): String = when {
        addr == null || runCatching { BtLink.bonded(context, addr) }.getOrDefault(false) -> ""
        runCatching { BtLink.bond(context, addr) }.getOrDefault(false) ->
            // With a Bluetooth link already up, Android may finish the bond on its own (no code shown).
            "If Android shows a 6-digit code, check that the laptop shows the same code, then confirm on both."
        else -> "Bluetooth pairing couldn't start. Make sure Bluetooth is on and the laptop is nearby, then tap Bluetooth again."
    }

    // Set while the companion dialog is open: bond once it's confirmed.
    var pendingBond by remember { mutableStateOf<String?>(null) }
    val companionDialog = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val addr = pendingBond
        pendingBond = null
        if (r.resultCode == Activity.RESULT_OK) say(("Done. eDEX Link now reconnects on its own when the laptop is nearby. " + bondStep(addr)).trim())
        else say("Not set up. You can do it later with Bluetooth below.")
        refresh++
    }

    /**
     * The "Bluetooth" setup: the CompanionDeviceManager association (system dialog; lets Android wake eDEX Link
     * when the laptop is near), then the OS Bluetooth bond with the laptop's address.
     */
    fun bluetoothSetup() {
        val addr = btAddressOf(offer)
        when {
            !BtLink.permitted(context) -> say("Allow Nearby devices first.", "Allow" to { step = nextStep(context, LinkFeature.Connection) })
            LinkCompanion.supported(context) && runCatching { LinkCompanion.associations(context).isEmpty() }.getOrDefault(true) -> {
                pendingBond = addr
                LinkCompanion.associate(activity, addr,
                    onChooser = { companionDialog.launch(IntentSenderRequest.Builder(it).build()) },
                    onResult = { _, err ->
                        // Success also comes back through companionDialog, which does the bond.
                        if (err != null) {
                            pendingBond = null
                            android.util.Log.w("EdexLink", "association failed: $err")
                            say("Couldn't set up Bluetooth. Make sure Bluetooth is on and the laptop is nearby, then try again.")
                        }
                    })
            }
            addr == null -> say("The laptop hasn't sent its Bluetooth address yet. Connect once over Wi-Fi, Tailscale or the relay, then try again.")
            else -> say(bondStep(addr).ifEmpty { "Bluetooth is already set up." })
        }
        refresh++
    }

    fun cancelPairing() {
        pairJob?.cancel() // closes the connection; LinkPairing tells the laptop to forget us if it had accepted
        pairJob = null
        pairing = null
    }

    fun startPairing(o: PairOffer) {
        val confirm = CompletableDeferred<Unit>()
        phoneConfirm = confirm
        pairingConfirmed = false
        pairingName = o.name
        pairingLink = ""
        pairing = ""
        pairJob = scope.launch {
            val self = coroutineContext[Job]
            try {
                val name = dev.nullsect0r.edex.link.net.LinkPairing.pair(context, o, confirm) { link, sas ->
                    if (self?.isActive == true) { pairingLink = link; pairing = sas }
                }
                settings.setOffer(null)
                // Nothing flows to the laptop before this: the pairing is only saved once confirmed on the phone.
                runCatching { LinkService.start(context) }
                val text = "Paired with $name."
                if (o.bt != null || LinkCompanion.supported(context))
                    say("$text One more step: let eDEX Link reconnect on its own when the laptop is nearby.", "Set up" to { bluetoothSetup() })
                else say(text)
            } catch (e: CancellationException) {
                throw e
            } catch (e: dev.nullsect0r.edex.link.net.PairingException) {
                say(e.message)
            } catch (e: Exception) {
                android.util.Log.w("EdexLink", "pairing failed", e)
                say("Pairing didn't work. Show a new code on the laptop and try again.")
            } finally {
                if (pairJob === self) { pairJob = null; pairing = null }
            }
        }
    }

    /** True when [f] still lacks something it can't work without (the battery exemption only helps). */
    fun blocked(f: LinkFeature) = LinkPermissions.missingPermissions(context, f).isNotEmpty() ||
        LinkPermissions.missingSpecial(context, f).any { it != SpecialAccess.BatteryOptimization }

    /** The flow for [s]'s feature ended (done, declined or "Not now"). */
    fun endFlow(s: Step) {
        refresh++
        if (s.fromToggle && blocked(s.feature)) settings.setEnabled(s.feature, false)
        if (s.startService && LinkPermissions.missingPermissions(context, LinkFeature.Connection).isEmpty())
            runCatching { LinkService.start(context) }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refresh++
        pendingSpecial?.let { pendingSpecial = null; endFlow(it) }
    }

    val requestPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val s = step ?: return@rememberLauncherForActivityResult
        refresh++
        // Declined something it needs: stop here (switched back off if it was just turned on).
        step = if (s is Step.Runtime && LinkPermissions.missingPermissions(context, s.feature).isNotEmpty()) null
            else nextStep(context, s.feature, fromToggle = s.fromToggle, startService = s.startService)
        if (step == null) endFlow(s)
    }
    val scan = rememberLauncherForActivityResult(ScanContract()) { r ->
        val text = r.contents ?: return@rememberLauncherForActivityResult
        val o = PairOffer.parse(text)
        if (o == null) say("That isn't an eDEX Link pairing code.")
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
            onDismissRequest = { step = null; endFlow(s) },
            title = { Text(title) },
            text = { Text(body) },
            confirmButton = {
                TextButton({
                    when (s) {
                        is Step.Runtime -> requestPermissions.launch(s.permissions.toTypedArray())
                        is Step.Special -> { step = null; pendingSpecial = s; LinkPermissions.openSettings(context, s.access) }
                    }
                }) { Text(action) }
            },
            dismissButton = { TextButton({ step = null; endFlow(s) }) { Text("Not now") } },
        )
    }
    pairing?.let { sas ->
        AlertDialog(
            onDismissRequest = {}, // only the buttons: a stray tap mustn't drop a pairing in progress
            title = {
                Text(when {
                    sas.isEmpty() -> "Connecting to the laptop…"
                    pairingConfirmed -> "Confirm on the laptop"
                    else -> "Pair with $pairingName?"
                })
            },
            text = {
                if (sas.isEmpty()) Text("This can take up to a minute.")
                else Column {
                    Text(if (pairingConfirmed) "Now confirm on the laptop too. It shows the same number:"
                        else "Your laptop must show this number. Continue only if it does.")
                    Text(sas.chunked(3).joinToString(" "), style = MaterialTheme.typography.displaySmall,
                        modifier = Modifier.padding(top = 16.dp).semantics {
                            liveRegion = LiveRegionMode.Assertive
                            contentDescription = sas.toList().joinToString(" ")
                        })
                    Text("via " + LinkService.label(pairingLink), style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = {
                if (sas.isNotEmpty() && !pairingConfirmed) TextButton({ pairingConfirmed = true; phoneConfirm.complete(Unit) }) { Text("Continue") }
            },
            dismissButton = { TextButton({ cancelPairing() }) { Text("Cancel") } },
        )
    }
    if (confirmUnpair) AlertDialog(
        onDismissRequest = { confirmUnpair = false },
        title = { Text("Unpair laptop?") },
        text = { Text("eDEX Link stops and the laptop forgets this phone. To use it again, pair with a new code from the laptop.") },
        confirmButton = { androidx.compose.material3.Button({ confirmUnpair = false }) { Text("Cancel") } },
        dismissButton = {
            TextButton({
                confirmUnpair = false
                // Telling the laptop can take up to ~10 s when it's out of reach: say what's going on meanwhile.
                say("Unpairing… telling the laptop first.")
                scope.launch {
                    dev.nullsect0r.edex.link.LinkRuntime.unpair(context)
                    say("Unpaired. To use eDEX Link again, scan a new code.")
                }
            }) { Text("Unpair", color = MaterialTheme.colorScheme.error) }
        },
    )
    if (pickApps) {
        val blocked by settings.blockedApps.collectAsState()
        val allowed by settings.allowedApps.collectAsState()
        val mode by settings.notifMode.collectAsState()
        // Package manager queries for every installed app: off the main thread.
        val apps by produceState<List<Pair<String, String>>?>(null) {
            value = withContext(Dispatchers.IO) { notifyingApps(context, settings.seenApps) }
        }
        AlertDialog(
            onDismissRequest = { pickApps = false },
            title = { Text("Notifications on the laptop") },
            text = {
                Column {
                    for (m in dev.nullsect0r.edex.link.NotifMode.entries) androidx.compose.foundation.layout.Row(
                        Modifier.fillMaxWidth().selectable(mode == m, role = Role.RadioButton) { settings.setNotifMode(m) }
                            .padding(vertical = 2.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        androidx.compose.material3.RadioButton(mode == m, null)
                        Text(m.label, style = MaterialTheme.typography.bodyMedium)
                    }
                    val list = apps
                    if (list == null) Text("Loading apps…", modifier = Modifier.padding(top = 16.dp))
                    else androidx.compose.foundation.lazy.LazyColumn(Modifier.height(380.dp).padding(top = 8.dp)) {
                        items(list.size) { i ->
                            val (pkg, label) = list[i]
                            val on = dev.nullsect0r.edex.link.NotifFilter.mirrored(pkg, mode, blocked, allowed)
                            // One focus stop per app: its name, a switch role and the on/off state.
                            androidx.compose.foundation.layout.Row(
                                Modifier.fillMaxWidth().toggleable(on, role = Role.Switch) { settings.setAppMirrored(pkg, it) }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            ) {
                                Text(label, modifier = Modifier.weight(1f))
                                androidx.compose.material3.Switch(on, null)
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
                    if (o == null) say("That isn't an eDEX Link pairing link.")
                    else { settings.setOffer(o); startPairing(o) }
                }) { Text("Pair") }
            },
            dismissButton = { TextButton({ enterLink = false }) { Text("Cancel") } },
        )
    }
    message?.let { m ->
        val action = messageAction
        AlertDialog(onDismissRequest = { say(null) }, text = { Text(m) },
            confirmButton = {
                if (action == null) TextButton({ say(null) }) { Text("OK") }
                else TextButton({ say(null); action.second() }) { Text(action.first) }
            },
            dismissButton = if (action == null) null else { { TextButton({ say(null) }) { Text("Not now") } } })
    }

    val available = remember(refresh) { LinkPermissions.available(context) }
    // What each feature still lacks (labels), re-read on resume and when features change.
    val missing = remember(refresh, available, features) {
        available.associateWith { f ->
            LinkPermissions.missingPermissions(context, f).map { LinkPermissions.label(it) }.distinct() +
                LinkPermissions.missingSpecial(context, f).map { LinkPermissions.label(it) }
        }
    }
    PreferenceScreen(title = "eDEX Link") {
        item {
            PreferenceCategory(title = "Laptop") {
                val p = peer
                val laptopLine = when {
                    store == null -> "…"
                    p == null -> "Not paired"
                    linkState is dev.nullsect0r.edex.link.net.LinkState.Connected ->
                        "${p.name} · connected via " + LinkService.label((linkState as dev.nullsect0r.edex.link.net.LinkState.Connected).active)
                    linkState is dev.nullsect0r.edex.link.net.LinkState.Connecting ->
                        "${p.name} · connecting (" + LinkService.label((linkState as dev.nullsect0r.edex.link.net.LinkState.Connecting).link) + ")"
                    else -> "${p.name} · offline"
                }
                val laptopSummary = when {
                    store == null -> null
                    p == null -> "On the laptop, open eDEX → PHONE → Pair, then scan the code shown there."
                    else -> (linkState as? dev.nullsect0r.edex.link.net.LinkState.Connected)?.links?.takeIf { it.size > 1 }
                        ?.let { "Links: " + it.joinToString { l -> LinkService.label(l) } }
                        ?: if (running) "Reconnects on its own over Wi-Fi, Tailscale or the relay" else "Connection service stopped"
                }
                // Status only (no click action); connection changes are announced politely.
                Preference(
                    title = { Text(laptopLine, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) },
                    summary = if (laptopSummary != null) { { Text(laptopSummary) } } else null,
                )
                if (store != null && p == null) Preference(
                    title = "Scan pairing code",
                    summary = "Uses the camera once; nothing is uploaded",
                    onClick = {
                        scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setPrompt("Scan the eDEX Link code on your laptop").setBeepEnabled(false).setOrientationLocked(false))
                    },
                )
                if (store != null && p == null) Preference(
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
                        title = "Bluetooth",
                        summary = when {
                            bt.associated && bt.bonded -> "Set up. eDEX Link reconnects on its own when the laptop is nearby"
                            !bt.supported && bt.bonded -> "This phone can't do this. eDEX Link still works, you just start it yourself."
                            !bt.supported -> "Lets eDEX Link use Bluetooth when Wi-Fi isn't there"
                            else -> "Lets eDEX Link reconnect on its own when the laptop is nearby, and use Bluetooth when Wi-Fi isn't there"
                        },
                        onClick = { bluetoothSetup() },
                    )
                    Preference(title = "Unpair laptop", onClick = { confirmUnpair = true })
                }
            }
        }
        item {
            PreferenceCategory(title = "Features") {
                for (f in available) {
                    val on = f in features
                    val lacks = missing[f].orEmpty()
                    SwitchPreference(
                        title = f.title,
                        summary = if (on && lacks.isNotEmpty()) "Needs ${andList(lacks)}. Use Allow access below." else f.why,
                        value = on,
                        onValueChanged = { v ->
                            settings.setEnabled(f, v)
                            if (v) step = nextStep(context, f, withOptional = true, fromToggle = true)
                        },
                    )
                    if (on && lacks.isNotEmpty()) Preference(title = "Allow access", onClick = { step = nextStep(context, f) })
                    if (f == LinkFeature.Notifications && on) Preference(
                        title = "Choose apps",
                        summary = if (settings.notifMode.collectAsState().value == dev.nullsect0r.edex.link.NotifMode.OnlyAllowed)
                            "Only the apps you turn on here show on the laptop" else "Every app's notifications show on the laptop unless you turn the app off here",
                        onClick = { pickApps = true },
                    )
                    if (f == LinkFeature.Notifications && on) SwitchPreference(
                        title = "Include private notifications",
                        summary = "Also show notifications apps mark as secret, and work-profile notifications, on the laptop",
                        value = settings.mirrorPrivate.collectAsState().value,
                        onValueChanged = { settings.setMirrorPrivate(it) },
                    )
                }
            }
        }
        item {
            PreferenceCategory(title = "Connection service") {
                SwitchPreference(
                    title = if (running) "Running" else "Stopped",
                    summary = when {
                        running -> "Tap to stop."
                        serviceError != null -> "Couldn't start. Turn on Connection under Features and allow what it asks for, then tap here to try again."
                        else -> "Tap to start."
                    },
                    value = running,
                    onValueChanged = { v ->
                        if (!v) LinkService.stop(context)
                        else {
                            val wasOff = LinkFeature.Connection !in features
                            if (wasOff) settings.setEnabled(LinkFeature.Connection, true)
                            step = nextStep(context, LinkFeature.Connection, fromToggle = wasOff, startService = true)
                            if (step == null) runCatching { LinkService.start(context) }
                        }
                    },
                )
            }
        }
        item {
            PreferenceCategory(title = "Advanced: connection types") {
                // Wi-Fi Direct only carries big transfers next to another link, so it doesn't count as a way to connect.
                val ways = LinkSettings.Transport.entries.filter { it != LinkSettings.Transport.WifiDirect && it !in disabled }
                for (t in LinkSettings.Transport.entries) {
                    SwitchPreference(
                        title = t.label,
                        summary = if (t == LinkSettings.Transport.WifiDirect && !dev.nullsect0r.edex.link.net.P2pLink.supported()) "Needs Android 13"
                            else if (t in disabled) "Off" else "On (chosen automatically)",
                        value = t !in disabled,
                        onValueChanged = { on ->
                            if (!on && ways == listOf(t)) say("eDEX Link needs at least one way to connect.")
                            else settings.setTransportDisabled(t, !on)
                        },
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
