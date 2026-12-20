// SPDX-License-Identifier: AGPL-3.0-or-later
// Share-sheet target "eDEX Link → laptop": files are offered to the laptop, plain text goes to its clipboard.
package dev.nullsect0r.edex.link

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast

class ShareToLaptopActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!LinkRuntime.paired(this)) { toast("Pair eDEX Link with your laptop first"); finish(); return }
        LinkService.start(this)
        val f = LinkRuntime.features
        if (f == null) { toast("eDEX Link isn't running"); finish(); return }
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_SEND -> listOfNotNull(stream(intent))
            Intent.ACTION_SEND_MULTIPLE -> streams(intent)
            else -> emptyList()
        }
        when {
            uris.isNotEmpty() -> { uris.forEach { f.files.share(it) }; toast(if (uris.size == 1) "Sending to the laptop" else "Sending ${uris.size} files to the laptop") }
            intent?.getStringExtra(Intent.EXTRA_TEXT) != null ->
                toast(if (f.clip.send(intent.getStringExtra(Intent.EXTRA_TEXT)!!)) "Copied to the laptop's clipboard" else "Clipboard sharing is off or the text is too long")
            else -> toast("Nothing to send")
        }
        finish()
    }

    private fun stream(i: Intent): Uri? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)

    private fun streams(i: Intent): List<Uri> = (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else @Suppress("DEPRECATION") i.getParcelableArrayListExtra(Intent.EXTRA_STREAM)) ?: emptyList()

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()
}
