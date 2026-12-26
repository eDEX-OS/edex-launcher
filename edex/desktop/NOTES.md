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

## Feasibility findings
(filled in from research + emulator tests below)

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
