// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import android.net.Uri

/**
 * What eDEX's pairing QR code offers (PLAN §3.8):
 * `edexlink://pair?h=<lan,tailnet>&p=47820&fp=<laptop-fp>&bt=<bt-addr>&r=<relay>&c=<one-time code>`.
 * Parsed leniently; PROTOCOL.md v1 is authoritative and may add fields.
 */
data class PairOffer(
    val raw: String,
    val hosts: List<String>,
    val port: Int,
    val fingerprint: String,
    val bluetooth: String?,
    val relay: String?,
    val code: String,
) {
    companion object {
        fun parse(text: String): PairOffer? {
            val u = runCatching { Uri.parse(text.trim()) }.getOrNull() ?: return null
            if (u.scheme != "edexlink" || u.host != "pair") return null
            val fp = u.getQueryParameter("fp")?.takeIf { it.isNotBlank() } ?: return null
            val code = u.getQueryParameter("c")?.takeIf { it.isNotBlank() } ?: return null
            return PairOffer(
                raw = text.trim(),
                hosts = u.getQueryParameter("h")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList(),
                port = u.getQueryParameter("p")?.toIntOrNull() ?: 47820,
                fingerprint = fp,
                bluetooth = u.getQueryParameter("bt")?.takeIf { it.isNotBlank() },
                relay = u.getQueryParameter("r")?.takeIf { it.isNotBlank() },
                code = code,
            )
        }
    }
}
