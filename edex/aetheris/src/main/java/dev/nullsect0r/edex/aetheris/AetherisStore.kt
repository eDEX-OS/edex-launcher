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

    private fun encrypted(context: Context, name: String = PREFS, alias: String = KEY_ALIAS) = EncryptedSharedPreferences.create(
        context, name,
        MasterKey.Builder(context, alias).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    /**
     * The encrypted prefs; if they can't be read (restored from another device, keyset damaged), start over
     * unpaired; if even that fails (our master key itself is broken), drop our own master key ([KEY_ALIAS],
     * never MasterKey's default alias: upstream's Nextcloud/ownCloud logins are encrypted with that one) and try
     * once more; and if the KeyStore still refuses, keep the pairing in memory only. This runs in the launcher's
     * process: it must never throw, or the home screen would crash on every start.
     */
    private fun open(context: Context): SharedPreferences = try {
        encrypted(context).also { migrate(context, it) }
    } catch (e: Exception) {
        android.util.Log.w("EdexAetheris", "encrypted prefs unreadable: starting unpaired", e)
        context.deleteSharedPreferences(PREFS)
        try {
            encrypted(context)
        } catch (e2: Exception) {
            runCatching {
                java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(KEY_ALIAS)
            }
            context.deleteSharedPreferences(PREFS)
            try {
                encrypted(context)
            } catch (e3: Exception) {
                android.util.Log.e("EdexAetheris", "KeyStore unusable: Aetheris pairing kept in memory only", e3)
                MemoryPrefs()
            }
        }
    }

    /**
     * 0.3.0 and older kept the pairing in [OLD_PREFS] under MasterKey's default (shared) alias. Copy it over once
     * if it's still readable, then delete the old file; the shared key is left alone either way.
     */
    private fun migrate(context: Context, into: SharedPreferences) {
        if (!java.io.File(context.applicationInfo.dataDir, "shared_prefs/$OLD_PREFS.xml").exists()) return
        runCatching {
            val old = encrypted(context, OLD_PREFS, MasterKey.DEFAULT_MASTER_KEY_ALIAS)
            if (into.all.isEmpty()) {
                val e = into.edit()
                for ((k, v) in old.all) when (v) {
                    is String -> e.putString(k, v)
                    is Long -> e.putLong(k, v)
                    is Int -> e.putInt(k, v)
                    is Float -> e.putFloat(k, v)
                    is Boolean -> e.putBoolean(k, v)
                    is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
                }
                e.commit()
            }
        }.onFailure { android.util.Log.w("EdexAetheris", "old pairing unreadable: not migrated", it) }
        context.deleteSharedPreferences(OLD_PREFS)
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
        private const val PREFS = "edex_aetheris2"
        private const val OLD_PREFS = "edex_aetheris"
        /** Aetheris's own KeyStore alias, so a broken key can be dropped without touching anyone else's data. */
        private const val KEY_ALIAS = "edex_aetheris_master_key"
        @Volatile private var instance: AetherisStore? = null
        fun get(context: Context): AetherisStore =
            instance ?: synchronized(this) {
                instance ?: AetherisStore(context.applicationContext).also { instance = it }
            }
    }
}
