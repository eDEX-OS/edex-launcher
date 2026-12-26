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
