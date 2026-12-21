// SPDX-License-Identifier: AGPL-3.0-or-later
// Find my phone (PROTOCOL §9.5): ring at full volume on the alarm stream (through Do Not Disturb when
// allowed), flash the torch, and show a Stop notification. find.state goes back to the laptop.
package dev.nullsect0r.edex.link.features

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import dev.nullsect0r.edex.link.net.LinkSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

class FindPhone(private val context: Context, private val session: LinkSession) {
    private var player: MediaPlayer? = null
    private var torch: Job? = null
    private var savedVolume = -1
    private val scope = CoroutineScope(Dispatchers.Default + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.w("EdexLink", "uncaught", e) })

    val ringing get() = player != null

    fun set(on: Boolean) { if (on) ring() else stop() }

    private fun ring() {
        if (player != null) return
        instance = this
        val audio = context.getSystemService(AudioManager::class.java)
        savedVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(context, uri); isLooping = true; prepare(); start()
            }
        }.getOrNull()
        torch = scope.launch {
            val cm = context.getSystemService(CameraManager::class.java)
            val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true } ?: return@launch
            var on = false
            while (isActive) { on = !on; runCatching { cm.setTorchMode(id, on) }; delay(400) }
        }
        showNotification()
        report()
    }

    fun stop() {
        player?.runCatching { stop(); release() }; player = null
        torch?.cancel(); torch = null
        runCatching {
            val cm = context.getSystemService(CameraManager::class.java)
            cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }?.let { cm.setTorchMode(it, false) }
        }
        if (savedVolume >= 0) runCatching { context.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0) }
        savedVolume = -1
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        report()
    }

    private fun report() = session.send("find.state", buildJsonObject { put("ringing", JsonPrimitive(ringing)) })

    /** Whether the laptop is ringing: set when we ask, corrected by its find.state, cleared after its 30 s limit. */
    val laptopRinging = MutableStateFlow(false)
    private var laptopTimeout: Job? = null

    /** Ring the laptop (the reverse direction). */
    fun ringLaptop(on: Boolean) {
        session.send("find.ring", buildJsonObject { put("on", JsonPrimitive(on)) })
        setLaptopRinging(on)
    }

    fun toggleLaptopRing() = ringLaptop(!laptopRinging.value)

    fun onLaptopState(ringing: Boolean) = setLaptopRinging(ringing)

    private fun setLaptopRinging(on: Boolean) {
        laptopTimeout?.cancel()
        laptopRinging.value = on
        if (on) laptopTimeout = scope.launch { delay(35_000); laptopRinging.value = false }
    }

    private fun showNotification() {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Find my phone", NotificationManager.IMPORTANCE_HIGH))
        val stop = PendingIntent.getBroadcast(context, 1, Intent(context, StopReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(NOTIFICATION_ID, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Your laptop is looking for this phone")
            .setContentText("Tap to stop ringing")
            .setPriority(NotificationCompat.PRIORITY_MAX).setCategory(NotificationCompat.CATEGORY_ALARM)
            .setContentIntent(stop).setDeleteIntent(stop).setOngoing(true)
            .addAction(0, "Stop", stop).build())
    }

    class StopReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { instance?.stop() }
    }

    companion object {
        private const val CHANNEL = "edex_link_find"
        private const val NOTIFICATION_ID = 4784
        @Volatile private var instance: FindPhone? = null
    }
}
