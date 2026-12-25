// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.aetheris

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AnswerMatcherTest {
    private fun ev(id: Long?, kind: String, thread: String = "main", turn: String? = null, data: Map<String, String> = emptyMap()) =
        SseEvent(id, null, buildJsonObject {
            put("thread", JsonPrimitive(thread)); put("kind", JsonPrimitive(kind))
            turn?.let { put("turn", JsonPrimitive(it)) }
            put("data", JsonObject(data.mapValues { JsonPrimitive(it.value) }))
        })

    private fun userMsg(id: Long, clientId: String, thread: String = "main") =
        ev(id, "message", thread, data = mapOf("role" to "user", "client_id" to clientId, "text" to "q"))

    private fun assistant(id: Long, text: String, turn: String? = null, thread: String = "main") =
        ev(id, "message", thread, turn, mapOf("role" to "assistant", "text" to text))

    private fun matcher() = AnswerMatcher("main").apply { clientId = "c-1" }

    @Test fun fullHappyPath() {
        val m = matcher()
        assertNull(m.onEvent(userMsg(10, "c-1")))
        assertEquals(10L, m.ourId)
        assertEquals(AnswerMatcher.Update.Working(""), m.onEvent(ev(11, "turn_start", turn = "t1")))
        assertEquals(AnswerMatcher.Update.Working("Hel"), m.onEvent(ev(null, "text_delta", turn = "t1", data = mapOf("text" to "Hel"))))
        assertEquals(AnswerMatcher.Update.Working("Hello"), m.onEvent(ev(null, "text_delta", turn = "t1", data = mapOf("text" to "lo"))))
        assertEquals(AnswerMatcher.Update.Working("Hello"), m.onEvent(ev(12, "turn_end", turn = "t1")))
        // The final message replaces the streamed text.
        assertEquals(AnswerMatcher.Update.Answered("Hello, world."), m.onEvent(assistant(13, "Hello, world.", "t1")))
    }

    @Test fun ignoresOtherThreads() {
        val m = matcher()
        assertNull(m.onEvent(userMsg(10, "c-1", thread = "side")))
        assertNull(m.ourId)
        m.onEvent(userMsg(10, "c-1"))
        assertNull(m.onEvent(ev(11, "turn_start", thread = "side", turn = "tx")))
        assertNull(m.ourTurn)
        assertNull(m.onEvent(assistant(12, "wrong", thread = "side")))
    }

    @Test fun ignoresOtherClientsMessagesAndEarlierEvents() {
        val m = matcher()
        assertNull(m.onEvent(userMsg(9, "c-other")))
        assertNull(m.ourId)
        // Assistant replies before our echo are someone else's.
        assertNull(m.onEvent(assistant(8, "old answer")))
        m.onEvent(userMsg(10, "c-1"))
        // Events at or before our id don't start our turn or answer us.
        assertNull(m.onEvent(ev(10, "turn_start", turn = "t0")))
        assertNull(m.onEvent(assistant(10, "same id")))
        assertNull(m.ourTurn)
    }

    @Test fun ignoresOtherTurnsOnceOursStarted() {
        val m = matcher()
        m.onEvent(userMsg(10, "c-1"))
        m.onEvent(ev(11, "turn_start", turn = "t1"))
        // A second turn starting doesn't replace ours, and its deltas/end/message are ignored.
        assertNull(m.onEvent(ev(12, "turn_start", turn = "t2")))
        assertEquals("t1", m.ourTurn)
        assertNull(m.onEvent(ev(null, "text_delta", turn = "t2", data = mapOf("text" to "nope"))))
        assertNull(m.onEvent(ev(13, "turn_end", turn = "t2")))
        assertNull(m.onEvent(assistant(14, "t2 answer", "t2")))
        assertEquals(AnswerMatcher.Update.Answered("ours"), m.onEvent(assistant(15, "ours", "t1")))
    }

    @Test fun turnEndWithoutTextIsSilent() {
        val m = matcher()
        m.onEvent(userMsg(10, "c-1")); m.onEvent(ev(11, "turn_start", turn = "t1"))
        assertNull(m.onEvent(ev(12, "turn_end", turn = "t1")))
    }

    @Test fun eventIdFromSendWorksWithoutEcho() {
        val m = AnswerMatcher("main").apply { clientId = "c-1"; ourId = 20 }
        assertEquals(AnswerMatcher.Update.Answered("hi"), m.onEvent(assistant(21, "hi")))
    }

    @Test fun assistantMessageWithoutTurnIsAcceptedOnceOurTurnStarted() {
        val m = matcher()
        m.onEvent(userMsg(10, "c-1")); m.onEvent(ev(11, "turn_start", turn = "t1"))
        assertEquals(AnswerMatcher.Update.Answered("x"), m.onEvent(assistant(12, "x", turn = null)))
    }

    @Test fun echoBeforeClientIdKnownIsMissed() {
        // Documents a race: if the echo arrives before send() returns (clientId still null) and the server
        // doesn't return event_id, ourId never gets set and the answer is never matched (the ask times out).
        val m = AnswerMatcher("main")
        assertNull(m.onEvent(userMsg(10, "c-1")))
        m.clientId = "c-1"
        assertNull(m.onEvent(ev(11, "turn_start", turn = "t1")))
        assertNull(m.onEvent(assistant(12, "lost")))
    }
}
