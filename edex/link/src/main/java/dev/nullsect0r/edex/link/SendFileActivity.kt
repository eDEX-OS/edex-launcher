// SPDX-License-Identifier: AGPL-3.0-or-later
// "Send file to laptop": opens the system document picker, then offers the picked files to the laptop.
// Started by the "Send to laptop" quick-settings tile and the launcher's search action.
package dev.nullsect0r.edex.link

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast

class SendFileActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // the picker is already open (recreated activity)
        if (!LinkRuntime.paired(this)) { toast("Pair eDEX Link with your laptop first"); finish(); return }
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        runCatching { startActivityForResult(pick, PICK) }.onFailure { toast("No file picker on this phone"); finish() }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK) return
        val uris = buildList<Uri> {
            data?.clipData?.let { c -> for (i in 0 until c.itemCount) add(c.getItemAt(i).uri) }
            if (isEmpty()) data?.data?.let { add(it) }
        }
        if (resultCode == RESULT_OK && uris.isNotEmpty()) {
            val f = LinkRuntime.ensure(this)
            if (f == null) Toast.makeText(this, "eDEX Link isn't connected. Open eDEX Link in Settings to start it.", Toast.LENGTH_LONG).show()
            else if (LinkFeature.Files !in LinkSettings.get(this).features.value) toast("Files is turned off in eDEX Link settings")
            else { uris.forEach { f.files.share(it) }; toast(if (uris.size == 1) "Sending to the laptop" else "Sending ${uris.size} files to the laptop") }
        }
        finish()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    private companion object { const val PICK = 1 }
}
