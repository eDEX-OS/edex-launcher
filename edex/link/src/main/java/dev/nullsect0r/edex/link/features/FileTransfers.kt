// SPDX-License-Identifier: AGPL-3.0-or-later
// Files (PROTOCOL §9.6): resumable both ways. Content identity is the SHA-256; chunks are binary frames on
// the fastest link (16 KiB on Bluetooth); the receiver reports contiguous bytes and the sender resumes from
// there after any link switch. Received files land in Download/eDEX Link (MediaStore, no storage permission).
package dev.nullsect0r.edex.link.features

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.app.NotificationCompat
import dev.nullsect0r.edex.link.LinkSettings
import dev.nullsect0r.edex.link.net.BulkPlanner
import dev.nullsect0r.edex.link.net.LinkSession
import dev.nullsect0r.edex.link.proto.Crypto
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/** Checks on what the laptop sends (pure, unit-tested): ids and hashes become file names, sizes bound disk use. */
object FileChecks {
    /** Largest file accepted from the laptop (16 GiB). */
    const val MAX_SIZE = 16L shl 30
    private val XFER = Regex("^[0-9a-f]{32}$")
    private val SHA = Regex("^[0-9a-f]{64}$")

    fun xferId(id: String?) = id != null && XFER.matches(id)
    fun sha256(sha: String?) = sha != null && SHA.matches(sha)
    fun size(size: Long?) = size != null && size in 0..MAX_SIZE

    /** What to write of a chunk at [off] of [len] bytes when [written] of [size] are held. */
    sealed interface Slice {
        /** Not the next contiguous bytes (a gap or a repeat): wait for the resume. */
        data object Skip : Slice
        /** The chunk reaches past the announced size: the transfer is broken. */
        data object Overflow : Slice
        data class Write(val skip: Int, val count: Int) : Slice
    }

    /**
     * Where the next outgoing chunk starts. The receiver only takes contiguous bytes, so when the chosen link
     * changes (a different connection than the last chunk went out on) chunks still in flight on the old one
     * are lost: resume from what the receiver acknowledged instead of carrying on at [offset].
     */
    fun <L> nextOffset(previous: L?, current: L, offset: Long, acked: Long): Long =
        if (previous != null && previous !== current) acked else offset

    /**
     * Unacknowledged bytes an outgoing transfer may have in flight (the laptop acknowledges at least every 1 MiB,
     * §9.6). Without a window the pump fills every buffer on the way (OkHttp, the kernel, the emulator or the
     * relay), and control frames (pongs, acks, link.p2p.result) sit behind all of it: half a minute on the relay.
     */
    const val SEND_WINDOW = 4L shl 20

    /** True when [offset] is a full [window] ahead of what the receiver acknowledged: wait for file.progress. */
    fun windowFull(offset: Long, acked: Long, window: Long = SEND_WINDOW) = offset - acked >= window

    /** Free space always left on the phone after a transfer (50 MiB). */
    const val SPACE_MARGIN = 50L shl 20
    /** Incoming transfers running at once; more offers are declined (a laptop mustn't fill the disk in parallel). */
    const val MAX_INCOMING = 4
    /** Partial incoming files untouched this long are dropped on start (24 h). */
    const val STALE_PART_MS = 24 * 3600_000L

    /**
     * Room for an offer of [size] bytes of which [written] are already held, when [usable] bytes are free and
     * other in-progress incoming transfers still need [reservedByOthers].
     */
    fun hasSpace(usable: Long, size: Long, written: Long, reservedByOthers: Long): Boolean =
        usable - reservedByOthers - (size - written).coerceAtLeast(0) >= SPACE_MARGIN

    fun slice(written: Long, size: Long, off: Long, len: Int): Slice = when {
        off < 0 || off + len > size -> Slice.Overflow
        off > written || off + len <= written -> Slice.Skip
        else -> (written - off).toInt().let { skip -> Slice.Write(skip, len - skip) }
    }
}

