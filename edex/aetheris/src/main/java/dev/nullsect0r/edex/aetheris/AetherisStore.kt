// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.aetheris

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What [AetherisClient] reads and writes of the pairing (an interface so the client can be tested off-device). */
interface AetherisCredentials {
    val server: String?
    val token: String?
    val expiresAt: Double
    val rotatedAt: Long
    fun savePairing(server: String, token: String, deviceId: Long, instance: String?, expiresAt: Double?)
    fun saveToken(token: String, expiresAt: Double?)
    fun signOut()
}

/** The launcher's own Aetheris device pairing (separate from the Aetheris app). Token encrypted at rest. */
class AetherisStore private constructor(context: Context) : AetherisCredentials {
    private val prefs: SharedPreferences = open(context)

    private fun encrypted(context: Context) = EncryptedSharedPreferences.create(
        context, "edex_aetheris",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    /**
     * The encrypted prefs; if they can't be read (restored from another device, keyset damaged), start over
     * unpaired; if even that fails (the master key itself is broken), drop the master key and try once more;
     * and if the KeyStore still refuses, keep the pairing in memory only. This runs in the launcher's process:
     * it must never throw, or the home screen would crash on every start.
     */
    private fun open(context: Context): SharedPreferences = try {
        encrypted(context)
    } catch (e: Exception) {
        android.util.Log.w("EdexAetheris", "encrypted prefs unreadable: starting unpaired", e)
        context.deleteSharedPreferences("edex_aetheris")
        try {
            encrypted(context)
        } catch (e2: Exception) {
            runCatching {
                java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
            }
            context.deleteSharedPreferences("edex_aetheris")
            try {
                encrypted(context)
            } catch (e3: Exception) {
                android.util.Log.e("EdexAetheris", "KeyStore unusable: Aetheris pairing kept in memory only", e3)
                MemoryPrefs()
            }
        }
    }

    private val _paired = MutableStateFlow(token != null && server != null)
    val paired: StateFlow<Boolean> = _paired

    /** Bumped on every pairing change (new pairing, token cleared), so loops restart with fresh state. */
    private val _session = MutableStateFlow(0L)
    val session: StateFlow<Long> = _session

    override val server: String? get() = prefs.getString("server", null)
    override val token: String? get() = prefs.getString("token", null)
    val deviceId: Long get() = prefs.getLong("device_id", -1)
    val instanceName: String get() = prefs.getString("instance", null) ?: "Aetheris"
    override val expiresAt: Double get() = prefs.getFloat("expires_at", 0f).toDouble()
    override val rotatedAt: Long get() = prefs.getLong("rotated_at", 0L)

    /** The server signed this launcher out (a confirmed 401). Cleared by the next pairing. */
    val signedOut: Boolean get() = prefs.getBoolean("signed_out", false)

    /** Show notifications from the stream (off by default: the Aetheris app already pushes). */
    var notifications: Boolean
        get() = prefs.getBoolean("notifications", false)
        set(v) = prefs.edit().putBoolean("notifications", v).apply()

    var lastEventId: Long
        get() = prefs.getLong("last_event", 0L)
        set(v) = prefs.edit().putLong("last_event", v).apply()

    override fun savePairing(server: String, token: String, deviceId: Long, instance: String?, expiresAt: Double?) {
        prefs.edit()
            .putString("server", server).putString("token", token).putLong("device_id", deviceId)
            .putString("instance", instance).putFloat("expires_at", (expiresAt ?: 0.0).toFloat())
            .putLong("rotated_at", System.currentTimeMillis())
            .putBoolean("signed_out", false)
            .commit()
        _paired.value = true
        _session.value++
    }

    override fun saveToken(token: String, expiresAt: Double?) {
        prefs.edit().putString("token", token).putFloat("expires_at", (expiresAt ?: 0.0).toFloat())
            .putLong("rotated_at", System.currentTimeMillis()).commit()
    }

    fun clear() {
        prefs.edit().clear().commit()
        _paired.value = false
        _session.value++
    }

    /** Like [clear], but remembers that the server ended the pairing (not the owner). */
    override fun signOut() {
        prefs.edit().clear().putBoolean("signed_out", true).commit()
        _paired.value = false
        _session.value++
    }

    companion object {
        @Volatile private var instance: AetherisStore? = null
        fun get(context: Context): AetherisStore =
            instance ?: synchronized(this) {
                instance ?: AetherisStore(context.applicationContext).also { instance = it }
            }
    }
}
