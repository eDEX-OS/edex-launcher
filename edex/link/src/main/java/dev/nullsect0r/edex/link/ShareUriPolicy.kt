// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

/**
 * Which shared content:// URIs "Send to laptop" may read. Any app can share a URI it can't read itself, and we'd
 * read it with the launcher's own permissions (SMS, contacts, call log, storage). So a shared URI needs the read
 * grant that comes with a real share (FLAG_GRANT_READ_URI_PERMISSION on the intent, and the URI readable by us),
 * and the providers behind our own runtime permissions are only read when that access can't be our own: if we
 * hold the guarding permission, a grant and our own access look the same, so the URI is refused. Media is the
 * exception (galleries share content://media URIs): there the flag plus readable access is accepted; the dialog
 * shows the real file name. Pure, unit-tested.
 */
object ShareUriPolicy {
    enum class Guard { SMS, CONTACTS, CALL_LOG, MEDIA }

    /** The runtime permission behind [authority] (without any "userId@" prefix), or null for other providers. */
    fun guard(authority: String): Guard? = when (authority.lowercase()) {
        "sms", "mms", "mms-sms", "telephony" -> Guard.SMS
        "com.android.contacts", "contacts" -> Guard.CONTACTS
        "call_log", "call_log_shadow" -> Guard.CALL_LOG
        "media" -> Guard.MEDIA
        else -> null
    }

    /**
     * @param grantFlag the received intent carries FLAG_GRANT_READ_URI_PERMISSION
     * @param readable checkCallingOrSelfUriPermission(uri, READ) is granted for us
     * @param holdsGuard we hold the runtime permission [guard] maps to (so [readable] could be our own access)
     */
    fun allowed(authority: String, grantFlag: Boolean, readable: Boolean, holdsGuard: (Guard) -> Boolean): Boolean {
        if (!grantFlag || !readable) return false
        val g = guard(authority) ?: return true
        return g == Guard.MEDIA || !holdsGuard(g)
    }
}
