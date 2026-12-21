// SPDX-License-Identifier: AGPL-3.0-or-later
// Persistent link state: the paired laptop, session counters and the reliable outbox (PROTOCOL §5.2).
package dev.nullsect0r.edex.link.net

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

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

class LinkStore private constructor(context: Context) :
    SQLiteOpenHelper(context, "edex_link.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE peer (id INTEGER PRIMARY KEY CHECK (id = 1), fp TEXT, device_id TEXT, name TEXT, pair_id TEXT, relay TEXT, candidates TEXT, hosts TEXT, port INTEGER, relay_registered INTEGER)")
        db.execSQL("CREATE TABLE state (id INTEGER PRIMARY KEY CHECK (id = 1), session TEXT, next_seq INTEGER, last_rx INTEGER)")
        db.execSQL("CREATE TABLE outbox (seq INTEGER PRIMARY KEY, type TEXT, body TEXT)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    private val _peer = MutableStateFlow(loadPeer())
    val peer: StateFlow<Peer?> = _peer

    private fun loadPeer(): Peer? = readableDatabase.rawQuery("SELECT fp, device_id, name, pair_id, relay, candidates, hosts, port, relay_registered FROM peer WHERE id = 1", null).use { c ->
        if (!c.moveToFirst()) null else Peer(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getString(4),
            c.getString(5), c.getString(6) ?: "", c.getInt(7), c.getInt(8) == 1)
    }

    @Synchronized fun savePairing(peer: Peer, session: String) {
        writableDatabase.apply {
            beginTransaction()
            try {
                delete("peer", null, null); delete("state", null, null); delete("outbox", null, null)
                insert("peer", null, ContentValues().apply {
                    put("id", 1); put("fp", peer.fp); put("device_id", peer.deviceId); put("name", peer.name)
                    put("pair_id", peer.pairId); put("relay", peer.relay); put("candidates", peer.candidates)
                    put("hosts", peer.hosts); put("port", peer.port); put("relay_registered", 0)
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

    /** Assigns the next seq to a reliable message and stores it until acknowledged. */
    @Synchronized fun enqueue(type: String, body: String): Long {
        val seq = state()?.nextSeq ?: error("not paired")
        writableDatabase.apply {
            beginTransaction()
            try {
                insert("outbox", null, ContentValues().apply { put("seq", seq); put("type", type); put("body", body) })
                update("state", ContentValues().apply { put("next_seq", seq + 1) }, "id = 1", null)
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

    companion object {
        @Volatile private var instance: LinkStore? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: LinkStore(context.applicationContext).also { instance = it }
        }
    }
}
