// SPDX-License-Identifier: AGPL-3.0-or-later
// The laptop's players (media.state L→P, PROTOCOL §9.7) as a model for the phone's media notification:
// which session to show, and which transport actions it offers.
package dev.nullsect0r.edex.link.features

import android.media.session.PlaybackState
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

data class LaptopMediaModel(
    val id: String,
    val app: String,
    val title: String,
    val artist: String,
    val album: String,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val can: Set<String>,
) {
    val canToggle get() = "play" in can || "pause" in can
    val canNext get() = "next" in can
    val canPrev get() = "prev" in can
    val canSeek get() = "seek" in can && durationMs > 0

    /** The notification's buttons, in order: prev, play/pause, next (only those the player allows). */
    val buttons: List<String> get() = buildList {
        if (canPrev) add("prev")
        if (canToggle) add(if (playing) "pause" else "play")
        if (canNext) add("next")
    }

    /** One line under the title. */
    val subtitle: String get() = listOf(artist, "on the laptop").filter { it.isNotBlank() }.joinToString(" · ")

    /** PlaybackState actions for the MediaSession (drives Android 13+ media controls and the seek bar). */
    val sessionActions: Long get() {
        var a = 0L
        if ("play" in can) a = a or PlaybackState.ACTION_PLAY
        if ("pause" in can) a = a or PlaybackState.ACTION_PAUSE
        if (canToggle) a = a or PlaybackState.ACTION_PLAY_PAUSE
        if (canNext) a = a or PlaybackState.ACTION_SKIP_TO_NEXT
        if (canPrev) a = a or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (canSeek) a = a or PlaybackState.ACTION_SEEK_TO
        return a
    }
}

object LaptopMedia {
    fun parse(b: JsonObject): List<LaptopMediaModel> = (b["sessions"] as? JsonArray).orEmpty().mapNotNull { e ->
        val s = runCatching { e.jsonObject }.getOrNull() ?: return@mapNotNull null
        fun str(k: String) = s[k]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }?.takeIf { it != "null" } ?: ""
        fun num(k: String) = s[k]?.let { runCatching { it.jsonPrimitive.longOrNull }.getOrNull() } ?: 0L
        LaptopMediaModel(
            id = str("id").ifEmpty { return@mapNotNull null }, app = str("app"), title = str("title"), artist = str("artist"),
            album = str("album"), playing = str("playing") == "true", positionMs = num("position_ms").coerceAtLeast(0),
            durationMs = num("duration_ms").coerceAtLeast(0),
            can = (s["can"] as? JsonArray).orEmpty().mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }.toSet(),
        )
    }

    /**
     * The one session to show: one that just started playing wins; otherwise the one already shown stays
     * while it exists; otherwise the first playing one, else the first one. Null when the laptop has none.
     */
    fun pick(previous: List<LaptopMediaModel>, now: List<LaptopMediaModel>, shownId: String?): LaptopMediaModel? {
        now.firstOrNull { s -> s.playing && previous.none { it.id == s.id && it.playing } }?.let { return it }
        now.firstOrNull { it.id == shownId }?.let { return it }
        return now.firstOrNull { it.playing } ?: now.firstOrNull()
    }
}