class FileTransfers(private val context: Context, private val session: LinkSession, private val enabled: () -> Boolean) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w("EdexLink", "file transfer", e) })
    private val outDir = File(context.cacheDir, "edexlink-out").apply { mkdirs() }
    private val inDir = File(context.cacheDir, "edexlink-in").apply {
        mkdirs()
        // Partial files from transfers that never resumed would otherwise stay forever.
        val cutoff = System.currentTimeMillis() - FileChecks.STALE_PART_MS
        listFiles()?.filter { it.isFile && it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    private class Outgoing(val id: String, val file: File, val name: String, val mime: String, val size: Long, val sha: String, val quiet: Boolean = false) {
        @Volatile var acked = 0L
        @Volatile var accepted = false
        /** All bytes went out on a link that stayed up; only a link change (resume) sends again. */
        @Volatile var sentAll = false
        /** Trickling over Bluetooth (big file, nothing faster came up): progress shows an ETA. */
        @Volatile var trickle = false
        var job: Job? = null
    }
    private class Incoming(val id: String, val name: String, val mime: String, val size: Long, val sha: String, val part: File) {
        @Volatile var written = part.length()
        var lastProgress = 0L
    }

    private val outgoing = ConcurrentHashMap<String, Outgoing>()
    private val incoming = ConcurrentHashMap<String, Incoming>()
    /** Outgoing ids from the moment [share] takes them until the transfer ends (a repeated file.get is ignored). */
    private val reserved: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val nm = context.getSystemService(NotificationManager::class.java)
    /** Transfers with a live progress notification, and when it was last posted (progress is throttled). */
    private val lastPost = ConcurrentHashMap<String, Long>()

    // ---- phone → laptop -------------------------------------------------------------------------------

    /**
     * Copies [uri] (from the share sheet) into app storage so the offer survives restarts, then offers it.
     * [xferId] answers a laptop's file.get (text attachments); those transfers are [notify]-free.
     */
    fun share(uri: Uri, xferId: String? = null, displayName: String? = null, mimeType: String? = null, notify: Boolean = true): Job? {
        // The id names the app-private copy, so only the protocol's 128-bit hex is accepted.
        if (xferId != null && !FileChecks.xferId(xferId)) { Log.w("EdexLink", "file.get: bad xfer_id"); return null }
        val id = xferId ?: Crypto.randomId()
        if (!reserved.add(id)) return null // the laptop asked twice for the same transfer
        return scope.launch { shareNow(uri, id, xferId != null, displayName, mimeType, notify) }
    }

    private fun shareNow(uri: Uri, id: String, answersGet: Boolean, displayName: String?, mimeType: String?, notify: Boolean) {
        val xferId = id.takeIf { answersGet }
        if (!enabled()) { reserved.remove(id); xferId?.let { reject(it, "declined") }; return }
        val cr = context.contentResolver
        var name = displayName ?: "file"; var size = -1L
        if (displayName == null) runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) { name = c.getString(0) ?: name; size = c.getLong(1) }
            }
        }
        val copy = File(outDir, id)
        val md = MessageDigest.getInstance("SHA-256")
        // The share is copied into the cache first: never let that fill the disk (the size may be unknown or wrong).
        var noSpace = !FileChecks.hasSpace(outDir.usableSpace, size.coerceAtLeast(0), 0, 0)
        val copied = !noSpace && runCatching {
            cr.openInputStream(uri)?.use { input -> copy.outputStream().use { out ->
                val buf = ByteArray(256 * 1024); var total = 0L
                while (true) {
                    val n = input.read(buf); if (n < 0) break
                    md.update(buf, 0, n); out.write(buf, 0, n); total += n
                    if (total % (16L shl 20) < n && outDir.usableSpace < FileChecks.SPACE_MARGIN) { noSpace = true; error("disk full") }
                }
            } } != null
        }.onFailure { Log.w("EdexLink", "share: can't read the shared file", it) }.getOrDefault(false)
        if (!copied) {
            copy.delete(); reserved.remove(id)
            if (xferId != null) reject(xferId, if (noSpace) "space" else "declined")
            else done(id, if (noSpace) "Not enough space on the phone to send $name" else "Couldn't read $name")
            return
        }
        val o = Outgoing(id, copy, name, mimeType ?: cr.getType(uri) ?: "application/octet-stream", copy.length(), Crypto.hex(md.digest()), quiet = !notify)
        outgoing[id] = o
        if (!o.quiet) progress(id, "Sending $name", 0, o.size)
        session.send("file.offer", buildJsonObject {
            put("xfer_id", JsonPrimitive(id)); put("name", JsonPrimitive(name)); put("size", JsonPrimitive(o.size))
            put("mime", JsonPrimitive(o.mime)); put("sha256", JsonPrimitive(o.sha)); put("mtime", JsonPrimitive(System.currentTimeMillis()))
        })
    }

    private fun allowed(t: LinkSettings.Transport) = t !in LinkSettings.get(context).disabledTransports.value

    /**
     * Sends from what the laptop holds, on the fastest link. The bulk rule (PROTOCOL §6.4 v1.2): a file larger
     * than bulk_max_bt_bytes doesn't start while Bluetooth is the only link; the phone raises its hotspot
     * first, then tries the relay, and only then trickles over Bluetooth with an ETA.
     */
    private fun pump(o: Outgoing) {
        o.job?.cancel()
        o.job = scope.launch {
            var offset = o.acked
            val p2pAttempts = BulkPlanner.P2pAttempts(); var triedRelay = false
            var lastLink: Any? = null
            RandomAccessFile(o.file, "r").use { raf ->
                while (isActive && offset < o.size) {
                    val plan = BulkPlanner.plan(
                        remainingBytes = o.size - offset, sizeBytes = o.size, bulkMaxBtBytes = session.bulkMaxBtBytes,
                        links = session.openLinks(), p2pAllowed = allowed(LinkSettings.Transport.WifiDirect),
                        relayAllowed = allowed(LinkSettings.Transport.Relay), triedP2p = p2pAttempts.tried, triedRelay = triedRelay,
                        btBytesPerS = session.btThroughput.bytesPerS(),
                    )
                    val name = when (plan) {
                        BulkPlanner.Plan.Wait -> { delay(1000); offset = o.acked; lastLink = null; continue }
                        BulkPlanner.Plan.RaiseP2p -> {
                            p2pAttempts.raised()
                            if (!o.quiet) progress(o.id, "Starting Wi-Fi for ${o.name}…", o.acked, o.size)
                            runCatching { session.fastLinkRaiser?.invoke(true, false) }
                            continue
                        }
                        BulkPlanner.Plan.TryRelay -> {
                            triedRelay = true
                            if (!o.quiet) progress(o.id, "Trying the relay for ${o.name}…", o.acked, o.size)
                            runCatching { session.fastLinkRaiser?.invoke(false, true) }
                            continue
                        }
                        is BulkPlanner.Plan.Trickle -> {
                            if (!o.trickle) { o.trickle = true; notifyTrickle(o) }
                            "bt"
                        }
                        is BulkPlanner.Plan.Send -> { if (plan.link != "bt") o.trickle = false; p2pAttempts.sentOn(plan.link); plan.link }
                    }
                    val link = session.link(name) ?: continue
                    // The laptop drops out-of-order chunks: after a link switch resume from its ack.
                    offset = FileChecks.nextOffset(lastLink, link, offset, o.acked)
                    lastLink = link
                    if (FileChecks.windowFull(offset, o.acked)) { delay(20); continue } // re-plans: a link switch resumes from the ack
                    val chunk = BulkPlanner.chunkBytes(link.link)
                    val n = minOf(chunk.toLong(), o.size - offset).toInt()
                    val buf = ByteArray(n); raf.seek(offset); raf.readFully(buf)
                    val ok = session.sendBinary(buildJsonObject { put("xfer_id", JsonPrimitive(o.id)); put("offset", JsonPrimitive(offset)) }, buf, link)
                    if (ok) offset += n else { delay(500); offset = o.acked } // link died: resume from what the laptop holds
                }
            }
            if (offset >= o.size) o.sentAll = true
        }
    }

    // ---- laptop → phone -------------------------------------------------------------------------------

    private fun onOffer(b: JsonObject) {
        val id = b["xfer_id"]?.jsonPrimitive?.content ?: return
        if (!FileChecks.xferId(id)) { Log.w("EdexLink", "file.offer: bad xfer_id"); return }
        if (!enabled()) { reject(id, "declined"); return }
        if (incoming.containsKey(id)) return // a replayed offer: the transfer is already running
        val size = b["size"]?.jsonPrimitive?.longOrNull
        val sha = b["sha256"]?.jsonPrimitive?.content
        // The sha256 names the partial file; the size bounds what's written.
        if (!FileChecks.sha256(sha) || size == null || size < 0) { reject(id, "declined"); return }
        if (!FileChecks.size(size)) { reject(id, "too_big"); return }
        sha!!
        val inc = synchronized(incoming) {
            // Bytes the other running incoming transfers still need count against the free space, and only a
            // few run at once, so parallel offers can't add up to more than the disk holds.
            val others = incoming.values.filter { it.sha != sha }
            if (others.size >= FileChecks.MAX_INCOMING) { reject(id, "declined"); return }
            val part = File(inDir, "$sha.part")
            val held = part.length().takeIf { it <= size } ?: 0L
            if (!FileChecks.hasSpace(inDir.usableSpace, size, held, others.sumOf { (it.size - it.written).coerceAtLeast(0) })) { reject(id, "space"); return }
            // One transfer per content: an older offer of the same file would write the same partial file.
            incoming.values.filter { it.sha == sha }.forEach { old -> incoming.remove(old.id); clear(old.id) }
            // Resume by content: a partial file for the same sha256 keeps its bytes even under a new xfer_id.
            if (part.length() > size) part.delete()
            Incoming(id, sanitize(b["name"]?.jsonPrimitive?.content ?: "file"), b["mime"]?.jsonPrimitive?.content ?: "application/octet-stream", size, sha, part)
                .also { incoming[id] = it }
        }
        progress(id, "Receiving ${inc.name}", inc.written, size)
        session.send("file.accept", buildJsonObject { put("xfer_id", JsonPrimitive(id)); put("offset", JsonPrimitive(inc.written)) })
        if (inc.written == size) synchronized(inc) { finish(inc) }
    }

    /** A chunk (binary frame). Only the next contiguous bytes are written; others wait for the resume. */
    fun onChunk(header: JsonObject, data: ByteArray) {
        val id = header["xfer_id"]?.jsonPrimitive?.content ?: return
        val off = header["offset"]?.jsonPrimitive?.longOrNull ?: return
        val inc = incoming[id] ?: return
        synchronized(inc) {
            if (incoming[id] !== inc) return
            when (val s = FileChecks.slice(inc.written, inc.size, off, data.size)) {
                FileChecks.Slice.Skip -> return
                FileChecks.Slice.Overflow -> {
                    // More bytes than offered: never write past the announced size; stop and tell the laptop.
                    Log.w("EdexLink", "file chunk past the offered size; cancelling")
                    session.send("file.cancel", buildJsonObject { put("xfer_id", JsonPrimitive(id)) })
                    stopTransfer(id, "the laptop sent more than it offered")
                    return
                }
                is FileChecks.Slice.Write -> {
                    RandomAccessFile(inc.part, "rw").use { it.seek(inc.written); it.write(data, s.skip, s.count) }
                    inc.written += s.count
                }
            }
            if (inc.written - inc.lastProgress >= 1_048_576 || inc.written == inc.size) {
                inc.lastProgress = inc.written
                session.send("file.progress", buildJsonObject { put("xfer_id", JsonPrimitive(id)); put("received", JsonPrimitive(inc.written)) })
                if (inc.written < inc.size) progress(id, "Receiving ${inc.name}", inc.written, inc.size)
            }
            if (inc.written == inc.size) finish(inc)
        }
    }

    private fun finish(inc: Incoming) {
        incoming.remove(inc.id)
        val sha = inc.part.inputStream().use { s ->
            val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(256 * 1024)
            while (true) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            Crypto.hex(md.digest())
        }
        if (sha != inc.sha) {
            inc.part.delete()
            session.send("file.done", buildJsonObject { put("xfer_id", JsonPrimitive(inc.id)); put("ok", JsonPrimitive(false)); put("error", JsonPrimitive("sha256")) })
            done(inc.id, "${inc.name} arrived damaged and was discarded")
            return
        }
        val saved = runCatching { saveToDownloads(inc) }.onFailure { Log.w("EdexLink", "save", it) }.isSuccess
        inc.part.delete()
        session.send("file.done", buildJsonObject {
            put("xfer_id", JsonPrimitive(inc.id)); put("ok", JsonPrimitive(saved)); put("error", if (saved) JsonNull else JsonPrimitive("space"))
        })
        done(inc.id, if (saved) "${inc.name} saved to Download/eDEX Link" else "Couldn't save ${inc.name}")
    }

    private fun saveToDownloads(inc: Incoming) {
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, inc.name); put(MediaStore.Downloads.MIME_TYPE, inc.mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/eDEX Link")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("insert failed")
            context.contentResolver.openOutputStream(uri)!!.use { out -> inc.part.inputStream().use { it.copyTo(out) } }
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "eDEX Link").apply { mkdirs() }
            inc.part.copyTo(File(dir, inc.name), overwrite = true)
        }
    }

    fun reject(id: String, reason: String) =
        session.send("file.reject", buildJsonObject { put("xfer_id", JsonPrimitive(id)); put("reason", JsonPrimitive(reason)) })

    private fun sanitize(n: String) = n.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").take(180).ifBlank { "file" }

    fun handle(t: String, b: JsonObject) {
        val id = b["xfer_id"]?.jsonPrimitive?.content ?: return
        when (t) {
            "file.offer" -> onOffer(b)
            "file.accept" -> outgoing[id]?.let { o ->
                o.acked = (b["offset"]?.jsonPrimitive?.longOrNull ?: 0).coerceIn(0, o.size); o.accepted = true; pump(o)
            }
            "file.progress" -> outgoing[id]?.let { o ->
                o.acked = (b["received"]?.jsonPrimitive?.longOrNull ?: o.acked).coerceIn(0, o.size)
                if (!o.quiet && o.acked < o.size) { if (o.trickle) notifyTrickle(o) else progress(id, "Sending ${o.name}", o.acked, o.size) }
                if (o.job?.isActive != true && !o.sentAll && o.acked < o.size) pump(o)
            }
            "file.done" -> outgoing.remove(id)?.let { o ->
                o.job?.cancel(); o.file.delete(); reserved.remove(id)
                val ok = b["ok"]?.jsonPrimitive?.content == "true"
                if (!o.quiet) done(id, if (ok) "${o.name} sent to the laptop" else "Sending ${o.name} failed")
            }
            "file.reject" -> outgoing.remove(id)?.let { o ->
                o.job?.cancel(); o.file.delete(); reserved.remove(id)
                if (!o.quiet) done(id, "The laptop declined ${o.name}")
            }
            "file.cancel" -> stopTransfer(id, "cancelled on the laptop")
        }
    }

    /** The Cancel action on a progress notification: tell the laptop and stop. */
    fun cancel(id: String) {
        if (outgoing[id] == null && incoming[id] == null) { clear(id); return }
        session.send("file.cancel", buildJsonObject { put("xfer_id", JsonPrimitive(id)) })
        stopTransfer(id, "cancelled")
    }

    private fun stopTransfer(id: String, why: String) {
        val o = outgoing.remove(id)
        val inc = incoming.remove(id)
        if (o != null) {
            o.job?.cancel(); o.file.delete(); reserved.remove(id)
            if (!o.quiet) done(id, "Sending ${o.name}: $why")
        }
        if (inc != null) {
            synchronized(inc) { inc.part.delete() }
            done(id, "Receiving ${inc.name}: $why")
        }
        if (o == null && inc == null) clear(id) // nothing tracked any more: just make sure no progress bar is left
    }

    /**
     * The link stopped (service stop, unpair): stop the pumps and remove every progress notification. Partial
     * incoming files stay, so the same content resumes next time; outgoing copies are dropped.
     */
    fun stop() {
        scope.coroutineContext[Job]?.cancel()
        outgoing.values.forEach { it.file.delete() }
        outgoing.clear(); incoming.clear(); reserved.clear()
        lastPost.keys.toList().forEach { clear(it) }
    }

    /** After a link switch: restart outgoing pumps from what the laptop holds. */
    fun onLinksChanged() {
        outgoing.values.filter { it.accepted && it.acked < it.size }.forEach { if (it.job?.isActive != true) { it.sentAll = false; pump(it) } }
    }

    private fun notifyTrickle(o: Outgoing) {
        if (o.quiet) return
        val mins = (BulkPlanner.etaS(o.size - o.acked, session.btThroughput.bytesPerS()) + 59) / 60
        progress(o.id, "Sending ${o.name} over Bluetooth · about $mins min left", o.acked, o.size)
    }

    /** A transfer is running: an outgoing pump is active, or incoming chunks moved in the last 2 minutes. */
    fun busy(): Boolean = outgoing.values.any { it.job?.isActive == true } ||
        (incoming.values.any { it.written < it.size } && System.currentTimeMillis() - session.lastBulkMs < 120_000)

    // Notifications are tagged per transfer (one fixed id), so they never collide with other features' ids.
    private fun builder(title: String) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(title).setSilent(true)

    private fun channel() =
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "eDEX Link transfers", NotificationManager.IMPORTANCE_LOW))

    /**
     * An ongoing progress notification with a Cancel action. Posts are throttled (Android drops updates
     * above ~5/s), and a timeout removes it should a transfer stall with nothing left to end it.
     */
    private fun progress(xfer: String, title: String, done: Long, total: Long) {
        if (total <= 0) return
        val now = System.currentTimeMillis()
        val last = lastPost[xfer]
        if (last != null && now - last < 500) return
        lastPost[xfer] = now
        channel()
        val cancel = PendingIntent.getBroadcast(context, xfer.hashCode(), Intent(context, CancelReceiver::class.java).putExtra(EXTRA_XFER, xfer),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(tag(xfer), NOTIFICATION_ID, builder(title).setProgress(1000, (done.coerceIn(0, total) * 1000 / total).toInt(), false)
            .setOngoing(true).setTimeoutAfter(STALL_TIMEOUT_MS)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancel).build())
    }

    /** The final state: the progress notification is removed and a fresh, dismissable one posted (never dropped as an update). */
    private fun done(xfer: String, title: String) {
        clear(xfer)
        channel()
        nm.notify(tag(xfer), NOTIFICATION_ID, builder(title).setAutoCancel(true).build())
    }

    private fun clear(xfer: String) { lastPost.remove(xfer); nm.cancel(tag(xfer), NOTIFICATION_ID) }

    class CancelReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getStringExtra(EXTRA_XFER) ?: return
            dev.nullsect0r.edex.link.LinkRuntime.features?.files?.cancel(id)
                ?: context.getSystemService(NotificationManager::class.java).cancel(tag(id), NOTIFICATION_ID)
        }
    }

    private companion object {
        const val EXTRA_XFER = "xfer_id"
        const val CHANNEL = "edex_link_files"
        const val NOTIFICATION_ID = 4786
        const val STALL_TIMEOUT_MS = 10 * 60_000L
        fun tag(xfer: String) = "edexlink-xfer:$xfer"
    }
}
