// SPDX-License-Identifier: AGPL-3.0-or-later
// Debug builds only (registered in src/debug/AndroidManifest.xml): StrictMode for the whole process.
// A ContentProvider is created before Application.onCreate, so Koin startup and everything after it
// is covered. Violations are only logged: `adb logcat -s StrictMode`.
package de.mm20.launcher2.ui.edex

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.StrictMode

class DebugStrictMode : ContentProvider() {
    override fun onCreate(): Boolean {
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectAll()
                .penaltyLog()
                .build()
        )
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy.Builder()
                .detectLeakedClosableObjects()
                .detectLeakedRegistrationObjects()
                .detectActivityLeaks()
                .detectLeakedSqlLiteObjects()
                .apply { if (Build.VERSION.SDK_INT >= 31) detectUnsafeIntentLaunch() }
                .penaltyLog()
                .build()
        )
        return true
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?): Int = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?): Int = 0
}
