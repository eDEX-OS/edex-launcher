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
| Location (coarse/fine) | Weather widget and nearby-places search, only when the user enables them; foreground only. Location permissions declaration (2026-12-25): "Search nearby" + "Other" (weather for the current place); fine is needed for distance-ranked nearby places; the location button can't serve type-to-search on the home screen. |
| Contacts, calendar | Searched on the device when the user enables those search providers; never uploaded. Contacts permission declaration (2026-12-25): features "Dialing or SMS sending", "Connect to another device" (caller name on the paired computer), "Other" (live type-to-search over all contacts); the picker can't do live search or ringing-time lookups. |
| `POST_NOTIFICATIONS` | Optional Aetheris notifications (off by default); eDEX Link's persistent connection notification, find-my-phone, file transfers and laptop media controls. |
| `CALL_PHONE` | Calling a contact from search, only on the user's tap. |
| Accessibility service | Removed from the Play build (`app/app/src/play/AndroidManifest.xml`); gesture lock/recents need it, so those gestures are unavailable there. |
| `INTERACT_ACROSS_PROFILES` | Removed from the Play build (enterprise-only permission). |
| Notification listener | Media widget and badges, user-enabled; with eDEX Link also mirrors notifications to the user's own paired computer. No Play declaration form exists for it. |
| `FOREGROUND_SERVICE_CONNECTED_DEVICE` | eDEX Link (0.2.0+): keeps the encrypted connection to the user's own paired computer (Wi-Fi, Bluetooth, Tailscale or relay) so notifications, calls, clipboard and files reach it; user-initiated by pairing; while paired it is restored after a reboot and when the paired computer comes into Bluetooth range (CompanionDeviceManager), always with the persistent notification; stops on unpair. |
| `READ_PHONE_STATE` | eDEX Link call alerts: ringing/idle state shown on the paired computer, user-enabled. |
| Bluetooth, Nearby Wi-Fi devices, local network | eDEX Link transports to the user's own computer; `neverForLocation`. |
| Camera | Scanning the eDEX Link pairing QR code. |
| SMS, call log, ignore battery optimizations | GitHub build only (not in the Play build; CI fails if they appear there). |
| `ACCESS_NOTIFICATION_POLICY` | eDEX Link find-my-phone: lets the paired computer ring the phone through Do Not Disturb (Android 14 and older); user-granted special access. No Play form. |
| Companion device (`REQUEST_COMPANION_*`, `REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE`) | eDEX Link: the user's computer is associated through the system companion-device dialog; Android wakes the link when it comes into Bluetooth range. No Play form. |
| `RECEIVE_BOOT_COMPLETED` | Restores the eDEX Link connection after a reboot while paired; WorkManager scheduling. |
| Storage (`READ/WRITE_EXTERNAL_STORAGE`, `ACCESS_MEDIA_LOCATION`) | File search on Android 12 and older (MediaStore). No READ_MEDIA_IMAGES/VIDEO, so the Photo and Video policy doesn't apply. |
| `GET_ACCOUNTS` | Nextcloud/ownCloud file search accounts the user adds. |
| `ACCESS_HIDDEN_PROFILES`, `LOCK_APPS` | Launcher role: showing the private space and locking apps from the home screen. |

## Data safety
Google counts anything sent off the device as collected, unless it is end-to-end encrypted. Answers:

| Data type | Collected | Shared | Ephemeral | Optional | Purpose |
|---|---|---|---|---|---|
| Location: precise and approximate (MET Norway, Bright Sky, OpenWeatherMap, OpenStreetMap place search and tiles) | Yes | Yes | No | Yes | App functionality |
| App activity: in-app search history (Wikipedia, web lookups, Nextcloud/ownCloud) | Yes | No (user-initiated) | No | Yes | App functionality |
| Messages: other in-app messages (Aetheris chat to the user's own server; HTTPS, not E2E) | Yes | No (user-initiated) | No | Yes | App functionality |
| Device or other IDs (Link device-key fingerprint and pair ID kept by the relay until unpair; Aetheris device token) | Yes | No | No | Yes | App functionality, Security |
| Personal info: user IDs (Nextcloud/ownCloud username, sent to the user's server) | Yes | No | No | Yes | App functionality |

- Not collected because end-to-end encrypted: all eDEX Link content (notifications, replies, clipboard,
  files, call state, media, battery and device status, phone model at pairing). The relay forwards ciphertext.
- Crash logs: not collected (local; shared only if the user chooses to). No analytics, no ads.
- Encrypted in transit: yes.
- **Data deletion**: yes. Everything else is on the device; uninstalling deletes it. Unpairing eDEX Link removes
  the relay registration. Aetheris: unpair in the app and remove the device on the Aetheris website.

## Content rating / target audience
Utility (no user-generated content shared with others by the app, no ads). Target audience 13+.

## Store assets still needed
Icon 512×512 (from `core/base/.../ic_edex_foreground.xml` on `#0A0E1A`), feature graphic 1024×500,
4–8 phone screenshots. Use the procedural backgrounds only: no third-party wallpapers, no personal chats.
