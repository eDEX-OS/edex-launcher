# PATCHES — changes to upstream Kvaesitso files

Base: Kvaesitso v1.42.2 (last merged upstream tag; started from v1.42.1) (`upstream` remote = https://github.com/MM2-0/Kvaesitso). Merge upstream release tags only.
All new code lives in `edex/*` modules. Every touched upstream file is listed here with the reason.

| File | Change | Why |
|---|---|---|
| `app/app/build.gradle.kts` | applicationId `dev.nullsect0r.edexlauncher`; dropped `.release` suffix; versionName | M0 rename (code namespace `de.mm20.launcher2` intentionally unchanged to keep merges cheap) |
| `app/ui/src/{debug,nightly,release}/res/xml/shortcuts.xml` | targetPackage | follow applicationId |
| `core/base/src/*/res/values/strings.xml` | `app_name` | branding |
| `core/base/src/*/res/mipmap-anydpi-v26/ic_launcher.xml`, `values/ic_launcher_background.xml`, `drawable/ic_edex_foreground.xml` , `drawable/ic_launcher_monochrome.xml` | eDEX adaptive + monochrome icon | branding |
| `readme.md`, `LICENSE.txt`→see `LICENSE`, `LICENSES/` | licence layout | AGPL project / GPL upstream files |
| `.github/workflows/{build-nightly,deploy-docs,trigger-fdroid-repo-rebuild}.yml` | removed | upstream-specific secrets/hosting; replaced by `edex-build.yml` |
| `data/themes/.../colors/ColorsRepository.kt` | built-in list + lookup include `EdexColors` (2 lines) | M1 eDEX palettes (new: `EdexColors.kt`, generated `EdexPalettes.kt`) |
| `core/preferences/.../Module.kt` | register `EdexLookSettings` (1 line) | M1 looks (new: `preferences/edex/EdexLookSettings.kt`) |
| `app/ui/.../launcher/SharedLauncherActivity.kt` | `ensureInitialized()` on create; `EdexChromeOverlay()` above scaffold | M1 first-run look + chrome (new: `ui/edex/*`) |
| `app/ui/.../settings/appearance/AppearanceSettingsScreen.kt` | Look preference at top (1 line) | M1 looks UI (new: `ui/edex/EdexLookPreference.kt`, `res/values/edex_strings.xml`) |
| `settings.gradle.kts`, `app/ui/build.gradle.kts` | include/depend on `:edex:wallpaper` | M2 live backgrounds module |
| `app/ui/.../launcher/scaffold/LauncherScaffold.kt` | `LaunchedEffect` feeding scaffold drag offset to `EdexParallax` (wallpaper offsets); `EdexParallax.setCovered` while a page with its own background (drawer, search) is settled | M2 gesture parallax; wallpaper perf |
| `docs/docs/user-guide/customization/themed-icons.md` | dropped the named icon-pack examples | product rule: general icon-pack support only, no specific pack named |
| `services/icons/.../loaders/GrayscaleMapIconPackInstaller.kt` | removed the pack-name comment after a supported package id (the id itself stays so themed icons keep working) | product rule: no specific pack named |
| `docs/.vitepress/config.mts` | `srcExclude: ['RELEASING.md']` | maintainer release notes (new: `docs/RELEASING.md`, `scripts/edex-release*.sh`) stay off the docs site |
| `docs/docs/user-guide/sidebar.ts`, `readme.md` | "eDEX features" sidebar group and readme section | user docs for eDEX features (new: `docs/docs/user-guide/edex/*.md`) |
| `settings.gradle.kts`, `app/ui/build.gradle.kts` | include/depend on `:edex:aetheris` | M4 Aetheris module |
| `app/ui/src/main/AndroidManifest.xml` | `AetherisActivity` (chat action + `aetheris://pair` link) | M4 pairing + chat |
| `app/ui/.../settings/integrations/IntegrationsSettingsScreen.kt` | Aetheris entry (1 line) | M4 |
| `app/ui/.../launcher/SharedLauncherActivity.kt` | `AetherisRuntime.start()`, `LinkService.startIfPaired()`, `autoCheck()` in one `lifecycleScope.launch(Dispatchers.IO)` block (+2 imports) | M4 channel/notifications while the launcher lives; eDEX startup work (KeyStore, SQLite, prefs) off the main thread |
| `app/app/build.gradle.kts` (M5) | `edex-release` signing from env, `play` flavour, versionCode scheme | Play closed test (new: `app/app/src/play/AndroidManifest.xml`, `edex/store/*`) |
| `core/base/.../icons/LauncherIcon.kt` | `LauncherIconRenderSettings.bgOpacity`; background layer drawn at that opacity, monochrome highlights fade with it | Icon background setting (0.1.2) |
| `app/ui/.../component/ShapedLauncherIcon.kt` | reads `EdexLookSettings.iconBackgroundOpacity`; themed glyphs use the accent colour below 50 % | Icon background setting (0.1.2) |
| `app/ui/.../launcher/searchbar/SearchBarActions.kt`, `app/ui/.../launcher/search/SearchVM.kt` | search actions go through `EdexSearchHooks.handle` first ("Ask Aetheris" answers inline) | 0.1.3 inline answers |
| `app/ui/.../launcher/search/SearchColumn.kt` | `AetherisAssistResult` card at the top of the results | 0.1.3 inline answers |
| `app/ui/src/main/AndroidManifest.xml` | `AetherisChatActivity` (fallback sheet) | 0.1.3 |
| `app/ui/.../launcher/widgets/clock/ClockWidget.kt` | `AetherisStatusCard` in the free space between clock and dock | 0.1.4 status widget |
| `app/ui/.../settings/homescreen/HomescreenSettingsScreen.kt` | "Aetheris status widget" toggle (1 line) | 0.1.4 |
| `settings.gradle.kts`, `app/ui/build.gradle.kts` | include/depend on `:edex:link` | eDEX Link (phone side) |
| `app/ui/.../settings/SettingsActivity.kt` | `LinkSettingsRoute` entry + `edex_link` start route | eDEX Link settings page |
| `app/ui/.../settings/integrations/IntegrationsSettingsScreen.kt` | eDEX Link entry (1 line) | eDEX Link |
| `app/app/src/default/AndroidManifest.xml` (new) | SMS permissions, GitHub (default) flavour only | eDEX Link SMS-database fallback |
| `app/app/src/default/AndroidManifest.xml` (0.3.0) | `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, GitHub (default) flavour only | eDEX Link asks for the battery exemption directly; Play keeps the general settings list |
| `app/app/build.gradle.kts` (0.1.5) | `defaultImplementation` okhttp for the updater | GitHub-build self-updater (new: `app/app/src/default/java/dev/nullsect0r/edex/update/Updater.kt`, provider + receiver in `src/default/AndroidManifest.xml`) |
| `app/ui/.../settings/about/AboutSettingsScreen.kt` | Updates section (1 line, shows only when a controller exists) | 0.1.5 updater |
| `app/ui/.../settings/SettingsActivity.kt` | `edex_about` start route | update notification |
| `app/ui/.../launcher/SharedLauncherActivity.kt` | `EdexUpdates.controller?.autoCheck()` | daily background check |
| `app/ui/.../launcher/widgets/clock/ClockWidget.kt` (0.1.5) | clock column height measured; `StatusCardSlot` places the card | status widget position |
| `core/preferences/.../Module.kt` (0.1.5) | `EdexLookBackup` registered as Backupable | eDEX settings in backups |
| `app/ui/src/main/java/de/mm20/launcher2/ui/component/NavBarEffects.kt` | charging bubbles only while resumed, 30 fps, not when full | upstream #2131: ~97 % CPU at 120 Hz while charging |
| `app/ui/.../component/preferences/{Preference,SwitchPreference,ListPreference}.kt` | `Preference.onClick` nullable (no click action when absent); switch row `toggleable(role = Switch)` with a visual-only `Switch`; list rows `selectable(role = RadioButton)` | accessibility: one focus stop, state and role announced |
| `app/ui/.../launcher/widgets/external/AppWidgetHost.kt` | widget views get a context that adds `FLAG_ACTIVITY_NEW_TASK` and swallows `ActivityNotFoundException` | upstream #2024: tapping a link in a widget restarted the launcher |
| `app/ui/.../ktx/CornerBasedShape.kt` | `animateShapeAsState` clamps corner sizes to >= 0 | upstream #2066: spring overshoot crashed with "Corner size in Px can't be negative" |
| `app/ui/.../theme/shapes/Shapes.kt` | rounded theme shapes built as `ClampedRoundedCornerShape` (new: `ui/edex/ClampedRoundedCornerShape.kt`) | upstream #2025/#2066: Material 3's internal shape morph (buttons, toggles, chips, menus, list items) overshoots into 0 px corners (Rectangular shapes, eDEX looks) and crashed; the `ktx` clamp above only covers our own `animateShapeAsState` |
| `app/ui/.../settings/searchactions/EditSearchActionSheetVM.kt` | `onSave()` records the saved icon as the initial one | upstream #2125: closing the sheet after Save ran `onDismiss()` and deleted the just-saved custom icon |
| `app/ui/src/main/AndroidManifest.xml` (review) | `AetherisActivity` not exported; `aetheris://pair` on an exported `AetherisPairLink` alias | other apps can't send chat messages as the owner |
| `app/app/src/main/res/xml/{full_backup_rules,data_extraction_rules}.xml` | exclude `edex_aetheris.xml`, `edex_aetheris2.xml`, `edex_link*.xml`, `edex_link.db` | pairing/Link state is bound to Keystore keys that don't restore |
| `data/search-actions/.../SearchActionService.kt`, `app/ui/.../launcher/search/SearchVM.kt` | `EdexSearchActionHooks.build()` results added per query after the regular actions (1 line); launch-on-Enter never picks a Link action (SearchVM, 2 lines) | eDEX Link search actions "Send clipboard / Ring laptop / Send file to laptop" while paired (new: `data/search-actions/.../EdexSearchActionHooks.kt`, `app/ui/.../ui/edex/link/LinkSearchActions.kt`) |
| `app/ui/.../launcher/SharedLauncherActivity.kt` | `LinkSearchActions.register()` (1 line) | eDEX Link search actions |
| `app/app/build.gradle.kts` (0.2.2) | `defaultImplementation(project(":edex:link"))` | the SMS-database texts source lives in the GitHub flavour only (new: `app/app/src/default/java/dev/nullsect0r/edex/link/sms/*`, provider in `src/default/AndroidManifest.xml`); Play/F-Droid carry neither code nor SMS/call-log permissions |
| `app/app/src/default/AndroidManifest.xml` (0.2.2) | `READ_CALL_LOG` added, `RECEIVE_SMS` dropped (ContentObserver covers new messages), `LinkTextsInit` provider | caller number on call alerts; SMS fallback registration |
| `data/notifications/.../NotificationService.kt` | `NotificationHooks.listener` called from `onNotificationPosted`/`onNotificationRemoved` (2 lines) | eDEX Link mirrors notifications through the launcher's single listener (new: `NotificationHooks.kt`) |
| `.gitignore` | `PLAN.md` | local planning notes stay out of the repo |
| `readme.md` (licensing) | restored the Kvaesitso copyright line and the "plugins/sdk and core/shared are Apache-2.0" note | upstream notices kept |
| `app/ui/.../settings/about/AboutSettingsScreen.kt` (licensing) | "eDEX Launcher" category with the source link (AGPL-3.0 §13) and "Based on Kvaesitso by MM20"; licence summary says AGPL-3.0-or-later; upstream Sponsors/GitHub/Telegram/F-Droid entries relabelled "Kvaesitso (upstream) …" | in-app credit and source offer |
| `core/base/.../licenses/AppLicense.kt` | AGPL-3.0 name/text (new: `res/raw/license_agpl_3.txt`, `res/values/edex_licenses.xml`), eDEX + Kvaesitso copyright, eDEX repo URL | the app as a whole is AGPL-3.0-or-later |
| `core/base/.../licenses/OpenSourceLicenses.kt` | IBM Plex, ZXing, ZXing Android Embedded entries | in-app credits for eDEX's fonts and libraries |
| `fastlane/metadata/android/en-US/{full,short}_description.txt` | eDEX text (from `edex/store/listing.md`, F-Droid build specifics) | F-Droid listing |
| `app/ui/.../launcher/search/common/grid/GridItem.kt` | item popup card always opaque (was `transparency.elevatedSurface`) | readability: with the semi-transparent scheme the results behind showed through the popup text (looks × palettes check) |
| `app/ui/.../launcher/SharedLauncherActivity.kt` | `DesktopDisplayWatcher.register(this)` (1 line) | eDEX desktop: launch-on-display fallback for external monitors |
| `app/ui/.../settings/homescreen/HomescreenSettingsScreen.kt` | "External displays" category → `EdexDesktopPreferences()` (1 line) | eDEX desktop settings |
| `app/ui/src/main/AndroidManifest.xml` | `EdexDesktopActivity` + `EdexSecondaryHome` alias (SECONDARY_HOME) | eDEX desktop on external displays |
| `app/ui/.../launcher/scaffold/LauncherScaffold.kt` (ui-fixes) | `LaunchedEffect` publishing page progress to `EdexScaffoldProgress` | Classic HUD strip steps aside while search/drawer/widgets are open (new: `ui/edex/EdexScaffoldProgress.kt`) |
| `app/ui/.../launcher/scaffold/LauncherScaffold.kt`, `app/ui/.../launcher/SharedLauncherActivity.kt` (ui-fixes) | `ScaffoldConfiguration.barBackdropColor` (background at its transparency over the wallpaper colour) picks status/nav icon colour over secondary pages | light themes with search open: dark nav icons on the grey semi-transparent backdrop were low-contrast |
| `app/app/.../debug/Debug.kt` | dropped the StrictMode setup (log line stays) | debug-only StrictMode now comes from `DebugStrictMode` provider in `app/ui/src/debug` (starts before Koin, targeted VM policy); release builds never ran it |
| `app/ui/build.gradle.kts`, `gradle/libs.versions.toml` | `ui-tooling` → `debugImplementation`; `ui-tooling-preview` for `@Preview` | ui-tooling's exported `PreviewActivity` let any app run our composables in release builds (security review L6) |
| `app/ui/build.gradle.kts` (desktop) | `testImplementation(libs.bundles.tests)` | eDEX desktop unit tests |
| `settings.gradle.kts`, `app/ui/build.gradle.kts` (linux-bridge) | include/depend on `:edex:linux` | Linux apps via Termux + Termux:X11 (new: `edex/linux/*`, `app/ui/.../edex/linux/*`; permission + `<queries>` in `app/app/src/{default,fdroid}/AndroidManifest.xml` only) |
| `app/ui/.../settings/SettingsActivity.kt` (linux-bridge) | `LinuxSettingsRoute` entry + `edex_linux` start route | Linux apps settings page |
| `app/ui/.../settings/integrations/IntegrationsSettingsScreen.kt` (linux-bridge) | Linux apps entry (1 line; hidden in the Play build) | Linux apps |
| `app/ui/.../settings/SettingsActivity.kt` (desktop) | `edex_desktop` start route → Home screen settings | open the "External displays" settings by intent |
