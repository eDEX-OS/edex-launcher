// SPDX-License-Identifier: AGPL-3.0-or-later
// Persistent link state: the paired laptop, session counters and the reliable outbox (PROTOCOL §5.2).
package dev.nullsect0r.edex.link.net

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import dev.nullsect0r.edex.link.proto.Link

data class Peer(
    val fp: String,
    val deviceId: String,
    val name: String,
    val pairId: String,
    val relay: String?,
    /** Last known link.candidates body (JSON), plus hosts from the QR code. */
    val candidates: String?,
    val hosts: String,
    val port: Int,
    val relayRegistered: Boolean,
)

class LinkStore private constructor(private val context: Context) :
    SQLiteOpenHelper(context, "edex_link.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE peer (id INTEGER PRIMARY KEY CHECK (id = 1), fp TEXT, device_id TEXT, name TEXT, pair_id TEXT, relay TEXT, candidates TEXT, hosts TEXT, port INTEGER, relay_registered INTEGER, my_fp TEXT)")
        db.execSQL("CREATE TABLE state (id INTEGER PRIMARY KEY CHECK (id = 1), session TEXT, next_seq INTEGER, last_rx INTEGER)")
        db.execSQL("CREATE TABLE outbox (seq INTEGER PRIMARY KEY, type TEXT, body TEXT, ts INTEGER NOT NULL DEFAULT 0)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // v2: enqueue time, for expiring old outbox entries. Existing entries count from now.
            db.execSQL("ALTER TABLE outbox ADD COLUMN ts INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE outbox SET ts = ?", arrayOf(System.currentTimeMillis()))
        }
        // v3: this phone's own key fingerprint at pairing time (a restored pairing is detected by a mismatch).
        if (oldVersion < 3) db.execSQL("ALTER TABLE peer ADD COLUMN my_fp TEXT")
    }

    private val _peer = MutableStateFlow(loadPeer())
    val peer: StateFlow<Peer?> = _peer

    private fun loadPeer(): Peer? = readableDatabase.rawQuery("SELECT fp, device_id, name, pair_id, relay, candidates, hosts, port, relay_registered FROM peer WHERE id = 1", null).use { c ->
        if (!c.moveToFirst()) null else Peer(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
            c.getString(5), c.getString(6) ?: "", c.getInt(7), c.getInt(8) == 1)
    }

    @Synchronized fun savePairing(peer: Peer, session: String) {
        val myFp = runCatching { DeviceIdentity.get(context).fingerprint }.getOrNull()
        writableDatabase.apply {
            beginTransaction()
            try {
                delete("peer", null, null); delete("state", null, null); delete("outbox", null, null)
                insert("peer", null, ContentValues().apply {
                    put("id", 1); put("fp", peer.fp); put("device_id", peer.deviceId); put("name", peer.name)
                    put("pair_id", peer.pairId); put("relay", peer.relay); put("candidates", peer.candidates)
                    put("hosts", peer.hosts); put("port", peer.port); put("relay_registered", 0)
                    put("my_fp", myFp)
                })
                insert("state", null, ContentValues().apply { put("id", 1); put("session", session); put("next_seq", 1); put("last_rx", 0) })
                setTransactionSuccessful()
            } finally { endTransaction() }
        }
        _peer.value = loadPeer()
    }

    @Synchronized fun setCandidates(json: String) {
        writableDatabase.update("peer", ContentValues().apply { put("candidates", json) }, "id = 1", null)
        _peer.value = loadPeer()
    }

    /** A PSM read fresh from the laptop's GATT: replaces the stale one in the stored candidates. */
    @Synchronized fun setBtPsm(psm: Int) {
        val c = peer.value?.candidates ?: return
        withBtPsm(c, psm)?.let { setCandidates(it) }
    }

    @Synchronized fun setRelayRegistered(v: Boolean) {
        writableDatabase.update("peer", ContentValues().apply { put("relay_registered", if (v) 1 else 0) }, "id = 1", null)
        _peer.value = loadPeer()
    }

    @Synchronized fun clear() {
        writableDatabase.apply { delete("peer", null, null); delete("state", null, null); delete("outbox", null, null) }
        _peer.value = null
    }

    data class State(val session: String, val nextSeq: Long, val lastRx: Long)

    @Synchronized fun state(): State? = readableDatabase.rawQuery("SELECT session, next_seq, last_rx FROM state WHERE id = 1", null).use { c ->
        if (!c.moveToFirst()) null else State(c.getString(0), c.getLong(1), c.getLong(2))
    }

    @Synchronized fun setLastRx(v: Long) {
        writableDatabase.update("state", ContentValues().apply { put("last_rx", v) }, "id = 1", null)
    }

    /** New session id from the laptop: counters reset and the outbox is dropped (§5.3). */
    @Synchronized fun resetSession(session: String) {
        writableDatabase.apply {
            update("state", ContentValues().apply { put("session", session); put("next_seq", 1); put("last_rx", 0) }, "id = 1", null)
            delete("outbox", null, null)
        }
    }

    /**
     * Assigns the next seq to a reliable message and stores it until acknowledged. While the laptop stays away
     * the outbox is bounded ([OutboxPolicy]): old or surplus entries lose their content (a tombstone keeps the
     * seq, so the laptop sees no gap), and past the hard limit new messages are refused (throws).
     */
    @Synchronized fun enqueue(type: String, body: String, nowMs: Long = System.currentTimeMillis()): Long {
        val seq = state()?.nextSeq ?: error("not paired")
        writableDatabase.apply {
            if (android.database.DatabaseUtils.queryNumEntries(this, "outbox") >= OutboxPolicy.HARD_MAX) error("outbox full")
            beginTransaction()
            try {
                insert("outbox", null, ContentValues().apply { put("seq", seq); put("type", type); put("body", body); put("ts", nowMs) })
                update("state", ContentValues().apply { put("next_seq", seq + 1) }, "id = 1", null)
                val live = rawQuery("SELECT seq, ts FROM outbox WHERE type != ? ORDER BY seq", arrayOf(OutboxPolicy.TOMBSTONE)).use { c ->
                    buildList { while (c.moveToNext()) add(OutboxPolicy.Entry(c.getLong(0), c.getLong(1))) }
                }
                val tomb = ContentValues().apply { put("type", OutboxPolicy.TOMBSTONE); put("body", OutboxPolicy.TOMBSTONE_BODY) }
                for (s in OutboxPolicy.toTombstone(live, nowMs)) update("outbox", tomb, "seq = ?", arrayOf(s.toString()))
                setTransactionSuccessful()
            } finally { endTransaction() }
        }
        return seq
    }

    @Synchronized fun acked(upTo: Long) {
        writableDatabase.delete("outbox", "seq <= ?", arrayOf(upTo.toString()))
    }

    data class Outgoing(val seq: Long, val type: String, val body: String)

    @Synchronized fun outbox(after: Long): List<Outgoing> =
        readableDatabase.rawQuery("SELECT seq, type, body FROM outbox WHERE seq > ? ORDER BY seq", arrayOf(after.toString())).use { c ->
            buildList { while (c.moveToNext()) add(Outgoing(c.getLong(0), c.getString(1), c.getString(2))) }
        }

    /**
     * A pairing restored from a backup made on another phone (or before a reinstall): the laptop knows a key
     * that this device's KeyStore doesn't have, so every handshake fails and the link would sit "paired" and
     * offline forever. Drop it, with the device-bound state that goes with it, and leave a note for the UI.
     * Backups no longer carry this database, but older ones still do.
     */
    @Synchronized internal fun healIfKeyLost() {
        if (_peer.value == null) return
        val stored = runCatching {
            readableDatabase.rawQuery("SELECT my_fp FROM peer WHERE id = 1", null).use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        val id = runCatching { DeviceIdentity.get(context) }.getOrNull() ?: return
        val current = runCatching { id.fingerprint }.getOrNull() ?: return
        if (!RestorePolicy.stale(stored, current, id.createdNow)) {
            if (stored == null) runCatching { writableDatabase.update("peer", ContentValues().apply { put("my_fp", current) }, "id = 1", null) }
            return
        }
        android.util.Log.w("EdexLink", "stored pairing belongs to another key (restored backup?): resetting")
        clear()
        runCatching { dev.nullsect0r.edex.link.LinkSettings.get(context).onKeyLost(context) }
    }

    companion object {
        @Volatile private var instance: LinkStore? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: LinkStore(context.applicationContext).also { instance = it; it.healIfKeyLost() }
        }
    }
}

