# Google Play: declarations and data safety (eDEX Launcher)

Closed testing track only, owner's account as the only tester. **Do not apply for production and do
not recruit testers** (PLAN M5). Uploads happen only after Ari says so.

## Build and signing
- `set -a; . ~/.android/keys/edex-launcher-upload.env; set +a` then `./gradlew :app:app:bundlePlayRelease`
  → `app/app/build/outputs/bundle/playRelease/app-play-release.aab`.
- Upload key: `~/.android/keys/edex-launcher-upload.jks` (alias `edex-upload`, RSA 4096, local only, never
  committed). Enrol in Play App Signing; this key is only the upload key (resettable via Play support).
- `versionCode` = X·10000 + Y·100 + Z (`VERSION_CODE_OVERRIDE` in CI); 0.1.0 = 100 (101 = the first AAB actually released; 100 was spent on a rejected upload).
- QUERY_ALL_PACKAGES demo video: https://github.com/eDEX-OS/edex-launcher/releases/download/store-assets/edex-launcher-app-list-demo.mp4
- FOREGROUND_SERVICE_CONNECTED_DEVICE demo video ("Continuous data transfer to an external device"): https://github.com/eDEX-OS/edex-launcher/releases/download/store-assets/edex-link-connected-device-demo.mp4
- The `play` flavour removes `MANAGE_EXTERNAL_STORAGE` and `REQUEST_INSTALL_PACKAGES`
  (`app/app/src/play/AndroidManifest.xml`). The GitHub/`default` build keeps them.

## Permission declarations
| Permission | Declaration |
|---|---|
| `QUERY_ALL_PACKAGES` | Core purpose is a launcher (device home screen) that lists and searches all installed apps. Permitted use: "Launcher". |
| Location (coarse/fine) | Weather widget and nearby-places search, only when the user enables them; foreground only. |
| Contacts, calendar | Searched on the device when the user enables those search providers; never uploaded. |
| `POST_NOTIFICATIONS` | Optional Aetheris notifications (off by default). |
| `CALL_PHONE` | Calling a contact from search, only on the user's tap. |
| Accessibility service | Removed from the Play build (`app/app/src/play/AndroidManifest.xml`); gesture lock/recents need it, so those gestures are unavailable there. |
| `INTERACT_ACROSS_PROFILES` | Removed from the Play build (enterprise-only permission). |
| Notification listener | Media widget and badges, user-enabled; with eDEX Link also mirrors notifications to the user's own paired computer. Declared in the app content form. |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | eDEX Link (0.2.0+): keeps the encrypted connection to the user's own paired computer (Wi-Fi, Bluetooth, Tailscale or relay) so notifications, calls, clipboard and files reach it; user-initiated by pairing, persistent notification shown, stops on unpair. |
| `READ_PHONE_STATE` | eDEX Link call alerts: ringing/idle state shown on the paired computer, user-enabled. |
| Bluetooth, Nearby Wi-Fi devices, local network | eDEX Link transports to the user's own computer; `neverForLocation`. |
| Camera | Scanning the eDEX Link pairing QR code. |
| SMS | GitHub build only (not in the Play build). |

## Data safety
- **Data collected**: none by the developer. No analytics, no ads, no crash upload (the crash reporter is
  local and shared only if the user chooses to).
- **Data shared**: none with the developer. Optional third-party services the user turns on:
  weather provider (location), Wikipedia/web search (search terms), map tiles (location), and, only after
  pairing, the user's own Aetheris server (chat messages the user types). Encrypted in transit (HTTPS).
  eDEX Link sends user-chosen data only to the user's own paired computer, end-to-end encrypted (TLS 1.3,
  pinned keys); the optional relay forwards ciphertext only. End-to-end encrypted, so not "collected".
- **Data deletion**: everything is on the device; uninstalling deletes it. Aetheris: unpair in the app and
  remove the device on the Aetheris website.

## Content rating / target audience
Utility (no user-generated content shared with others by the app, no ads). Target audience 13+.

## Store assets still needed
Icon 512×512 (from `core/base/.../ic_edex_foreground.xml` on `#0A0E1A`), feature graphic 1024×500,
4–8 phone screenshots. Use the procedural backgrounds only: no third-party wallpapers, no personal chats.
