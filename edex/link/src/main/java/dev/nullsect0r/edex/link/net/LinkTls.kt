// SPDX-License-Identifier: AGPL-3.0-or-later
// TLS 1.3 for every link (PROTOCOL §3): mutual, the laptop pinned by fingerprint, ALPN "edexlink/1".
package dev.nullsect0r.edex.link.net

import android.os.Build
import dev.nullsect0r.edex.link.proto.Crypto
import dev.nullsect0r.edex.link.proto.Link
import java.net.Socket
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509ExtendedTrustManager

class PinMismatchException(val got: String) : CertificateException("laptop fingerprint mismatch")

class LinkTls(private val identity: DeviceIdentity, private val laptopFp: String) {
    private val keyManager = object : X509ExtendedKeyManager() {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(ALIAS)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = ALIAS
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = ALIAS
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = null
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) = null
        override fun getCertificateChain(alias: String?): Array<X509Certificate> = arrayOf(identity.certificate)
        override fun getPrivateKey(alias: String?): PrivateKey = identity.privateKey
    }

    private val trustManager = object : X509ExtendedTrustManager() {
        private fun pin(chain: Array<out X509Certificate>?) {
            val leaf = chain?.firstOrNull() ?: throw CertificateException("no certificate")
            val fp = Crypto.fingerprint(leaf.publicKey.encoded)
            if (fp != laptopFp) throw PinMismatchException(fp)
        }
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = pin(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = pin(chain)
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = pin(chain)
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = throw CertificateException("client only")
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = throw CertificateException("client only")
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = throw CertificateException("client only")
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val context: SSLContext = SSLContext.getInstance("TLSv1.3").apply {
        init(arrayOf(keyManager), arrayOf(trustManager), null)
    }

    private fun configure(params: javax.net.ssl.SSLParameters) = params.apply {
        protocols = arrayOf("TLSv1.3")
        if (Build.VERSION.SDK_INT >= 29) applicationProtocols = arrayOf(Link.ALPN)
    }

    /** TLS over an already connected TCP socket (LAN, tailnet, Wi-Fi Direct). */
    fun overSocket(plain: Socket, host: String, port: Int): SSLSocket {
        val s = context.socketFactory.createSocket(plain, host, port, true) as SSLSocket
        s.useClientMode = true
        s.sslParameters = configure(s.sslParameters)
        try {
            s.startHandshake()
            requireAlpn(s.applicationProtocol)
        } catch (e: Exception) { runCatching { s.close() }; throw e }
        return s
    }

    /** A client SSLEngine for byte streams that aren't sockets (relay WebSocket, Bluetooth). */
    fun engine(): SSLEngine = context.createSSLEngine().apply {
        useClientMode = true
        sslParameters = configure(sslParameters)
    }

    companion object {
        private const val ALIAS = "device"
        /** TLS 1.3 + ALPN need Android 10. */
        val supported get() = Build.VERSION.SDK_INT >= 29

        /** §3: the handshake must have agreed on "edexlink/1" (a server without it isn't an eDEX Link laptop). */
        fun requireAlpn(negotiated: String?, sdk: Int = Build.VERSION.SDK_INT) {
            if (sdk >= 29 && negotiated != Link.ALPN) throw javax.net.ssl.SSLHandshakeException("ALPN: got ${negotiated?.ifEmpty { null } ?: "none"}, want ${Link.ALPN}")
        }
    }
}
