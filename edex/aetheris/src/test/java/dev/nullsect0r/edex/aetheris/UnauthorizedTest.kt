// SPDX-License-Identifier: AGPL-3.0-or-later
// AetherisClient's 401 handling against a local HTTP server: the launcher signs out only when a request made
// with the current token and a fresh /api/device/me are both refused.
package dev.nullsect0r.edex.aetheris

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

class UnauthorizedTest {
    private class FakeCreds(override val server: String, @Volatile override var token: String?) : AetherisCredentials {
        override val expiresAt = 0.0
        override val rotatedAt = 0L
        @Volatile var signOuts = 0
        override fun savePairing(server: String, token: String, deviceId: Long, instance: String?, expiresAt: Double?) =
            throw UnsupportedOperationException()
        override fun saveToken(token: String, expiresAt: Double?) { this.token = token }
        override fun signOut() { signOuts++; token = null }
    }

    private lateinit var server: HttpServer
    private lateinit var creds: FakeCreds
    private lateinit var client: AetherisClient
    /** "METHOD path token" for every request the server saw. */
    private val seen = CopyOnWriteArrayList<String>()
    /** Per path: the status to answer, and an optional hook run before answering. */
    private val status = mutableMapOf<String, Int>()
    private val hooks = mutableMapOf<String, () -> Unit>()

    @Before fun setUp() {
        server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        server.createContext("/") { ex: HttpExchange ->
            val path = ex.requestURI.path
            seen += "${ex.requestMethod} $path ${ex.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ")}"
            hooks[path]?.invoke()
            val code = status[path] ?: 200
            val body = when {
                code != 200 -> """{"error":"nope"}"""
                path == "/api/device/rotate" -> """{"token":"tok-new","device":{"expires_at":0}}"""
                path == "/api/a/threads" -> """{"threads":[]}"""
                else -> "{}"
            }.toByteArray()
            ex.sendResponseHeaders(code, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        creds = FakeCreds("http://127.0.0.1:${server.address.port}", "tok-a")
        client = AetherisClient(creds)
    }

    @After fun tearDown() { server.stop(0) }

    private fun expect401(block: suspend () -> Unit) = runBlocking {
        try { withTimeout(10_000) { block() }; fail("expected a 401") } catch (e: AetherisException) { assertEquals(401, e.status) }
    }

    @Test fun refusedTwiceSignsOut() {
        status["/api/a/threads"] = 401; status["/api/device/me"] = 401
        expect401 { client.threads() }
        assertEquals(1, creds.signOuts)
        assertEquals(listOf("GET /api/a/threads tok-a", "GET /api/device/me tok-a"), seen.toList())
    }

    @Test fun meStillAcceptedKeepsThePairing() {
        status["/api/a/threads"] = 401 // e.g. a route-level refusal, or a server hiccup
        expect401 { client.threads() }
        assertEquals(0, creds.signOuts)
        assertEquals("tok-a", creds.token)
        assertEquals("GET /api/device/me tok-a", seen.last())
    }

    @Test fun meFailingOtherwiseKeepsThePairing() {
        status["/api/a/threads"] = 401; status["/api/device/me"] = 503
        expect401 { client.threads() }
        assertEquals(0, creds.signOuts)
    }

    @Test fun meUnreachableKeepsThePairing() {
        status["/api/a/threads"] = 401
        hooks["/api/device/me"] = { throw RuntimeException("connection drops") } // server hangs up, no response
        expect401 { client.threads() }
        assertEquals(0, creds.signOuts)
    }

    @Test fun refusalOfARotatedAwayTokenIsIgnored() {
        status["/api/a/threads"] = 401; status["/api/device/me"] = 401
        // The token rotates while the request is in flight: the 401 is for the old one.
        hooks["/api/a/threads"] = { creds.token = "tok-b" }
        expect401 { client.threads() }
        assertEquals(0, creds.signOuts)
        assertEquals("tok-b", creds.token)
        assertTrue("no /me check for a stale token", seen.none { it.startsWith("GET /api/device/me") })
    }

    @Test fun tokenRotatingDuringTheMeCheckIsNotASignOut() {
        status["/api/a/threads"] = 401; status["/api/device/me"] = 401
        hooks["/api/device/me"] = { creds.token = "tok-b" }
        expect401 { client.threads() }
        assertEquals(0, creds.signOuts)
    }

    @Test fun streamRefusedTwiceSignsOut() {
        status["/api/a/stream"] = 401; status["/api/device/me"] = 401
        expect401 { client.stream(null) { fail("no events expected") } }
        assertEquals(1, creds.signOuts)
    }

    @Test fun streamRefusedOnceKeepsThePairing() {
        status["/api/a/stream"] = 401
        expect401 { client.stream(null) { fail("no events expected") } }
        assertEquals(0, creds.signOuts)
    }

    /** A refused rotation is checked outside the rotation lock (no deadlock) and signs out when /me agrees. */
    @Test fun refusedRotationSignsOutWithoutDeadlock() {
        status["/api/device/rotate"] = 401; status["/api/device/me"] = 401
        expect401 { client.rotate() }
        assertEquals(1, creds.signOuts)
    }

    @Test fun rotationSavesTheNewTokenAndLaterRequestsUseIt() = runBlocking {
        client.rotate()
        assertEquals("tok-new", creds.token)
        client.threads()
        assertEquals("GET /api/a/threads tok-new", seen.last())
        assertEquals(0, creds.signOuts)
    }
}
