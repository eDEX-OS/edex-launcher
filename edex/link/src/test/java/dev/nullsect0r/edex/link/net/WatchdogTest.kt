// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream

class WatchdogTest {
    @Test fun blockedReadIsAbortedByClosing() {
        // Like a BluetoothSocket: a blocked read throws once the socket is closed from another thread.
        java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val sock = java.net.Socket(server.inetAddress, server.localPort)
            val peer = server.accept()
            val start = System.nanoTime()
            try {
                Watchdog.guard(200, "hello", { sock.close() }) { sock.getInputStream().read() }
                fail("should time out")
            } catch (e: IOException) {
                assertTrue(e.message!!, e.message!!.contains("hello timed out"))
            }
            assertTrue((System.nanoTime() - start) / 1_000_000 < 5_000)
            peer.close()
        }
    }

    @Test fun fastBlockIsNotAborted() {
        var aborted = false
        assertEquals(42, Watchdog.guard(100, "x", { aborted = true }) { 42 })
        Thread.sleep(250)
        assertTrue("timer cancelled", !aborted)
    }

    @Test fun ordinaryFailurePassesThrough() {
        try { Watchdog.guard(10_000, "x", {}) { throw IllegalStateException("boom") }; fail() }
        catch (e: IllegalStateException) { assertEquals("boom", e.message) }
    }

    /** A Bluetooth link whose laptop never says hello: attach would block forever without the guard. */
    @Test fun silentPeerHelloIsBounded() {
        val toUs = PipedOutputStream(); val ourIn = PipedInputStream(toUs)
        val conn = LinkConnection("bt", ourIn, java.io.ByteArrayOutputStream(), java.io.Closeable { ourIn.close(); toUs.close() })
        try { Watchdog.guard(200, "hello over Bluetooth", { conn.close() }) { conn.readFrame() }; fail() }
        catch (e: IOException) { assertTrue(e.message!!.contains("timed out")) }
        assertTrue(conn.isClosed)
    }
}
