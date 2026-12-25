<!-- SPDX-License-Identifier: AGPL-3.0-or-later -->
# Releasing eDEX Launcher

Every release goes out in two forms:

- **The GitHub release** on `eDEX-OS/edex-launcher`. It has the APK and `SHA256SUMS`, and the in-app updater
  in the GitHub build reads it.
- **The AAB** for the Google Play closed testing track. You upload it by hand.

## Versions

- `versionName` is in `app/app/build.gradle.kts` (`"<version>-edex"`). The release script bumps it.
- `versionCode` comes from `VERSION_CODE_OVERRIDE` at build time. It must be higher than every code already
  released on GitHub *and* every code ever uploaded to Play (Play remembers rejected uploads too). In
  practice: take the highest code so far and add 1 (0.2.1 = 108). The background is in `edex/store/play.md`.

## Steps

1. Draft the notes from the commits since the last tag, then edit them for users:

   ```sh
   scripts/edex-release-notes.sh 0.2.2 109 > /tmp/notes-0.2.2.md
   ```

   Replace the `TODO` summary and rewrite the bullets in plain words. Leave these as they are:
   - `versionCode 109` in the header. The updater takes the **first** `versionCode\s*(\d+)` match in the
     release body and compares it with the installed build. The release script refuses notes whose first
     match isn't the code you pass.
   - `@SHA256@`. The script fills it in once the APK is built.
   - The `## Install / update` heading. The updater shows only the text above it, and it also hides the
     `**Download`, `**SHA-256` and `Verify:` lines.

2. Do a dry run. It runs only the read-only checks and prints every other step:

   ```sh
   scripts/edex-release.sh --dry-run 0.2.2 109 /tmp/notes-0.2.2.md
   ```

3. Release from a clean `main` that matches `origin/main`:

   ```sh
   scripts/edex-release.sh 0.2.2 109 /tmp/notes-0.2.2.md
   ```

   The script does this, in order:
   - **Preflight:** checks the tools (`gh` logged in, `apksigner`/`aapt2` from `~/Android/Sdk/build-tools`,
     the signing env file) and the notes. It checks that the tree is clean, you are on `main` and it matches
     origin. It checks that the tag and GitHub release don't exist yet, and that the code is above the highest
     `versionCode N` in the existing release notes. Then it runs `:edex:link:testDebugUnitTest` and checks the
     Play merged manifest for the permissions Play rejects (same list as the CI guard in
     `.github/workflows/edex-build.yml`).
   - Bumps `versionName` and commits it.
   - Loads `~/.android/keys/edex-launcher-upload.env` and builds `:app:app:assembleDefaultRelease` and
     `:app:app:bundlePlayRelease` with `VERSION_CODE_OVERRIDE`. Gradle runs under
     `flock /tmp/edex-gradle.lock` when `flock` is available.
   - Verifies the APK: `apksigner verify --print-certs` must show the upload key's certificate, and
     `aapt2 dump badging` must show the expected package, versionCode and versionName.
   - Copies `eDEX-Launcher-<version>.apk` and writes `SHA256SUMS` into `app/app/build/edex-release/<version>/`.
   - Tags `v<version>` and pushes `main` and the tag.
   - Runs `gh release create --latest` with the APK and `SHA256SUMS`, then checks that the published body
     states the versionCode. The updater reads `releases/latest`. It takes the first `.apk` asset without
     "play" in its name, and it won't install unless `SHA256SUMS` lists that file.

   If something fails before the push, the script prints how to undo the local commit. If it fails after the
   push, it prints the `gh release create` command to finish the release.

4. **Play (manual).** The script prints the AAB path
   (`app/app/build/outputs/bundle/playRelease/app-play-release.aab`) and its versionCode. In Play Console, go to
   eDEX Launcher → Test and release → Closed testing → Create release. Upload the AAB and paste a short
   version of the notes. Only upload when Ari says so. Closed testing only: no production, no testers to
   recruit.

## What Play asks for

The declarations and the data safety answers are in `edex/store/play.md`. Play asks about these most often:

- **Foreground service (`FOREGROUND_SERVICE_CONNECTED_DEVICE`, eDEX Link):** the declaration needs the demo
  video: https://github.com/eDEX-OS/edex-launcher/releases/download/store-assets/edex-link-connected-device-demo.mp4
- **`QUERY_ALL_PACKAGES`:** "Launcher" use, with a demo video:
  https://github.com/eDEX-OS/edex-launcher/releases/download/store-assets/edex-launcher-app-list-demo.mp4
- **Notification listener, phone state, Bluetooth / nearby devices / local network, camera:** see the table in
  `edex/store/play.md`.
- The Play flavour never has SMS, `REQUEST_INSTALL_PACKAGES`, `MANAGE_EXTERNAL_STORAGE`,
  `INTERACT_ACROSS_PROFILES` or the accessibility service. The script and CI both enforce this.
- Play re-signs with its app signing key. A Play install and a GitHub install can't update each other.
