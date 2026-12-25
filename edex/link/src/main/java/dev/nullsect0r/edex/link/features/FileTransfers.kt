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

class FileTransfers(private val context: Context, private val session: LinkSession, private val enabled: () -> Boolean) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w("EdexLink", "file transfer", e) })
    private val outDir = File(context.cacheDir, "edexlink-out").apply { mkdirs() }
    private val inDir = File(context.cacheDir, "edexlink-in").apply { mkdirs() }

    private class Outgoing(val id: String, val file: File, val name: String, val mime: String, val size: Long, val sha: String, val quiet: Boolean = false) {
        @Volatile var acked = 0L
        @Volatile var accepted = false
        /** All bytes went out on a link that stayed up; only a link change (resume) sends again. */
        @Volatile var sentAll = false
        var job: Job? = null
    }
    private class Incoming(val id: String, val name: String, val mime: String, val size: Long, val sha: String, val part: File) {
        @Volatile var written = part.length()
        var lastProgress = 0L
    }

    private val outgoing = ConcurrentHashMap<String, Outgoing>()
    private val incoming = ConcurrentHashMap<String, Incoming>()

    // ---- phone → laptop -------------------------------------------------------------------------------

    /**
     * Copies [uri] (from the share sheet) into app storage so the offer survives restarts, then offers it.
     * [xferId] answers a laptop's file.get (text attachments); those transfers are [notify]-free.
     */
    fun share(uri: Uri, xferId: String? = null, displayName: String? = null, mimeType: String? = null, notify: Boolean = true) = scope.launch {
        if (!enabled()) { xferId?.let { reject(it, "declined") }; return@launch }
        val cr = context.contentResolver
        var name = displayName ?: "file"; var size = -1L
        if (displayName == null) runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) { name = c.getString(0) ?: name; size = c.getLong(1) }
            }
        }
        val id = xferId ?: Crypto.randomId()
        val copy = File(outDir, id)
        val md = MessageDigest.getInstance("SHA-256")
        val copied = runCatching {
            cr.openInputStream(uri)?.use { input -> copy.outputStream().use { out ->
                val buf = ByteArray(256 * 1024)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n); out.write(buf, 0, n) }
            } } != null
        }.onFailure { Log.w("EdexLink", "share: can't read $uri", it) }.getOrDefault(false)
        if (!copied) {
            copy.delete()
            if (xferId != null) reject(xferId, "declined") else notify(id.hashCode(), "Couldn't read $name", -1, 0)
            return@launch
        }
        val o = Outgoing(id, copy, name, mimeType ?: cr.getType(uri) ?: "application/octet-stream", copy.length(), Crypto.hex(md.digest()), quiet = !notify)
        outgoing[id] = o
        if (!o.quiet) notify(id.hashCode(), "Sending $name", 0, o.size, id)
        session.send("file.offer", buildJsonObject {
            put("xfer_id", JsonPrimitive(id)); put("name", JsonPrimitive(name)); put("size", JsonPrimitive(o.size))
            put("mime", JsonPrimitive(o.mime)); put("sha256", JsonPrimitive(o.sha)); put("mtime", JsonPrimitive(System.currentTimeMillis()))
        })
    }

    private fun pump(o: Outgoing) {
        o.job?.cancel()
        o.job = scope.launch {
            var offset = o.acked
            RandomAccessFile(o.file, "r").use { raf ->
                while (isActive && offset < o.size) {
                    val link = session.bulkLink()
                    if (link == null) { delay(1000); offset = o.acked; continue }
                    val chunk = if (link.link == "bt") 16 * 1024 else 256 * 1024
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
        if (!enabled()) { reject(id, "declined"); return }
        val size = b["size"]?.jsonPrimitive?.longOrNull ?: return
        val sha = b["sha256"]?.jsonPrimitive?.content ?: return
        if (inDir.usableSpace < size + 50L * 1024 * 1024) { reject(id, "space"); return }
        // Resume by content: a partial file for the same sha256 keeps its bytes even under a new xfer_id.
        val part = File(inDir, "$sha.part").let { if (it.length() > size) { it.delete(); it } else it }
        val inc = Incoming(id, sanitize(b["name"]?.jsonPrimitive?.content ?: "file"), b["mime"]?.jsonPrimitive?.content ?: "application/octet-stream", size, sha, part)
        incoming[id] = inc
        notify(id.hashCode(), "Receiving ${inc.name}", inc.written, size, id)
        session.send("file.accept", buildJsonObject { put("xfer_id", JsonPrimitive(id)); put("offset", JsonPrimitive(inc.written)) })
        if (inc.written == size) finish(inc)
    }

    /** A chunk (binary frame). Only the next contiguous bytes are written; others wait for the resume. */
    fun onChunk(header: JsonObject, data: ByteArray) {
        val id = header["xfer_id"]?.jsonPrimitive?.content ?: return
        val off = header["offset"]?.jsonPrimitive?.longOrNull ?: return
        val inc = incoming[id] ?: return
        synchronized(inc) {
            if (incoming[id] !== inc || off > inc.written) return
            val skip = (inc.written - off).toInt()
            if (skip >= data.size) return
            RandomAccessFile(inc.part, "rw").use { it.seek(inc.written); it.write(data, skip, data.size - skip) }
            inc.written += data.size - skip
            if (inc.written - inc.lastProgress >= 1_048_576 || inc.written == inc.size) {
                inc.lastProgress = inc.written
                session.send("file.progress", buildJsonObject { put("xfer_id", JsonPrimitive(id)); put("received", JsonPrimitive(inc.written)) })
                notify(id.hashCode(), "Receiving ${inc.name}", inc.written, inc.size, id)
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
            notify(inc.id.hashCode(), "${inc.name} arrived damaged and was discarded", -1, 0)
            return
        }
        val saved = runCatching { saveToDownloads(inc) }.onFailure { Log.w("EdexLink", "save", it) }.isSuccess
        inc.part.delete()
        session.send("file.done", buildJsonObject {
            put("xfer_id", JsonPrimitive(inc.id)); put("ok", JsonPrimitive(saved)); put("error", if (saved) JsonNull else JsonPrimitive("space"))
        })
        notify(inc.id.hashCode(), if (saved) "${inc.name} saved to Download/eDEX Link" else "Couldn't save ${inc.name}", -1, 0)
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
            "file.accept" -> outgoing[id]?.let { it.acked = b["offset"]?.jsonPrimitive?.longOrNull ?: 0; it.accepted = true; pump(it) }
            "file.progress" -> outgoing[id]?.let { o ->
                o.acked = b["received"]?.jsonPrimitive?.longOrNull ?: o.acked
                if (!o.quiet) notify(id.hashCode(), "Sending ${o.name}", o.acked, o.size, id)
                if (o.job?.isActive != true && !o.sentAll && o.acked < o.size) pump(o)
            }
            "file.done" -> outgoing.remove(id)?.let { o ->
                o.job?.cancel(); o.file.delete()
                val ok = b["ok"]?.jsonPrimitive?.content == "true"
                if (!o.quiet) notify(id.hashCode(), if (ok) "${o.name} sent to the laptop" else "Sending ${o.name} failed", -1, 0)
            }
            "file.reject" -> outgoing.remove(id)?.let { o -> o.job?.cancel(); o.file.delete(); if (!o.quiet) notify(id.hashCode(), "The laptop declined ${o.name}", -1, 0) }
            "file.cancel" -> stopTransfer(id, "cancelled on the laptop")
        }
    }

    /** The Cancel action on a progress notification: tell the laptop and stop. */
    fun cancel(id: String) {
        if (outgoing[id] == null && incoming[id] == null) { context.getSystemService(NotificationManager::class.java).cancel(id.hashCode()); return }
        session.send("file.cancel", buildJsonObject { put("xfer_id", JsonPrimitive(id)) })
        stopTransfer(id, "cancelled")
    }

    private fun stopTransfer(id: String, why: String) {
        outgoing.remove(id)?.let { o ->
            o.job?.cancel(); o.file.delete()
            if (!o.quiet) notify(id.hashCode(), "Sending ${o.name}: $why", -1, 0)
        }
        incoming.remove(id)?.let { inc ->
            synchronized(inc) { inc.part.delete() }
            notify(id.hashCode(), "Receiving ${inc.name}: $why", -1, 0)
        }
    }

    /** After a link switch: restart outgoing pumps from what the laptop holds. */
    fun onLinksChanged() {
        outgoing.values.filter { it.accepted && it.acked < it.size }.forEach { if (it.job?.isActive != true) { it.sentAll = false; pump(it) } }
    }

    /** A transfer notification; while [xfer] is in progress it has a progress bar and a Cancel action. */
    private fun notify(id: Int, title: String, done: Long, total: Long, xfer: String? = null) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("edex_link_files", "eDEX Link transfers", NotificationManager.IMPORTANCE_LOW))
        val b = NotificationCompat.Builder(context, "edex_link_files").setSmallIcon(android.R.drawable.stat_sys_download).setContentTitle(title).setSilent(true)
        if (done >= 0 && total > 0) {
            b.setProgress(1000, (done * 1000 / total).toInt(), false).setOngoing(true)
            if (xfer != null) b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", PendingIntent.getBroadcast(context, id,
                Intent(context, CancelReceiver::class.java).putExtra(EXTRA_XFER, xfer), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        }
        nm.notify(id, b.build())
    }

    class CancelReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val id = intent.getStringExtra(EXTRA_XFER) ?: return
            dev.nullsect0r.edex.link.LinkRuntime.features?.files?.cancel(id)
                ?: context.getSystemService(NotificationManager::class.java).cancel(id.hashCode())
        }
    }

    private companion object { const val EXTRA_XFER = "xfer_id" }
}
