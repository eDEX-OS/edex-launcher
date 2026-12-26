// SPDX-License-Identifier: AGPL-3.0-or-later
// TcpDialer's bounded handshake (p2p-review #3): a peer that accepts but never answers can't hold the dial.
package dev.nullsect0r.edex.link.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

class DialersTest {
    private fun silentServer() = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).also { ss ->
        Thread { runCatching { while (true) ss.accept() } }.apply { isDaemon = true }.start()
    }

    /** The "handshake" here is a read of the server's first byte, which never comes. */
    @Test fun handshakeReadTimesOut() {
        silentServer().use { ss ->
            val t0 = System.currentTimeMillis()
            val e = runCatching {
                TcpDialer.open("p2p", "127.0.0.1", ss.localPort, 2_000, handshakeMs = 300) { s -> s.getInputStream().read(); s }
            }.exceptionOrNull()
            assertTrue("got $e", e is SocketTimeoutException)
            assertTrue(System.currentTimeMillis() - t0 < 3_000)
        }
    }

    /** After the hello the read timeout is lifted: an idle link must not time out. */
    @Test fun handshakeDoneLiftsTheTimeout() {
        silentServer().use { ss ->
            var sock: Socket? = null
            val conn = TcpDialer.open("p2p", "127.0.0.1", ss.localPort, 2_000, handshakeMs = 300) { s -> sock = s; s }
            assertEquals(300, sock!!.soTimeout)
            conn.handshakeDone()
            assertEquals(0, sock!!.soTimeout)
            sock!!.close()
        }
    }
}
