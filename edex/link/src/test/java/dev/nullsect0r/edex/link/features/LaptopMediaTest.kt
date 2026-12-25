// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link.features

import android.media.session.PlaybackState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LaptopMediaTest {
    private val state = Json.parseToJsonElement("""{"sessions":[
        {"id":"mpv","app":"mpv","title":"Talk","artist":"","album":"","playing":false,"position_ms":10,"duration_ms":0,"can":["play"]},
        {"id":"spotify","app":"Spotify","title":"Song","artist":"Artist","album":"LP","playing":true,"position_ms":61000,"duration_ms":200000,"can":["play","pause","next","prev","seek"]}
    ]}""").jsonObject

    @Test fun parsesSessions() {
        val s = LaptopMedia.parse(state)
        assertEquals(2, s.size)
        assertEquals(LaptopMediaModel("spotify", "Spotify", "Song", "Artist", "LP", true, 61000, 200000, setOf("play", "pause", "next", "prev", "seek")), s[1])
        assertEquals("Artist · on the laptop", s[1].subtitle)
        assertEquals("on the laptop", s[0].subtitle)
    }

    @Test fun buttonsAndSessionActions() {
        val (mpv, sp) = LaptopMedia.parse(state)
        assertEquals(listOf("prev", "pause", "next"), sp.buttons)
        assertTrue(sp.canSeek)
        val a = sp.sessionActions
        assertTrue(a and PlaybackState.ACTION_SEEK_TO != 0L)
        assertTrue(a and PlaybackState.ACTION_SKIP_TO_NEXT != 0L)
        assertEquals(listOf("play"), mpv.buttons)
        assertFalse(mpv.canSeek) // no duration
        assertEquals(0L, mpv.sessionActions and PlaybackState.ACTION_SEEK_TO)
        assertEquals(0L, mpv.sessionActions and PlaybackState.ACTION_SKIP_TO_NEXT)
    }

    @Test fun pickMostRecentPlaying() {
        val now = LaptopMedia.parse(state)
        assertEquals("spotify", LaptopMedia.pick(emptyList(), now, null)!!.id)
        // mpv starts playing while spotify keeps playing: the one that just started wins.
        val later = now.map { if (it.id == "mpv") it.copy(playing = true) else it }
        assertEquals("mpv", LaptopMedia.pick(now, later, "spotify")!!.id)
        // Nothing new: the shown session stays, even when paused.
        val paused = later.map { it.copy(playing = false) }
        assertEquals("mpv", LaptopMedia.pick(later, paused, "mpv")!!.id)
        // The shown one went away: fall back to the first.
        assertEquals("spotify", LaptopMedia.pick(paused, paused.filter { it.id != "mpv" }, "mpv")!!.id)
        assertNull(LaptopMedia.pick(paused, emptyList(), "mpv"))
    }

    @Test fun ignoresBadEntries() {
        val s = LaptopMedia.parse(Json.parseToJsonElement("""{"sessions":[1,{"title":"no id"},{"id":"a"}]}""").jsonObject)
        assertEquals(listOf("a"), s.map { it.id })
        assertTrue(LaptopMedia.parse(Json.parseToJsonElement("{}").jsonObject).isEmpty())
    }
}
