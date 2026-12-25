// SPDX-License-Identifier: AGPL-3.0-or-later
// Registers the SMS-database texts source with eDEX Link at process start (GitHub build only).
package dev.nullsect0r.edex.link.sms

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import dev.nullsect0r.edex.link.features.TextsRegistry

class LinkTextsInit : ContentProvider() {
    override fun onCreate(): Boolean { TextsRegistry.factory = { SmsTexts(it) }; return true }
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
