// SPDX-License-Identifier: AGPL-3.0-or-later
// The phone's long-term device key (PROTOCOL §1): ECDSA P-256 in the Android KeyStore with a self-signed
// certificate the KeyStore makes. fp = base64url(SHA-256(SPKI DER)).
package dev.nullsect0r.edex.link.net

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.nullsect0r.edex.link.proto.Crypto
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.security.auth.x500.X500Principal

class DeviceIdentity private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("edex_link_identity", Context.MODE_PRIVATE)
    private val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    val deviceId: String = prefs.getString("device_id", null) ?: Crypto.randomId().also {
        prefs.edit().putString("device_id", it).apply()
    }

    /** True if the key had to be created in this process: any pairing stored before was made with another key. */
    val createdNow: Boolean = !ks.containsAlias(ALIAS)

    init {
        if (createdNow) generate()
    }

    private fun generate() {
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
            .setCertificateSubject(X500Principal("CN=eDEX Link phone"))
            .setCertificateSerialNumber(BigInteger.ONE)
            .setCertificateNotBefore(Date(0))
            .setCertificateNotAfter(Date(4102444800000)) // 2100; validity is ignored by peers
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(spec); generateKeyPair()
        }
    }

    val certificate: X509Certificate get() = ks.getCertificate(ALIAS) as X509Certificate
    val privateKey: PrivateKey get() = ks.getKey(ALIAS, null) as PrivateKey
    val fingerprint: String get() = Crypto.fingerprint(certificate.publicKey.encoded)

    /** DER ECDSA-SHA256 signature (relay auth, §10.1). */
    fun sign(data: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(privateKey); update(data); sign()
    }

    /** Forget the key (full unpair / reset): a new identity is made on next use. */
    fun reset() {
        ks.deleteEntry(ALIAS)
        prefs.edit().clear().apply()
        instance = null
    }

    companion object {
        private const val ALIAS = "edexlink_device"
        @Volatile private var instance: DeviceIdentity? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: DeviceIdentity(context.applicationContext).also { instance = it }
        }
    }
}
