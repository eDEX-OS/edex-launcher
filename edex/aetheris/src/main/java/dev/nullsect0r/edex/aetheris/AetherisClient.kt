// SPDX-License-Identifier: AGPL-3.0-or-later
// Client for the Aetheris device API (aetheris-app docs/protocol.md): pairing, chat, stream, channel.
package dev.nullsect0r.edex.aetheris

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.prepareGet
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.request
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.UUID

class AetherisException(val status: Int, message: String) : Exception(message)

/** One server-sent event. */
data class SseEvent(val id: Long?, val event: String?, val data: JsonObject)

/**
 * Line-by-line server-sent-events parser: `id:`, `event:` and `data:` fields (several data lines join with
 * newlines), `:` comments ignored, a blank line dispatches the event when its data is a JSON object.
 */
internal class SseParser {
    private var id: Long? = null
    private var event: String? = null
    private val data = StringBuilder()

    /** Feeds one line (without its terminator); returns the event a blank line completes, if any. */
    fun line(line: String): SseEvent? {
        when {
            line.isEmpty() -> {
                var out: SseEvent? = null
                if (data.isNotEmpty()) {
                    val el: JsonElement? = runCatching { Json.parseToJsonElement(data.toString()) }.getOrNull()
                    if (el is JsonObject) out = SseEvent(id, event, el)
                }
                id = null; event = null; data.clear()
                return out
            }
            line.startsWith(":") -> {}
            line.startsWith("id:") -> id = line.substring(3).trim().toLongOrNull()
            line.startsWith("event:") -> event = line.substring(6).trim()
            line.startsWith("data:") -> {
                if (data.isNotEmpty()) data.append('\n')
                data.append(line.substring(5).trimStart())
            }
        }
        return null
    }
}

