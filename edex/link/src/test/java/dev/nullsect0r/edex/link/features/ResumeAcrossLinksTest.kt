// SPDX-License-Identifier: AGPL-3.0-or-later
// Resume offsets across link switches: a sender loop shaped like FileTransfers.pump (BulkPlanner picks the link,
// FileChecks.nextOffset resumes at the ack on a switch) against a receiver that keeps only contiguous bytes
// (FileChecks.slice, as onChunk). Links lose whatever was in flight when they drop.
package dev.nullsect0r.edex.link.features

import dev.nullsect0r.edex.link.net.BulkPlanner
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import kotlin.random.Random

class ResumeAcrossLinksTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    /** One connection (a reconnect of the same transport is a new object, as a new LinkConnection is). */
    private class Conn(val link: String) {
        val inFlight = ArrayDeque<Pair<Long, ByteArray>>()
        var alive = true
    }

    private class Receiver(val size: Long) {
        val data = ByteArray(size.toInt())
        var written = 0L
        var acked = 0L
        var overflow = false
        var skipped = 0
        fun onChunk(off: Long, bytes: ByteArray) {
            when (val s = FileChecks.slice(written, size, off, bytes.size)) {
                FileChecks.Slice.Skip -> skipped++
                FileChecks.Slice.Overflow -> overflow = true
                is FileChecks.Slice.Write -> { System.arraycopy(bytes, s.skip, data, written.toInt(), s.count); written += s.count }
            }
        }
    }

    /**
     * Runs the transfer. [script] is called before each step with the step number and may swap the open links.
     * Each step the sender puts one chunk on the planned link; [latency] chunks stay in flight per connection;
     * the receiver's ack (file.progress) reaches the sender every [ackEvery] steps.
     */
    private fun run(
        file: ByteArray, latency: Int = 3, ackEvery: Int = 4, maxSteps: Int = 100_000,
        script: (step: Int, open: MutableMap<String, Conn>) -> Unit,
    ): Pair<Receiver, Int> {
        val rx = Receiver(file.size.toLong())
        val open = mutableMapOf<String, Conn>()
        var offset = 0L
        var lastLink: Conn? = null
        var switches = 0
        var step = 0
        while (rx.written < file.size && step < maxSteps) {
            script(step, open)
            // Dropped links lose what was in flight.
            open.values.filter { !it.alive }.forEach { it.inFlight.clear() }
            open.entries.removeAll { !it.value.alive }
            // Deliver what has arrived.
            for (c in open.values) while (c.inFlight.size > latency) c.inFlight.removeFirst().let { rx.onChunk(it.first, it.second) }
            if (step % ackEvery == 0) rx.acked = rx.written
            step++
            if (offset >= file.size) {
                // pump ended (sentAll); a link change makes the laptop answer with its offset again: resume.
                if (lastLink != null && open.values.none { it === lastLink }) { offset = rx.acked; lastLink = null } else {
                    for (c in open.values) while (c.inFlight.isNotEmpty()) c.inFlight.removeFirst().let { rx.onChunk(it.first, it.second) }
                    continue
                }
            }
            val plan = BulkPlanner.plan(file.size - offset, file.size.toLong(), BulkPlanner.DEFAULT_BULK_MAX_BT_BYTES,
                open.keys, p2pAllowed = false, relayAllowed = false, triedP2p = true, triedRelay = true)
            val name = when (plan) {
                BulkPlanner.Plan.Wait -> { offset = rx.acked; lastLink = null; continue }
                is BulkPlanner.Plan.Send -> plan.link
                is BulkPlanner.Plan.Trickle -> "bt"
                else -> error("unexpected $plan")
            }
            val conn = open.getValue(name)
            val next = FileChecks.nextOffset(lastLink, conn, offset, rx.acked)
            if (lastLink != null && lastLink !== conn) switches++
            offset = next
            lastLink = conn
            val n = minOf(BulkPlanner.chunkBytes(conn.link).toLong(), file.size - offset).toInt()
            conn.inFlight.addLast(offset to file.copyOfRange(offset.toInt(), offset.toInt() + n))
            offset += n
        }
        assertTrue("transfer stalled at ${rx.written}/${file.size}", rx.written == file.size.toLong())
        return rx to switches
    }

    private val file = Random(7).nextBytes(3 * 1024 * 1024 + 123)

    @Test fun lanThenBtThenLanAgainDeliversEveryByteOnce() {
        val (rx, switches) = run(file) { step, open ->
            when (step) {
                0 -> { open["lan"] = Conn("lan"); open["bt"] = Conn("bt") }
                5 -> open.getValue("lan").alive = false // Wi-Fi drops with chunks in flight: BT carries on
                60 -> open["lan"] = Conn("lan") // LAN back (a new connection): faster, switch again
            }
        }
        assertArrayEquals(file, rx.data)
        assertEquals(false, rx.overflow)
        assertEquals(2, switches)
    }

    @Test fun reconnectOfTheSameTransportCountsAsASwitch() {
        val (rx, switches) = run(file) { step, open ->
            when (step) {
                0 -> open["relay"] = Conn("relay")
                // New relay epoch: a new TLS connection under the same name replaces the old one between two
                // chunks (what was in flight on the old one is gone with it).
                4 -> open["relay"] = Conn("relay")
            }
        }
        assertArrayEquals(file, rx.data)
        assertEquals(1, switches)
    }

    @Test fun aGapWithNoLinkResumesFromTheAckWithoutCountingAsASwitch() {
        // Dropped, then back a step later: the Wait in between already reset to the ack (lastLink = null).
        val (rx, switches) = run(file) { step, open ->
            when (step) {
                0 -> open["relay"] = Conn("relay")
                4 -> open.getValue("relay").alive = false
                5 -> open["relay"] = Conn("relay")
            }
        }
        assertArrayEquals(file, rx.data)
        assertEquals(0, switches)
    }

    @Test fun allLinksGoneWaitsThenResumesFromTheAck() {
        val (rx, _) = run(file) { step, open ->
            when (step) {
                0 -> open["lan"] = Conn("lan")
                3 -> open.getValue("lan").alive = false
                10 -> open["tailnet"] = Conn("tailnet")
            }
        }
        assertArrayEquals(file, rx.data)
    }

    @Test fun staleAckResendsBytesTheReceiverAlreadyHasWithoutCorruption() {
        // Acks arrive rarely: after the switch the sender goes back further than needed; the receiver skips
        // or trims the repeats (slice Write.skip) rather than writing them twice.
        val (rx, _) = run(file, latency = 1, ackEvery = 50) { step, open ->
            when (step) {
                0 -> { open["lan"] = Conn("lan"); open["bt"] = Conn("bt") }
                9 -> open.getValue("lan").alive = false
            }
        }
        assertArrayEquals(file, rx.data)
        assertTrue("expected repeats to be skipped", rx.skipped > 0)
    }

    @Test fun manyRandomSwitchesNeverStallOrOverflow() {
        val r = Random(42)
        val names = listOf("lan", "bt", "relay", "tailnet", "p2p")
        for (round in 0 until 20) {
            val (rx, _) = run(file, latency = r.nextInt(0, 6), ackEvery = r.nextInt(1, 10)) { step, open ->
                if (step == 0) open["bt"] = Conn("bt")
                if (step % 7 == 3) {
                    val n = names[r.nextInt(names.size)]
                    val c = open[n]
                    if (c != null && open.size > 1) c.alive = false else open[n] = Conn(n)
                }
            }
            assertArrayEquals("round $round", file, rx.data)
            assertEquals(false, rx.overflow)
        }
    }

    @Test fun withoutResumeASwitchWouldLeaveAGap() {
        // Why nextOffset exists: carrying on at the old offset after the in-flight chunks were lost leaves a gap
        // the contiguous-only receiver never fills.
        val rx = Receiver(1000)
        rx.onChunk(0, ByteArray(100))              // delivered on lan
        // 100..300 were in flight on lan and lost; the sender would continue at 300 on bt:
        rx.onChunk(300, ByteArray(100))
        assertEquals(100L, rx.written)
        assertEquals(1, rx.skipped)
        val lan = Any(); val bt = Any()
        assertEquals(100L, FileChecks.nextOffset(lan, bt, offset = 300, acked = 100))
    }
}
