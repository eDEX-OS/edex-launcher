// SPDX-License-Identifier: AGPL-3.0-or-later
// Is Termux installed, new enough, from which signing family, and is Termux:X11 there?
package dev.nullsect0r.edex.linux

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.security.MessageDigest

/**
 * Who signed a Termux-family APK. Termux builds from different sources are signed with different keys, so the
 * apps and their plugins can't be mixed (Android refuses updates across keys, and plugins that share Termux's
 * user id must match it).
 *
 * Certificate SHA-256 digests, as published by Termux itself in termux-app
 * `termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java`
 * (`APK_RELEASE_*_SIGNING_CERTIFICATE_SHA256_DIGEST`, https://github.com/termux/termux-app, commit e61a5bec):
 * - F-Droid:      228FB2CFE90831C1499EC3CCAF61E96E8E1CE70766B9474672CE427334D41C42
 * - GitHub:       B6DA01480EEFD5FBF2CD3771B8D1021EC791304BDD6C4BF41D3FAABAD48EE5E1 (also re-checked here with
 *   `keytool -list -v` on termux-app's `app/testkey_untrusted.jks`; termux-x11 signs its nightlies with the same
 *   `lorie-app/testkey_untrusted.jks`, same digest)
 * - Google Play:  738F0A30A04D3C8A1BE304AF18D0779BCF3EA88FB60808F657A3521861C2EBF9
 * - Termux Devs:  F7A038EB551F1BE8FDF388686B784ABAB4552A5D82DF423E3D8F1B5CBE1C69AE (builds by the Termux maintainers)
 */
enum class SigningFamily(val digest: String?, val label: String) {
    FDROID("228FB2CFE90831C1499EC3CCAF61E96E8E1CE70766B9474672CE427334D41C42", "F-Droid"),
    GITHUB("B6DA01480EEFD5FBF2CD3771B8D1021EC791304BDD6C4BF41D3FAABAD48EE5E1", "GitHub"),
    GOOGLE_PLAY("738F0A30A04D3C8A1BE304AF18D0779BCF3EA88FB60808F657A3521861C2EBF9", "Google Play"),
    TERMUX_DEVS("F7A038EB551F1BE8FDF388686B784ABAB4552A5D82DF423E3D8F1B5CBE1C69AE", "Termux devs"),
    UNKNOWN(null, "unknown signer");

    /** The Play Store Termux is a separate, restricted line that lags behind and can't use the GitHub-only plugins. */
    val recommended: Boolean get() = this == FDROID || this == GITHUB || this == TERMUX_DEVS

    companion object {
        /** Classifies a set of signer digests (hex, any case, with or without ':' separators). */
        fun classify(digests: Collection<String>): SigningFamily {
            val normal = digests.map(::normalizeDigest).toSet()
            return entries.firstOrNull { it.digest != null && it.digest in normal } ?: UNKNOWN
        }

        fun normalizeDigest(digest: String): String = digest.replace(":", "").replace(" ", "").uppercase()
    }
}

/** Semantic-ish version helpers (Termux uses SemVer; Play builds use names like "googleplay.2024.01.10"). */
object TermuxVersion {
    /** null when [name] doesn't start with `major.minor[.patch]`. */
    fun parse(name: String?): List<Int>? {
        val m = Regex("""^v?(\d+)\.(\d+)(?:\.(\d+))?""").find(name?.trim() ?: return null) ?: return null
        return listOf(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toIntOrNull() ?: 0)
    }

    /** By name when it parses, else by version code (Termux's code is 118 for 0.118.x). */
    fun atLeast(name: String?, code: Long, min: String = Termux.MIN_VERSION, minCode: Long = Termux.MIN_VERSION_CODE): Boolean {
        val v = parse(name)
        val m = parse(min) ?: return true
        if (v == null) return code >= minCode
        for (i in 0..2) if (v[i] != m[i]) return v[i] > m[i]
        return true
    }
}

data class AppPresence(
    val installed: Boolean,
    val versionName: String? = null,
    val versionCode: Long = 0,
    val family: SigningFamily = SigningFamily.UNKNOWN,
)

data class TermuxStatus(
    /** The app declares RUN_COMMAND and the package queries (default/fdroid flavours, not Play). */
    val supported: Boolean,
    val termux: AppPresence,
    val x11: AppPresence,
    val pixelTerminal: Boolean,
    val permissionGranted: Boolean,
) {
    val termuxNewEnough: Boolean get() = termux.installed && TermuxVersion.atLeast(termux.versionName, termux.versionCode)
    /** Termux:X11's nightly is GitHub-signed; with a GitHub Termux too, its shared-uid variant works. Mixed is fine for the normal variant. */
    val familiesMatch: Boolean get() = !x11.installed || !termux.installed || x11.family == termux.family
    /** Everything the launcher itself can check before talking to Termux. */
    val readyForCommands: Boolean get() = supported && termuxNewEnough && permissionGranted
}

object TermuxDetector {
    fun status(context: Context): TermuxStatus {
        val pm = context.packageManager
        return TermuxStatus(
            supported = declaresRunCommand(context),
            termux = presence(pm, Termux.PACKAGE),
            x11 = presence(pm, TermuxX11.PACKAGE),
            pixelTerminal = presence(pm, PixelTerminal.PACKAGE).installed,
            permissionGranted = ContextCompat.checkSelfPermission(context, Termux.PERMISSION_RUN_COMMAND) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    /** False in the Play build, whose manifest has neither the permission nor the <queries>. */
    fun declaresRunCommand(context: Context): Boolean = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        info.requestedPermissions?.contains(Termux.PERMISSION_RUN_COMMAND) == true
    }.getOrDefault(false)

    fun presence(pm: PackageManager, pkg: String): AppPresence {
        val info = runCatching { packageInfo(pm, pkg) }.getOrNull() ?: return AppPresence(false)
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return AppPresence(true, info.versionName, code, SigningFamily.classify(signerDigests(info)))
    }

    @Suppress("DEPRECATION")
    private fun packageInfo(pm: PackageManager, pkg: String): PackageInfo =
        if (Build.VERSION.SDK_INT >= 28) pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        else pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): List<String> {
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val s = info.signingInfo ?: return emptyList()
            if (s.hasMultipleSigners()) s.apkContentsSigners else s.signingCertificateHistory
        } else info.signatures
        return sigs.orEmpty().map { sha256(it.toByteArray()) }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02X".format(it) }
}
