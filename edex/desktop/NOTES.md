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