class AetherisClient(private val store: AetherisCredentials) {
    private val http = HttpClient(OkHttp) {
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = Long.MAX_VALUE
            socketTimeoutMillis = 45_000 // pings arrive every 15 s
        }
        expectSuccess = false
    }

    /** Held while the token rotates, so a 401 for the old token can't be mistaken for a sign-out. */
    private val rotation = Mutex()

    private fun HttpRequestBuilder.auth() {
        header("Authorization", "Bearer ${store.token ?: throw AetherisException(401, "not paired")}")
    }

    private fun url(path: String) = (store.server ?: throw AetherisException(401, "not paired")) + path

    private suspend fun HttpResponse.json(): JsonObject {
        val text = bodyAsText()
        if (!status.isSuccess()) {
            if (status.value == 401) onUnauthorized(this)
            val msg = runCatching { Json.parseToJsonElement(text).jsonObject["error"]?.jsonPrimitive?.content }
                .getOrNull() ?: status.description
            throw AetherisException(status.value, msg)
        }
        return if (text.isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(text).jsonObject
    }

    /**
     * A 401 signs the launcher out only when it's real: the request carried the current token (not one
     * rotated away meanwhile) and a fresh check with the current token is refused as well. Then the pair
     * screen says the server signed the launcher out.
     */
    private suspend fun onUnauthorized(resp: HttpResponse) {
        val used = resp.request.headers[HttpHeaders.Authorization]?.removePrefix("Bearer ") ?: return
        rotation.withLock {
            val current = store.token ?: return
            if (used != current) return
            val check = runCatching { http.get(url("/api/device/me")) { auth() } }.getOrNull() ?: return
            if (check.status.value == 401 && store.token == current) store.signOut()
        }
    }

    /**
     * Pairs this launcher as its own device. [server] may omit the scheme; https is always used (see
     * [normalise]), whatever the app's cleartext setting, which upstream features need for user servers.
     */
    suspend fun pair(server: String, code: String, name: String = "eDEX Launcher") {
        val base = normalise(server)
        val inst = http.get("$base/api/instance")
        if (!inst.status.isSuccess()) throw AetherisException(inst.status.value, "No Aetheris found at that address. Check it and try again.")
        val r = http.post("$base/api/device/pair") {
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject {
                put("code", code.trim()); put("name", name); put("kind", "android")
            }.toString())
        }
        val text = r.bodyAsText()
        if (!r.status.isSuccess()) {
            throw AetherisException(r.status.value, "Pairing didn't work. Get a new code on the Aetheris website and try again.")
        }
        val o = Json.parseToJsonElement(text).jsonObject
        val device = o["device"]!!.jsonObject
        store.savePairing(
            server = base,
            token = o["token"]!!.jsonPrimitive.content,
            deviceId = device["id"]?.jsonPrimitive?.longOrNull ?: -1,
            instance = o["instance"]?.jsonObject?.get("name")?.jsonPrimitive?.content,
            expiresAt = device["expires_at"]?.jsonPrimitive?.doubleOrNull,
        )
    }

    /** Rotates the token when it is a week old or within a week of expiry. */
    suspend fun rotateIfDue() {
        val week = 7L * 24 * 3600 * 1000
        val exp = store.expiresAt
        val due = System.currentTimeMillis() - store.rotatedAt > week ||
            (exp > 0 && exp * 1000 - System.currentTimeMillis() < week)
        if (due) rotate()
    }

    suspend fun rotate() {
        val failed = rotation.withLock {
            val r = http.post(url("/api/device/rotate")) { auth() }
            if (!r.status.isSuccess()) return@withLock r
            val o = r.json()
            val token = o["token"]?.jsonPrimitive?.content ?: return
            val exp = o["device"]?.jsonObject?.get("expires_at")?.jsonPrimitive?.doubleOrNull
            store.saveToken(token, exp)
            return
        }
        failed.json() // throws; outside the lock so a 401 gets the usual check
    }

    suspend fun me(): JsonObject = http.get(url("/api/device/me")) { auth() }.json()

    suspend fun threads(): JsonArray = http.get(url("/api/a/threads")) { auth() }.json()["threads"]!!.jsonArray

    suspend fun events(thread: String = "main", limit: Int = 100): List<JsonObject> =
        http.get(url("/api/a/threads/${thread.encodeUrl()}/events")) {
            auth(); parameter("limit", limit)
        }.json()["events"]!!.jsonArray.map { it.jsonObject }

    /** A sent message: our client id and the stored event's id (when the server says it). */
    data class Sent(val clientId: String, val eventId: Long?)

    /**
     * Sends [text] to [thread]. [surface] tells the orchestrator where it was asked
     * (`launcher-search` → 1-3 plain sentences, `launcher-chat` → the fallback chat sheet). Servers
     * that don't know the field ignore it; one that rejects it (422) gets the message again without it.
     */
    suspend fun send(text: String, thread: String = "main", surface: String? = null): Sent {
        val clientId = "c-edex-" + UUID.randomUUID().toString().take(12)
        suspend fun post(withSurface: Boolean) = http.post(url("/api/a/threads/${thread.encodeUrl()}/messages")) {
            auth()
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject {
                put("text", text); put("client_id", clientId)
                if (withSurface && surface != null) put("surface", surface)
            }.toString())
        }
        var r = post(true)
        if (r.status.value == 422 && surface != null) r = post(false)
        val o = r.json()
        return Sent(clientId, o["event_id"]?.jsonPrimitive?.longOrNull)
    }

    /** The newest event id in [thread] (to start a stream right after it), or null. */
    suspend fun newestEventId(thread: String = "main"): Long? =
        events(thread, 1).mapNotNull { it["id"]?.jsonPrimitive?.longOrNull }.maxOrNull()

    suspend fun presence(active: Boolean) {
        runCatching {
            http.post(url("/api/device/presence")) {
                auth()
                contentType(ContentType.Application.Json)
                setBody(buildJsonObject { put("client", "edex-launcher"); put("active", active) }.toString())
            }
        }
    }

    suspend fun result(rid: String, status: String, error: String? = null) {
        http.post(url("/api/device/results")) {
            auth()
            contentType(ContentType.Application.Json)
            setBody(buildJsonObject {
                put("rid", rid); put("status", status); if (error != null) put("error", error)
            }.toString())
        }
    }

    /** All thread events (persisted and live deltas). Returns when the connection ends. */
    suspend fun stream(since: Long?, onEvent: suspend (SseEvent) -> Unit) =
        sse(url("/api/a/stream"), mapOf("since" to since?.toString()), onEvent)

    /**
     * The stream's replay since [since], then returns: at the first `: ping` (the server sends what's stored
     * first, then pings every 15 s) or when the caller's timeout cancels it. For the screen-off catch-up.
     */
    suspend fun replay(since: Long, onEvent: suspend (SseEvent) -> Unit) =
        sse(url("/api/a/stream"), mapOf("since" to since.toString()), onEvent, untilPing = true)

    /** The device channel (what Aetheris asks of this device). */
    suspend fun channel(caps: String, onEvent: suspend (SseEvent) -> Unit) =
        sse(url("/api/device/channel"), mapOf("caps" to caps), onEvent)

    private suspend fun sse(u: String, params: Map<String, String?>, onEvent: suspend (SseEvent) -> Unit, untilPing: Boolean = false) {
        http.prepareGet(u) {
            auth()
            header("Accept", "text/event-stream")
            params.forEach { (k, v) -> if (v != null) parameter(k, v) }
        }.execute { resp ->
            if (!resp.status.isSuccess()) {
                if (resp.status.value == 401) onUnauthorized(resp)
                throw AetherisException(resp.status.value, "stream ${resp.status.value}")
            }
            val ch = resp.bodyAsChannel()
            val parser = SseParser()
            while (true) {
                val line = ch.readUTF8Line() ?: break
                if (untilPing && line.startsWith(": ping")) break
                parser.line(line)?.let { onEvent(it) }
            }
        }
    }

    companion object {
        fun normalise(server: String): String {
            var s = server.trim().trimEnd('/')
            s = s.removePrefix("http://").removePrefix("https://")
            return "https://$s"
        }

        private fun String.encodeUrl() = java.net.URLEncoder.encode(this, "UTF-8").replace("+", "%20")

        @Volatile private var instance: AetherisClient? = null
        fun get(store: AetherisStore): AetherisClient =
            instance ?: synchronized(this) { instance ?: AetherisClient(store).also { instance = it } }
    }
}

fun JsonObject.str(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content
