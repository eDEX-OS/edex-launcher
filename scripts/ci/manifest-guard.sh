#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
# Checks a flavour's merged debug manifest (run :app:app:process<Flavor>DebugMainManifest first).
#   play:   no permissions/components Google Play rejects for a launcher, no SMS/call log, no self-updater,
#           no Termux RUN_COMMAND (eDEX Linux apps are default/fdroid only)
#   fdroid: no SMS/call log, no self-updater (no REQUEST_INSTALL_PACKAGES, no dev.nullsect0r.edex.update.*)
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

flavor="${1:?usage: manifest-guard.sh play|fdroid}"
cap="${flavor^}"
m="${MANIFEST:-app/app/build/intermediates/merged_manifest/${flavor}Debug/process${cap}DebugMainManifest/AndroidManifest.xml}"
[[ -f "$m" ]] || { echo "manifest-guard: missing $m" >&2; exit 1; }

common_perms='READ_SMS|SEND_SMS|RECEIVE_SMS|RECEIVE_MMS|RECEIVE_WAP_PUSH|READ_CALL_LOG|WRITE_CALL_LOG|PROCESS_OUTGOING_CALLS|REQUEST_INSTALL_PACKAGES'
common_components='dev\.nullsect0r\.edex\.update\.|dev\.nullsect0r\.edex\.link\.sms\.'

case "$flavor" in
  play)
    perms="$common_perms|MANAGE_EXTERNAL_STORAGE|INTERACT_ACROSS_PROFILES|REQUEST_IGNORE_BATTERY_OPTIMIZATIONS|ACCESS_BACKGROUND_LOCATION|USE_FULL_SCREEN_INTENT|SCHEDULE_EXACT_ALARM|READ_MEDIA_IMAGES|READ_MEDIA_VIDEO"
    components="$common_components|LauncherAccessibilityService"
    ;;
  fdroid)
    perms="$common_perms"
    components="$common_components"
    ;;
  *) echo "manifest-guard: unknown flavour $flavor" >&2; exit 2 ;;
esac

fail=0
if grep -nE "android:name=\"android\.permission\.($perms)\"" "$m"; then fail=1; fi
if grep -nE "android:name=\"[^\"]*($components)" "$m"; then fail=1; fi
if [ "$flavor" = play ] && grep -nE 'android:name="com\.termux\.permission\.RUN_COMMAND"|<package android:name="com\.termux' "$m"; then fail=1; fi
if (( fail )); then echo "manifest-guard: FAIL: forbidden in the $flavor build ($m)" >&2; exit 1; fi
echo "manifest-guard: $flavor OK"
