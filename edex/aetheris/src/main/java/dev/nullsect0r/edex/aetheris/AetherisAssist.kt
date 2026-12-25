// SPDX-License-Identifier: AGPL-3.0-or-later
// Inline answers in the launcher search: ask from the search bar, show the streamed answer in place.
package dev.nullsect0r.edex.aetheris

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonObject

object AetherisAssist {
    const val SURFACE_SEARCH = "launcher-search"
    const val SURFACE_CHAT = "launcher-chat"
    const val THREAD = "main"

    enum class Status { Sending, Working, Answered, Failed }

    data class State(
        val query: String,
        val status: Status,
        val answer: String = "",
        val error: String? = null,
        val thread: String = THREAD,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private val _state = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = _state

    fun dismiss() {
        job?.cancel(); job = null
        _state.value = null
    }

    /** Asks [query] with surface `launcher-search`; the answer streams into [state]. */
    fun ask(context: Context, query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        job?.cancel()
        val store = AetherisStore.get(context)
        if (!store.paired.value) {
            _state.value = State(q, Status.Failed, error = "Pair the launcher with Aetheris first (Settings → Integrations → Aetheris).")
            return
        }
        _state.value = State(q, Status.Sending)
        job = scope.launch {
            val client = AetherisClient.get(store)
            try {
                val since = client.newestEventId(THREAD)
                var clientId: String? = null
                var ourId: Long? = null
                var ourTurn: String? = null
                val answer = StringBuilder()
                val done = withTimeoutOrNull(180_000) {
                    var finished = false
                    val streamJob = launch {
                        while (!finished) {
                            runCatching {
                                client.stream(since) { ev ->
                                    if (finished) throw StopStream
                                    val e = ev.data
                                    if (e.str("thread") != THREAD) return@stream
                                    val d = e["data"]?.jsonObject
                                    when (e.str("kind")) {
                                        "message" -> {
                                            val role = d?.str("role")
                                            if (role == "user" && clientId != null && d.str("client_id") == clientId) {
                                                ourId = ev.id
                                            } else if (role == "assistant" && ourId != null && (ev.id ?: 0) > ourId!! &&
                                                (ourTurn == null || e.str("turn") == null || e.str("turn") == ourTurn)
                                            ) {
                                                answer.clear(); answer.append(d.str("text") ?: "")
                                                _state.value = State(q, Status.Answered, answer.toString())
                                                finished = true
                                                throw StopStream
                                            }
                                        }
                                        "turn_start" -> if (ourId != null && ourTurn == null && (ev.id ?: 0) > ourId!!) {
                                            ourTurn = e.str("turn")
                                            _state.value = State(q, Status.Working)
                                        }
                                        "text_delta" -> if (ourTurn != null && e.str("turn") == ourTurn) {
                                            answer.append(d?.str("text") ?: "")
                                            _state.value = State(q, Status.Working, answer.toString())
                                        }
                                        "turn_end" -> if (ourTurn != null && e.str("turn") == ourTurn && answer.isNotEmpty()) {
                                            // The final message normally follows; keep the streamed text meanwhile.
                                            _state.value = State(q, Status.Working, answer.toString())
                                        }
                                    }
                                }
                            }
                            if (!finished) delay(1500)
                        }
                    }
                    delay(250) // let the stream connect before the question goes out
                    val sent = client.send(q, THREAD, SURFACE_SEARCH)
                    clientId = sent.clientId
                    if (sent.eventId != null) ourId = sent.eventId
                    if (_state.value?.status == Status.Sending) _state.value = State(q, Status.Working)
                    streamJob.join()
                    true
                }
                if (done == null) {
                    _state.value = State(q, if (answer.isEmpty()) Status.Failed else Status.Answered, answer.toString(),
                        error = if (answer.isEmpty()) "No answer yet. Open it in the app to keep waiting." else null)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val signedOut = e is AetherisException && e.status == 401 && !store.paired.value
                _state.value = State(q, Status.Failed, error = if (signedOut) {
                    "Aetheris signed this launcher out. Pair again in Settings → Integrations → Aetheris."
                } else {
                    "Couldn't reach Aetheris. Check your connection and try again."
                })
            }
        }
    }

    private object StopStream : RuntimeException() {
        private fun readResolve(): Any = StopStream
        override fun fillInStackTrace(): Throwable = this
    }
}