/** Whether a stored pairing was made with a different device key than the one this phone has now. */
object RestorePolicy {
    /**
     * [storedFp]: this phone's fingerprint saved with the pairing (null for pairings made before it was saved);
     * [currentFp]: the key in the KeyStore now; [keyCreatedNow]: the key had to be generated in this process.
     * Without a saved fingerprint, a key generated just now means the pairing can't be ours.
     */
    fun stale(storedFp: String?, currentFp: String, keyCreatedNow: Boolean): Boolean =
        if (storedFp != null) storedFp != currentFp else keyCreatedNow
}

/**
 * Bounds for the reliable outbox while the laptop is away (pure, unit-tested). Entries can't simply be deleted:
 * the laptop processes only seq == last_rx + 1 (§5.2), so a hole would stall the session. Instead an expired or
 * surplus entry is rewritten to [TOMBSTONE], an unknown type the laptop acknowledges and ignores (§4), which
 * drops its content (notification text, SMS bodies) from disk.
 */
object OutboxPolicy {
    const val TOMBSTONE = "x.expired"
    const val TOMBSTONE_BODY = "{}"
    /** Entries with content kept at most. */
    const val LIVE_MAX = 500
    /** Content older than this is dropped. */
    const val MAX_AGE_MS = 24 * 60 * 60 * 1000L
    /** Rows (including tombstones) at most; past it new messages are refused. */
    const val HARD_MAX = 5_000L

