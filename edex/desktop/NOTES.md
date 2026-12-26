<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
# eDEX desktop on external displays — working notes (branch `desktop`)

Code: `app/ui/src/main/java/de/mm20/launcher2/ui/edex/desktop/` (manifest entries in `app/ui/src/main/AndroidManifest.xml`).

## Route
1. **SECONDARY_HOME** (primary): `EdexDesktopActivity` (launchMode singleTop, own taskAffinity, resizeable) with the
   `SECONDARY_HOME` filter on the alias `EdexSecondaryHome`. AOSP `RootWindowContainer.resolveSecondaryHomeActivity`
   looks for a SECONDARY_HOME activity in the *default home app's package* unless the device overlay sets
   `config_useSystemProvidedLauncherForSecondary=true` (then it uses the system's own secondary launcher).
   singleTask/singleInstance are rejected for secondary displays (needs one instance per display).
2. **Fallback**: setting "open on external displays automatically" — the phone launcher's DisplayListener starts the
   desktop activity on the new display with `ActivityOptions.setLaunchDisplayId` (home app is exempt from background
   activity-start limits). Manual button in settings too.
3. Apps open on the external display with `LauncherApps.startMainActivity(..., ActivityOptions.setLaunchDisplayId
   + setLaunchBounds)`. Bounds only take effect if the display is in freeform (desktop windowing) mode.

## Feasibility findings (AOSP main, Dec 2026; fb = android.googlesource.com/platform/frameworks/base/+/refs/heads/main)
- `RootWindowContainer.resolveSecondaryHomeActivity` (fb/services/core/java/com/android/server/wm/RootWindowContainer.java):
  resolves the default HOME; if one is set (not ResolverActivity) it asks
  `ActivityTaskManagerService.getSecondaryHomeIntent(defaultHomePackage)` and resolves SECONDARY_HOME activities in
  that package (prefers the same class name, else the first). If none, or it fails `canStartHomeOnDisplayArea`,
  it silently falls back to `config_secondaryHomePackage`.
- `getSecondaryHomeIntent`: if `config_useSystemProvidedLauncherForSecondary` is true the package is forced to
  `config_secondaryHomePackage`. AOSP default: false ("If this is not set, secondary home launcher can be replaced by
  user"), `config_secondaryHomePackage` = com.android.launcher3 (fb/core/res/res/values/config.xml).
  Pixel's overlay value is NOT public (vendor overlay). Check on the phone:
  `adb shell cmd overlay lookup android android:bool/config_useSystemProvidedLauncherForSecondary`.
- `canStartHomeOnDisplayArea`: launchMode must not be singleTask/singleInstance (one instance per display). No
  resizeability/permission check. source.android.com/docs/core/display/multi_display says the same.
- A display gets a home only if it supports system decorations: `FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS`, per-display
  shouldShowSystemDecors (display_settings.xml), or dev option "Force desktop mode on external displays"
  (`Settings.Global.DEVELOPMENT_FORCE_DESKTOP_MODE_ON_EXTERNAL_DISPLAYS` = force_desktop_mode_on_external_displays)
  for public non-private displays. `onDisplayAdded → startSystemDecorations → startHomeOnDisplay`.
- Android 17: displays with `FLAG_ALLOWS_CONTENT_MODE_SWITCH` let the user choose extended vs mirror; system
  decorations (and so any secondary home) only in extended mode
  (source.android.com/docs/core/display/multi_display/system-decorations). `setShouldShowSystemDecors` needs
  INTERNAL_SYSTEM_WINDOW (not available to us).
- Pixel connected-display desktop (GA in Android 16 QPR3: developer.android.com/blog/posts/android-devices-extend-
  seamlessly-to-connected-displays) starts "a desktop session ... including a taskbar". The taskbar comes from
  the Recents component (Pixel Launcher/Quickstep) regardless of default home — we can't remove it; at best our
  SECONDARY_HOME is the home surface behind freeform windows, with the system taskbar on top/bottom. Unverified
  on a real Pixel: whether Pixel forces its own secondary home.
- Apps: `ActivityOptions.setLaunchDisplayId` to a public trusted display needs no permission
  (developer.android.com/develop/ui/compose/layouts/adaptive/support-connected-displays). `setLaunchBounds` is
  honoured when the target display/desk is freeform (desktop mode); else ignored (fullscreen).
- Fallback if Pixel forces its own secondary home: our desktop as an ordinary activity on that display
  (launch-on-display, done automatically by `DesktopDisplayWatcher` after a 2.5 s grace) — it becomes one
  (maximisable) window inside Pixel's desktop, apps launched from it open as Pixel desktop windows.
  Presentation was rejected: a Presentation is a window owned by the phone-side activity and dies with it.

## Test log
- 2026-12-25 17:30 Android 17 emulator image (system-images;android-37.0;google_apis;x86_64, CE2A.260420.051.A3,
  emulator 37.3.10) is unusable headless on this host: surfaceflinger aborts in a loop in RegionSamplingThread →
  GoldfishMapper::readFromHost `Assertion failed: !rcEnc->featureInfo()->hasReadColorBufferDma` (same abort the
  a17-retry agent saw in system_server TaskSnapshot). Tried -gpu auto / swiftshader_indirect / host / guest,
  -feature -GLDMA,-GLDMA2, -feature -Vulkan: all crash or hang offline. Switched edex-desk to android-35 google_apis
  (SECONDARY_HOME + multi-display logic in RootWindowContainer is the same since Android 10; A16/17 add the desktop
  experience on top).
- 17:55 edex-desk switched to android-35 google_apis. Host note: Aetheris' lane scheduler caps agent emulators at 1
  (aetheris-lane-emulator.slice) and SIGSTOPs extra ones until a slot frees, so a booting emulator can sit "offline".
- Unit tests: `./gradlew :app:ui:testDebugUnitTest --tests '*DeskWindowManagerTest*'` (9 pass).
- 18:32 API 35 emulator (google_apis, Nexus launcher's SecondaryDisplayLauncher installed; config_useSystemProvidedLauncherForSecondary
  = false, config_secondaryHomePackage = com.google.android.apps.nexuslauncher). eDEX debug = default home.
  `adb emu multidisplay add 1 1920 1080 240 0` → display 2 (FLAG_SHOULD_SHOW_SYSTEM_DECORATIONS, FLAG_TRUSTED).
  PASS: system started `EdexSecondaryHome` as type=home on display 2 (intent cat SECONDARY_HOME) — the default home's
  SECONDARY_HOME beat Nexus' SecondaryDisplayLauncher. Phone screen kept LauncherActivity.
- PASS: apps window → Clock launched on display 2. Without freeform: fullscreen task on display 2. With
  `enable_freeform_support=1` + `force_desktop_mode_on_external_displays=1` (reboot): display area windowingMode=freeform,
  Clock task mode=freeform, mBounds=Rect(240,108-1392,810) = exactly our setLaunchBounds; system caption with
  min/max/close; our taskbar shows it.
- PASS: in-process windows: drag (title bar), resize (corner), minimize/restore from taskbar, terminal runs sh
  (`uname -a`, `id` → uid u0_a209, untrusted_app), Files lists /storage/emulated/0 with all-files access and opens
  a file via ACTION_VIEW on the same display (resolver opened freeform there).
- PASS fallback: debug receiver disables only the alias (simulating a device that forces its own secondary home) →
  system put Nexus SecondaryDisplayLauncher on the display; 2.5 s later DesktopDisplayWatcher opened
  EdexDesktopActivity on it (type=standard, "WINDOW MODE").
- PASS setting: "eDEX desktop on external displays" off → SECONDARY_HOME query lists only Nexus, new display gets
  Nexus' secondary launcher and no fallback; on again → ours.
- Note: after a package replace the external display's home task is gone until HOME is pressed there (or the
  display reconnects); after a force-stop the system restarts our secondary home immediately.
- 2026-12-25 19:10 (RC check, API 35 emulator): upgrade 0.3.1 -> RC with `adb install -r`, no reboot. The system's
  theme cache (AttributeCache) still resolved the desktop's theme id 0x7f120122 against the 0.3.1 APK, where it was
  the translucent Theme.Edex.Sheet: ActivityRecord mOccludesParent=false, home task translucent. Opening an app on
  the external display (fullscreen, no freeform) and pressing Back left the app composited on top (SurfaceFlinger)
  while WM had the desktop on top; touches went to the hidden app, HOME didn't recover. Gone after a reboot.
  Fix: `setTranslucent(false)` in EdexDesktopActivity.onCreate (API 30+); verified under the same stale-cache
  procedure (0.3.1 running -> reboot -> install -r RC): mOccludesParent=true, Back returns to the desktop.

## What Ari does on the Pixel (Android 17)
1. Install the debug APK (separate package `dev.nullsect0r.edexlauncher.debug`, doesn't touch the installed
   launcher's data) and make it the default home app (Settings → Apps → Default apps → Home app), or install a
   release built from this branch.
2. Optional diagnostics over adb: `adb shell cmd overlay lookup android android:bool/config_useSystemProvidedLauncherForSecondary`
   (true = Pixel forces its own desktop home → the fallback window path is what you'll get).
3. Plug in the USB-C/Thunderbolt monitor. If Android asks, choose to use the monitor as an extended display (not
   mirror). Pixel then starts its desktop session.
4. Expected: either the eDEX desktop is the monitor's home (Pixel taskbar may still be shown by SystemUI/launcher),
   or, if Pixel forces its own, the eDEX desktop appears as a window ~3 s later (maximise it).
   Manual: Settings → Home screen → External displays → "Open on connected display now"
   (or `adb shell am start -n <pkg>/de.mm20.launcher2.ui.settings.SettingsActivity --es de.mm20.launcher2.settings.ROUTE edex_desktop`).
5. Report back: `adb shell dumpsys activity activities | grep -E "Display #|type=home|Hist"` and
   `adb logcat -d -s EdexDesktop`, plus a photo of the monitor.
