// SPDX-License-Identifier: AGPL-3.0-or-later
package dev.nullsect0r.edex.link

import android.app.NotificationManager
import android.media.AudioManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusTest {
    @Test fun wifiWinsAndMapsRssiToBars() {
        val s = DeviceStatus.of(wifi = true, cell = false, wifiRssi = -60, cellLevel = 1, carrier = "Mint",
            filter = NotificationManager.INTERRUPTION_FILTER_ALL, ringerMode = AudioManager.RINGER_MODE_NORMAL)
        assertEquals(DeviceStatus("wifi", 3, "Mint", false, "normal"), s)
        assertEquals(Json.parseToJsonElement("""{"network":"wifi","signal":3,"carrier":"Mint","dnd":false,"ringer":"normal"}""").jsonObject, s.toJson())
    }

    @Test fun cellUsesTelephonyLevelClamped() {
        val s = DeviceStatus.of(false, true, null, 7, null, NotificationManager.INTERRUPTION_FILTER_PRIORITY, AudioManager.RINGER_MODE_VIBRATE)
        assertEquals(DeviceStatus("cell", 4, "", true, "vibrate"), s)
    }

    @Test fun noNetwork() {
        val s = DeviceStatus.of(false, false, -40, 3, "X", NotificationManager.INTERRUPTION_FILTER_NONE, AudioManager.RINGER_MODE_SILENT)
        assertEquals(DeviceStatus("none", 0, "X", true, "silent"), s)
    }

    @Test fun wifiLevels() {
        assertEquals(listOf(4, 4, 3, 2, 1, 0, 0, 0), listOf(-30, -55, -60, -70, -85, -95, null, Int.MIN_VALUE).map { DeviceStatus.wifiLevel(it) })
    }

    @Test fun dndOnlyForNonAllFilters() {
        assertFalse(DeviceStatus.dnd(NotificationManager.INTERRUPTION_FILTER_ALL))
        assertFalse(DeviceStatus.dnd(NotificationManager.INTERRUPTION_FILTER_UNKNOWN))
        assertTrue(DeviceStatus.dnd(NotificationManager.INTERRUPTION_FILTER_ALARMS))
    }

    @Test fun laptopStatus() {
        val l = LaptopInfo.parse(Json.parseToJsonElement("""{"battery":54,"charging":true,"locked":false}""").jsonObject)
        assertEquals(LaptopInfo(54, true, false), l)
        assertEquals("laptop 54 % charging", l.line)
        val desktop = LaptopInfo.parse(Json.parseToJsonElement("""{"battery":null,"charging":null,"locked":true}""").jsonObject)
        assertNull(desktop.battery); assertNull(desktop.charging); assertTrue(desktop.locked)
        assertEquals("", desktop.line)
    }

    @Test fun allowListModes() {
        val blocked = setOf("com.chat"); val allowed = setOf("com.bank")
        assertFalse(NotifFilter.mirrored("com.chat", NotifMode.AllExceptBlocked, blocked, allowed))
        assertTrue(NotifFilter.mirrored("com.other", NotifMode.AllExceptBlocked, blocked, allowed))
        assertTrue(NotifFilter.mirrored("com.bank", NotifMode.AllExceptBlocked, blocked, allowed))
        assertTrue(NotifFilter.mirrored("com.bank", NotifMode.OnlyAllowed, blocked, allowed))
        assertFalse(NotifFilter.mirrored("com.other", NotifMode.OnlyAllowed, blocked, allowed))
        assertFalse(NotifFilter.mirrored("com.chat", NotifMode.OnlyAllowed, blocked, allowed))
    }

    @Test fun privateNotificationsStayUnlessAllowed() {
        assertTrue(NotifFilter.privacyAllows(secret = false, otherProfile = false, mirrorPrivate = false))
        assertFalse(NotifFilter.privacyAllows(secret = true, otherProfile = false, mirrorPrivate = false))
        assertFalse(NotifFilter.privacyAllows(secret = false, otherProfile = true, mirrorPrivate = false))
        assertTrue(NotifFilter.privacyAllows(secret = true, otherProfile = false, mirrorPrivate = true))
        assertTrue(NotifFilter.privacyAllows(secret = false, otherProfile = true, mirrorPrivate = true))
    }

    @Test fun quickActionMatching() {
        assertEquals(LinkQuickAction.entries.toList(), LinkQuickAction.match("laptop"))
        assertEquals(listOf(LinkQuickAction.RingLaptop), LinkQuickAction.match("ring"))
        assertEquals(listOf(LinkQuickAction.RingLaptop), LinkQuickAction.match("Ring my laptop"))
        assertEquals(listOf(LinkQuickAction.SendClipboard), LinkQuickAction.match("clipboard"))
        assertEquals(listOf(LinkQuickAction.SendFile), LinkQuickAction.match("send file"))
        assertEquals(listOf(LinkQuickAction.SendFile), LinkQuickAction.match("send file to laptop"))
        assertEquals(listOf(LinkQuickAction.SendClipboard, LinkQuickAction.SendFile), LinkQuickAction.match("send to laptop"))
        assertEquals(emptyList<LinkQuickAction>(), LinkQuickAction.match("ri"))
        assertEquals(emptyList<LinkQuickAction>(), LinkQuickAction.match("weather"))
        // Everyday words alone don't offer laptop actions (Enter could otherwise send the clipboard).
        for (q in listOf("copy", "paste", "send", "share", "find", "link", "loca", "fil", "clip", "send fi"))
            assertEquals(q, emptyList<LinkQuickAction>(), LinkQuickAction.match(q))
    }
}
