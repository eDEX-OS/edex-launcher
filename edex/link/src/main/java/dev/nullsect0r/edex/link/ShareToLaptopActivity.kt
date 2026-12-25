// SPDX-License-Identifier: AGPL-3.0-or-later
// Share-sheet target "Send to laptop": files are offered to the laptop, plain text goes to its clipboard.
// Any app can start this, so nothing is sent without the user's OK in this activity's own dialog, and URIs
// that would make us hand over our own private files (file://, our own content providers) or data the sender
// couldn't read itself (no read grant came with the share; see ShareUriPolicy) are refused.
package dev.nullsect0r.edex.link

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ContentResolver
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import dev.nullsect0r.edex.link.net.LinkStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking

class ShareToLaptopActivity : Activity() {
    private var dialog: AlertDialog? = null
    /** Set once Send was tapped: the activity stays until the files are copied (the URI grant ends with it). */
    private var sending = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val peer = LinkStore.get(this).peer.value
        if (peer == null) { toast("Pair eDEX Link with your laptop first"); finish(); return }
        val all: List<Uri> = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(stream(intent))
            Intent.ACTION_SEND_MULTIPLE -> streams(intent)
            else -> emptyList()
        }
        val uris = all.filter { allowed(it) }
        val text = intent?.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { all.isEmpty() && it.isNotEmpty() }
        if (uris.isEmpty() && text == null) {
            toast(if (all.isNotEmpty()) "That file can't be sent" else "Nothing to send"); finish(); return
        }
        val what = if (uris.isNotEmpty()) {
            val names = uris.map { displayName(it) }
            names.take(5).joinToString("\n") + (if (names.size > 5) "\n…and ${names.size - 5} more" else "") +
                (if (uris.size < all.size) "\n\n${all.size - uris.size} item(s) can't be sent and are left out." else "")
        } else "Clipboard text:\n\"" + text!!.take(200).let { if (text.length > 200) "$it…" else it } + "\""
        dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Send to ${peer.name}?")
            .setMessage(what)
            .setPositiveButton("Send") { _, _ -> send(uris, text) }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { if (!sending) finish() }
            .create()
            .also { d ->
                d.show()
                // Tapjacking: an overlay drawn over the dialog mustn't be able to press Send for the user.
                d.getButton(DialogInterface.BUTTON_POSITIVE)?.filterTouchesWhenObscured = true
            }
    }

    override fun onDestroy() {
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun send(uris: List<Uri>, text: String?) {
        sending = true
        val app = applicationContext
        Thread {
            val msg = if (text != null) SendClipboardActivity.sendText(app, text) else {
                val f = LinkRuntime.ensure(app)
                when {
                    f == null -> "eDEX Link isn't connected. Open eDEX Link in Settings to start it."
                    LinkFeature.Files !in LinkSettings.get(app).features.value -> "Files is turned off in eDEX Link settings"
                    else -> {
                        runOnUiThread { toast(if (uris.size == 1) "Sending to the laptop" else "Sending ${uris.size} files to the laptop") }
                        val jobs: List<Job> = uris.mapNotNull { f.files.share(it) }
                        // Our read access to the shared files ends when this activity does: wait for the copies.
                        runBlocking { jobs.joinAll() }
                        null
                    }
                }
            }
            runOnUiThread { msg?.let { toast(it) }; finish() }
        }.start()
    }

    /**
     * Refuses file:// (could point into our private storage), content:// URIs served by our own app, and URIs
     * the sender didn't grant us (see [ShareUriPolicy]: SMS, contacts or call-log URIs we'd read with our own
     * permissions).
     */
    private fun allowed(uri: Uri): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        val authority = uri.authority?.substringAfter('@') ?: return false // "userId@authority" on multi-user
        val owner = runCatching { packageManager.resolveContentProvider(authority, 0)?.packageName }.getOrNull()
        if (owner == packageName) return false
        val flag = (intent?.flags ?: 0) and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        val readable = checkCallingOrSelfUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
        return ShareUriPolicy.allowed(authority, flag, readable) { g ->
            val perms = when (g) {
                ShareUriPolicy.Guard.SMS -> listOf(Manifest.permission.READ_SMS)
                ShareUriPolicy.Guard.CONTACTS -> listOf(Manifest.permission.READ_CONTACTS)
                ShareUriPolicy.Guard.CALL_LOG -> listOf(Manifest.permission.READ_CALL_LOG)
                ShareUriPolicy.Guard.MEDIA -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            perms.any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        }
    }

    private fun displayName(uri: Uri): String = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: "file"

    private fun stream(i: Intent): Uri? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)

    private fun streams(i: Intent): List<Uri> = (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)) ?: emptyList()

    private fun toast(t: String) = Toast.makeText(applicationContext, t, Toast.LENGTH_SHORT).show()
}