    data class Entry(val seq: Long, val ts: Long)

    /** Which of the [live] (non-tombstone) entries, oldest first, lose their content now. */
    fun toTombstone(live: List<Entry>, nowMs: Long, liveMax: Int = LIVE_MAX, maxAgeMs: Long = MAX_AGE_MS): List<Long> {
        val sorted = live.sortedBy { it.seq }
        val expired = sorted.filter { nowMs - it.ts > maxAgeMs }.map { it.seq }.toSet()
        val remaining = sorted.filter { it.seq !in expired }
        val surplus = remaining.take((remaining.size - liveMax).coerceAtLeast(0)).map { it.seq }
        return (expired + surplus).sorted()
    }
}

/** [candidatesJson] with `bt.psm` set to [psm]; null when there's no `bt` entry or the JSON is bad. */
internal fun withBtPsm(candidatesJson: String, psm: Int): String? {
    val c = runCatching { Link.json.parseToJsonElement(candidatesJson) as? kotlinx.serialization.json.JsonObject }.getOrNull() ?: return null
    val bt = c["bt"] as? kotlinx.serialization.json.JsonObject ?: return null
    val nbt = kotlinx.serialization.json.JsonObject(bt + ("psm" to kotlinx.serialization.json.JsonPrimitive(psm)))
    return kotlinx.serialization.json.JsonObject(c + ("bt" to nbt)).toString()
}

/**
 * The laptop's new link.candidates [b] merged with the stored ones: a BT address from the QR code (`{"addr"}`
 * only) is kept when the laptop doesn't send one (older laptops, no adapter seen yet). A BT entry the laptop
 * sent itself (it carries `rfcomm_uuid`) is dropped once the laptop stops sending it: Bluetooth was disabled
 * there or its adapter went away, and blind dials to it only wake the radio.
 */
internal fun mergeLinkCandidates(oldJson: String?, b: kotlinx.serialization.json.JsonObject): kotlinx.serialization.json.JsonObject {
    if (b["bt"] != null) return b
    val old = oldJson?.let { runCatching { Link.json.parseToJsonElement(it) as? kotlinx.serialization.json.JsonObject }.getOrNull() }
    val oldBt = old?.get("bt") as? kotlinx.serialization.json.JsonObject ?: return b
    if (oldBt["rfcomm_uuid"] != null) return b
    return kotlinx.serialization.json.JsonObject(b + ("bt" to oldBt))
}
