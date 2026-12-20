// SPDX-License-Identifier: AGPL-3.0-or-later
// Debug builds only: post an Aetheris notification from adb to test where tapping it lands.
//   adb shell am broadcast -n <pkg>/de.mm20.launcher2.ui.edex.DebugAetherisNotify --es thread project:lapboard
package de.mm20.launcher2.ui.edex

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dev.nullsect0r.edex.aetheris.AetherisRuntime

class DebugAetherisNotify : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val thread = intent.getStringExtra("thread") ?: "main"
        AetherisRuntime.notify(context, thread.hashCode(), "Test: $thread", "Debug notification for $thread", high = false, thread = thread)
    }
}
