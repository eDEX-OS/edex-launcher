package de.mm20.launcher2.debug

import android.util.Log

// This class does nothing in release builds
fun initDebugMode() {
    Log.d("MM20", "MM20Launcher2 is running in debug mode.")
    // eDEX: StrictMode is set up by the debug-only DebugStrictMode provider (app/ui/src/debug).
}
