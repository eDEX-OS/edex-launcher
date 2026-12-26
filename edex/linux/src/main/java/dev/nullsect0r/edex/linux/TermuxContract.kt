// SPDX-License-Identifier: AGPL-3.0-or-later
// Names from the Termux and Termux:X11 sources, so the rest of the module never spells them out.
package dev.nullsect0r.edex.linux

/**
 * Termux app constants. Source: termux-app `termux-shared/.../termux/TermuxConstants.java`
 * (https://github.com/termux/termux-app, read at commit e61a5bec, 2026-12-20) and the RUN_COMMAND wiki
 * (https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent).
 */
object Termux {
    const val PACKAGE = "com.termux"
    const val RUN_COMMAND_SERVICE = "com.termux.app.RunCommandService"
    const val ACTION_RUN_COMMAND = "com.termux.RUN_COMMAND"
    /** protectionLevel="dangerous" in Termux's manifest: a runtime grant, possible only once Termux is installed. */
    const val PERMISSION_RUN_COMMAND = "com.termux.permission.RUN_COMMAND"

    const val EXTRA_COMMAND_PATH = "com.termux.RUN_COMMAND_PATH"
    const val EXTRA_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
    const val EXTRA_STDIN = "com.termux.RUN_COMMAND_STDIN"
    const val EXTRA_WORKDIR = "com.termux.RUN_COMMAND_WORKDIR"
    const val EXTRA_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
    const val EXTRA_COMMAND_LABEL = "com.termux.RUN_COMMAND_COMMAND_LABEL"
    const val EXTRA_PENDING_INTENT = "com.termux.RUN_COMMAND_PENDING_INTENT"

    /** The Bundle Termux puts into the result PendingIntent, and its keys. */
    const val EXTRA_PLUGIN_RESULT_BUNDLE = "result"
    const val RESULT_STDOUT = "stdout"
    const val RESULT_STDOUT_ORIGINAL_LENGTH = "stdout_original_length"
    const val RESULT_STDERR = "stderr"
    const val RESULT_STDERR_ORIGINAL_LENGTH = "stderr_original_length"
    const val RESULT_EXIT_CODE = "exitCode"
    const val RESULT_ERR = "err"
    const val RESULT_ERRMSG = "errmsg"

    /**
     * stdout + stderr in the result are truncated to DataUtils.TRANSACTION_SIZE_LIMIT_IN_BYTES (100 KB), each to
     * half of it when both are long. Pages of the app list stay well below that.
     */
    const val RESULT_SIZE_LIMIT = 100 * 1024

    /** First release with RUN_COMMAND result PendingIntents in their current form. */
    const val MIN_VERSION = "0.118.0"
    const val MIN_VERSION_CODE = 118L

    const val HOME = "/data/data/com.termux/files/home"
    const val PREFIX = "/data/data/com.termux/files/usr"
}

/**
 * Termux:X11 constants. Source: termux-x11 (https://github.com/termux/termux-x11, read at commit b86f2985,
 * 2026-12-26):
 * - `lorie/src/main/java/com/termux/x11/MainActivity.java` `relaunchAsTaggedIfNeeded()`: the window tag is NOT an
 *   extra; it is the launch Intent's *data*, either the host of a `termux-x11-window://<tag>` URI or a bare
 *   schemeless value. A tagged intent landing on the exported `.MainActivity` is relaunched as the non-exported
 *   `MainActivity$MainActivityTagged` (own task, freeform options).
 * - `MainActivity.ACTION_STOP = "com.termux.x11.ACTION_STOP"`, handled by `LorieApp.onBroadcastReceive()` which
 *   reads the tag from `CmdEntryPoint.EXTRA_DOCUMENT_TAG = "document_tag"` and calls `finishAffinity()` on that
 *   window. The receiver (`LorieApp$Receiver`) is exported; the README sends it with `-p com.termux.x11`.
 */
object TermuxX11 {
    const val PACKAGE = "com.termux.x11"
    const val MAIN_ACTIVITY = "com.termux.x11.MainActivity"
    const val WINDOW_URI_SCHEME = "termux-x11-window"
    const val ACTION_STOP = "com.termux.x11.ACTION_STOP"
    const val EXTRA_DOCUMENT_TAG = "document_tag"
}

/** Android's built-in Linux VM ("Terminal"); only its normal launcher intent is public. */
object PixelTerminal {
    const val PACKAGE = "com.android.virtualization.terminal"
}

/** Paths of our helper scripts inside Termux (installed by edex-linux-setup.sh). */
object EdexHelpers {
    const val BIN = "${Termux.HOME}/.edex/bin"
    const val RUN = "$BIN/edex-run"
    const val APPS = "$BIN/edex-apps"
    const val STOP = "$BIN/edex-stop"
    const val STATUS = "$BIN/edex-status"
    const val SETUP = "$BIN/edex-linux-setup"

    /** Where the setup script is published (raw file on the default branch of the public repo). */
    const val SETUP_URL =
        "https://raw.githubusercontent.com/eDEX-OS/edex-launcher/main/edex/linux/scripts/edex-linux-setup.sh"

    /** What the user pastes into Termux once (RUN_COMMAND only works after the script enables allow-external-apps). */
    const val SETUP_COMMAND = "curl -fsSL $SETUP_URL | bash"

    /** Optional modules the setup script understands (`edex-linux-setup --add <module>`). */
    val MODULES = listOf("onlyoffice", "brave", "vesktop", "box64")
}
