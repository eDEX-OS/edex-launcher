#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# One-shot release of eDEX Launcher: GitHub APK release (read by the in-app updater) + Play AAB.
#
#   scripts/edex-release.sh [--dry-run] <version> <versionCode> <notes.md>
#   e.g. scripts/edex-release.sh 0.2.2 109 /tmp/notes-0.2.2.md
#
# Draft the notes with scripts/edex-release-notes.sh. The notes must contain "versionCode <N>" (the
# updater takes the FIRST match of /versionCode\s*(\d+)/ in the release body); a literal @SHA256@ is
# replaced with the APK's SHA-256 once it is built.
#
# --dry-run: runs only the read-only checks (git/gh queries, notes, tools) and prints every other step
# (gradle, commit, tag, push, release) without running it. Nothing is built, committed or published.
#
# Steps: preflight -> bump versionName + commit -> build APK + AAB -> verify signature/version ->
# SHA256SUMS -> tag -> push main + tag -> gh release create. The AAB is uploaded to Play by hand.
# "check && ok || fail" is intended: ok/info always succeed, fail exits (or just records in a dry run).
# shellcheck disable=SC2015
set -euo pipefail

REPO=eDEX-OS/edex-launcher
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
GRADLE_FILE=app/app/build.gradle.kts
KEY_ENV=${EDEX_KEY_ENV:-$HOME/.android/keys/edex-launcher-upload.env}
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}
PACKAGE=dev.nullsect0r.edexlauncher
# Same list as the "Play build guard" in .github/workflows/edex-build.yml.
FORBIDDEN_RE='android.permission.(READ_SMS|SEND_SMS|RECEIVE_SMS|RECEIVE_MMS|READ_CALL_LOG|REQUEST_INSTALL_PACKAGES|MANAGE_EXTERNAL_STORAGE|INTERACT_ACROSS_PROFILES|REQUEST_IGNORE_BATTERY_OPTIMIZATIONS|ACCESS_BACKGROUND_LOCATION|USE_FULL_SCREEN_INTENT|SCHEDULE_EXACT_ALARM|READ_MEDIA_IMAGES|READ_MEDIA_VIDEO)"'
FORBIDDEN_CLASS=LauncherAccessibilityService
PLAY_MANIFEST=app/app/build/intermediates/merged_manifest/playRelease/processPlayReleaseMainManifest/AndroidManifest.xml
# The machine is shared: serialise Gradle with the other eDEX builds when flock is available.
GRADLE_LOCK=${EDEX_GRADLE_LOCK:-/tmp/edex-gradle.lock}
if command -v flock >/dev/null; then GRADLE=(flock "$GRADLE_LOCK" ./gradlew); else GRADLE=(./gradlew); fi

DRY=0
usage() { sed -n '4,8p' "$0" | sed 's/^# \{0,1\}//'; exit 2; }
args=()
for a in "$@"; do
  case $a in
    --dry-run|-n) DRY=1 ;;
    -h|--help) usage ;;
    -*) echo "unknown option: $a" >&2; usage ;;
    *) args+=("$a") ;;
  esac
done
[ ${#args[@]} -eq 3 ] || usage
VER=${args[0]} CODE=${args[1]} NOTES=${args[2]}
TAG=v$VER
VNAME=$VER-edex
APK_NAME=eDEX-Launcher-$VER.apk
OUT=${EDEX_RELEASE_OUT:-$ROOT/app/app/build/edex-release/$VER}

cd "$ROOT"

say()  { printf '\n==> %s\n' "$*"; }
info() { printf '    %s\n' "$*"; }
die()  { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
FAILS=0
# Preflight failure: abort for real, keep going in a dry run so every problem is listed at once.
fail() { if [ $DRY = 1 ]; then printf '    FAIL (would abort): %s\n' "$*"; FAILS=$((FAILS + 1)); else die "$*"; fi; }
ok()   { printf '    ok: %s\n' "$*"; }
# Side-effecting command: printed in a dry run, run otherwise.
run() {
  if [ $DRY = 1 ]; then printf '    [dry-run] %s\n' "$(printf '%q ' "$@")"; else printf '    $ %s\n' "$*"; "$@"; fi
}

# ---------------------------------------------------------------- arguments
say "Release $TAG (versionName $VNAME, versionCode $CODE)$([ $DRY = 1 ] && echo ' [DRY RUN]')"
[[ $VER =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "version must look like 0.2.2 (got '$VER')"
[[ $CODE =~ ^[1-9][0-9]*$ ]] || die "versionCode must be a positive integer (got '$CODE')"
[ -f "$NOTES" ] || die "notes file not found: $NOTES"
NOTES=$(cd "$(dirname "$NOTES")" && pwd)/$(basename "$NOTES")

# ---------------------------------------------------------------- tools
say "Tools"
for t in git gh sha256sum keytool; do command -v "$t" >/dev/null || fail "$t not found"; done
BT=$(printf '%s\n' "$SDK"/build-tools/*/ | sort -V | tail -1); [ -d "$BT" ] || BT=
APKSIGNER=${BT}apksigner AAPT2=${BT}aapt2
[ -n "$BT" ] && [ -x "$APKSIGNER" ] && [ -x "$AAPT2" ] && ok "build-tools: $BT" || fail "apksigner/aapt2 not found under $SDK/build-tools"
gh auth status >/dev/null 2>&1 && ok "gh authenticated" || fail "gh is not authenticated (gh auth login)"
[ -f "$KEY_ENV" ] && ok "signing env: $KEY_ENV" || fail "signing env missing: $KEY_ENV"

# ---------------------------------------------------------------- notes
say "Release notes: $NOTES"
first_code=$(grep -oE 'versionCode[[:space:]]*[0-9]+' "$NOTES" | head -1 | grep -oE '[0-9]+$' || true)
if [ -z "$first_code" ]; then fail "notes do not contain 'versionCode $CODE' (the updater needs it)"
elif [ "$first_code" != "$CODE" ]; then fail "first 'versionCode N' in the notes is $first_code, not $CODE (the updater reads the first match)"
else ok "notes state versionCode $CODE"; fi
grep -q "$APK_NAME" "$NOTES" && ok "notes name $APK_NAME" || info "warning: notes don't mention $APK_NAME"
grep -q '@SHA256@' "$NOTES" && ok "notes have the @SHA256@ placeholder (filled after the build)" || info "warning: no @SHA256@ placeholder; the SHA-256 won't be in the notes"
if grep -q 'TODO' "$NOTES" || grep -qE '@[A-Z0-9_]+@' <<<"$(sed 's/@SHA256@//g' "$NOTES")"; then
  fail "notes still contain TODO or an unfilled @PLACEHOLDER@"
fi

# ---------------------------------------------------------------- git state
say "Git"
[ -z "$(git status --porcelain)" ] && ok "working tree clean" || fail "working tree is not clean"
BRANCH=$(git symbolic-ref --short -q HEAD || echo DETACHED)
[ "$BRANCH" = main ] && ok "on main" || fail "on '$BRANCH', not main"
if git fetch --quiet origin main 2>/dev/null; then
  [ "$(git rev-parse HEAD)" = "$(git rev-parse origin/main)" ] && ok "HEAD == origin/main" \
    || fail "HEAD ($(git rev-parse --short HEAD)) is not origin/main ($(git rev-parse --short origin/main)); pull or push first"
else fail "git fetch origin main failed"; fi
git rev-parse -q --verify "refs/tags/$TAG" >/dev/null && fail "tag $TAG exists locally" || ok "no local tag $TAG"
[ -n "$(git ls-remote --tags origin "refs/tags/$TAG" 2>/dev/null)" ] && fail "tag $TAG exists on origin" || ok "no remote tag $TAG"
gh release view "$TAG" -R "$REPO" >/dev/null 2>&1 && fail "GitHub release $TAG already exists" || ok "no GitHub release $TAG"

# ---------------------------------------------------------------- versionCode
say "versionCode"
MAXCODE=$(gh api --paginate "repos/$REPO/releases" -q '.[].body' 2>/dev/null \
  | grep -oE 'versionCode[[:space:]]*[0-9]+' | grep -oE '[0-9]+$' | sort -n | tail -1 || true)
if [ -z "$MAXCODE" ]; then fail "couldn't read versionCodes from existing GitHub releases"
elif [ "$CODE" -le "$MAXCODE" ]; then fail "versionCode $CODE is not above the highest released one ($MAXCODE)"
else ok "$CODE > highest released versionCode $MAXCODE"; fi
info "(Play keeps its own history; it rejects a code it has seen even if no GitHub release used it.)"

CUR_VNAME=$(sed -nE 's/^[[:space:]]*versionName = "([^"]+)".*/\1/p' "$GRADLE_FILE")
[ -n "$CUR_VNAME" ] || fail "no versionName line in $GRADLE_FILE"
info "current versionName: $CUR_VNAME"

# ---------------------------------------------------------------- tests + Play manifest guard
check_play_manifest() {
  [ -f "$PLAY_MANIFEST" ] || { fail "merged Play manifest not found: $PLAY_MANIFEST"; return; }
  if grep -E "$FORBIDDEN_RE" "$PLAY_MANIFEST" || grep -q "$FORBIDDEN_CLASS" "$PLAY_MANIFEST"; then
    fail "the Play manifest contains a permission/component Play rejects"
  else ok "Play manifest has no forbidden permissions"; fi
}
say "Unit tests + Play manifest guard"
run "${GRADLE[@]}" :edex:link:testDebugUnitTest :app:app:processPlayReleaseMainManifest
[ $DRY = 1 ] && info "[dry-run] would check $PLAY_MANIFEST for: $FORBIDDEN_RE, $FORBIDDEN_CLASS" || check_play_manifest

if [ $DRY = 1 ] && [ $FAILS -gt 0 ]; then info "$FAILS preflight check(s) failed; a real run would stop here. Showing the remaining steps anyway."; fi

# ---------------------------------------------------------------- bump
say "Bump versionName $CUR_VNAME -> $VNAME"
if [ "$CUR_VNAME" = "$VNAME" ]; then
  info "already $VNAME; no commit"
else
  run sed -i -E "s/^([[:space:]]*versionName = )\"[^\"]+\"/\\1\"$VNAME\"/" "$GRADLE_FILE"
  if [ $DRY = 0 ]; then
    grep -q "versionName = \"$VNAME\"" "$GRADLE_FILE" || die "versionName bump failed"
    git diff --stat
  fi
  run git commit -q -m "$VER" -m "versionName $VNAME, versionCode $CODE" -- "$GRADLE_FILE"
  BUMPED=1
fi
# Until the push, everything is local: say how to back out if a later step fails.
PUSHED=0
on_exit() {
  local rc=$?
  if [ $rc -ne 0 ] && [ $DRY = 0 ] && [ $PUSHED = 0 ]; then
    echo "Release aborted before pushing. To undo locally:" >&2
    [ "${BUMPED:-0}" = 1 ] && echo "  git reset --hard HEAD~1   # drop the version bump commit" >&2
    echo "  git tag -d $TAG 2>/dev/null" >&2
  elif [ $rc -ne 0 ] && [ $DRY = 0 ]; then
    echo "main and $TAG are pushed but the release step failed. Finish it with:" >&2
    echo "  gh release create $TAG -R $REPO --verify-tag --latest --title 'eDEX Launcher $VER' --notes-file $OUT/notes.md $OUT/$APK_NAME $OUT/SHA256SUMS" >&2
  fi
}
trap on_exit EXIT

# ---------------------------------------------------------------- build
# The signing secrets are only ever loaded in a subshell around the commands that need them (the Gradle build,
# without a daemon that would outlive it, and keytool), never into this shell, git, its hooks or gh.
with_signing_env() {
  ( set -a; # shellcheck disable=SC1090
    . "$KEY_ENV"; set +a
    [ -n "${ANDROID_KEYSTORE_FILE:-}" ] && [ -f "$ANDROID_KEYSTORE_FILE" ] \
      || { echo "ERROR: ANDROID_KEYSTORE_FILE not set or missing (release would fall back to the debug key)" >&2; exit 1; }
    "$@" )
}
say "Build (release-signed)"
if [ $DRY = 1 ]; then
  info "[dry-run] (with $KEY_ENV sourced in a subshell) $(printf '%q ' env VERSION_CODE_OVERRIDE="$CODE" "${GRADLE[@]}" --no-daemon clean :app:app:assembleDefaultRelease :app:app:bundlePlayRelease)"
else
  printf '    $ (signing env) %s\n' "${GRADLE[*]} --no-daemon clean :app:app:assembleDefaultRelease :app:app:bundlePlayRelease"
  with_signing_env env VERSION_CODE_OVERRIDE="$CODE" "${GRADLE[@]}" --no-daemon clean :app:app:assembleDefaultRelease :app:app:bundlePlayRelease \
    || die "release build failed"
fi
[ $DRY = 1 ] || check_play_manifest

APK_GLOB=app/app/build/outputs/apk/default/release
AAB=app/app/build/outputs/bundle/playRelease/app-play-release.aab

# ---------------------------------------------------------------- verify
say "Verify APK"
if [ $DRY = 1 ]; then
  info "[dry-run] apksigner verify --print-certs <apk>; cert SHA-256 must equal the upload key's (keytool)"
  info "[dry-run] aapt2 dump badging <apk>: package $PACKAGE, versionCode '$CODE', versionName '$VNAME'"
else
  mapfile -t apks < <(ls "$APK_GLOB"/*.apk 2>/dev/null)
  [ ${#apks[@]} -eq 1 ] || die "expected one APK in $APK_GLOB, found ${#apks[@]}"
  BUILT_APK=${apks[0]}
  [ -f "$AAB" ] || die "AAB not found: $AAB"
  certs=$("$APKSIGNER" verify --print-certs "$BUILT_APK") || die "apksigner verify failed"
  printf '%s\n' "$certs" | sed 's/^/    /'
  apk_sha=$(printf '%s\n' "$certs" | sed -nE 's/.*certificate SHA-256 digest: ([0-9a-f]+).*/\1/p' | head -1)
  # -storepass:env: the password never appears on keytool's command line (readable by other local users).
  # shellcheck disable=SC2016
  key_sha=$(with_signing_env sh -c 'keytool -list -v -keystore "$ANDROID_KEYSTORE_FILE" -storepass:env ANDROID_KEYSTORE_PASSWORD -alias "$ANDROID_KEY_ALIAS"' 2>/dev/null \
    | sed -nE 's/^[[:space:]]*SHA256: ([0-9A-F:]+).*/\1/p' | head -1 | tr -d : | tr 'A-F' 'a-f')
  [ -n "$apk_sha" ] && [ "$apk_sha" = "$key_sha" ] || die "APK signer ($apk_sha) is not the upload key ($key_sha)"
  ok "signed with the upload key ($apk_sha)"
  badging=$("$AAPT2" dump badging "$BUILT_APK" | sed -n 1p)  # sed drains the pipe: head -1 made aapt2 die of SIGPIPE under pipefail
  info "$badging"
  [[ $badging == *"name='$PACKAGE'"* ]] || die "package is not $PACKAGE"
  [[ $badging == *"versionCode='$CODE'"* ]] || die "APK versionCode doesn't match $CODE"
  [[ $badging == *"versionName='$VNAME'"* ]] || die "APK versionName doesn't match $VNAME"
  ok "APK is $PACKAGE $VNAME ($CODE)"
fi

# ---------------------------------------------------------------- artifacts + SHA256SUMS
say "Artifacts in $OUT"
run mkdir -p "$OUT"
if [ $DRY = 1 ]; then
  info "[dry-run] cp <apk> $OUT/$APK_NAME; (cd $OUT && sha256sum $APK_NAME > SHA256SUMS)"
  info "[dry-run] notes -> $OUT/notes.md with @SHA256@ replaced"
  SHA=@SHA256@
else
  cp "$BUILT_APK" "$OUT/$APK_NAME"
  (cd "$OUT" && sha256sum "$APK_NAME" > SHA256SUMS && sha256sum -c SHA256SUMS)
  SHA=$(cut -d' ' -f1 "$OUT/SHA256SUMS")
  sed "s/@SHA256@/$SHA/g" "$NOTES" > "$OUT/notes.md"
  ok "SHA-256 $SHA"
fi

# ---------------------------------------------------------------- tag + push + release
say "Tag and push"
run git tag -a "$TAG" -m "eDEX Launcher $VER (versionCode $CODE)"
run git push origin main "refs/tags/$TAG"
PUSHED=1

say "GitHub release"
run gh release create "$TAG" -R "$REPO" --verify-tag --latest --title "eDEX Launcher $VER" \
  --notes-file "$OUT/notes.md" "$OUT/$APK_NAME" "$OUT/SHA256SUMS"
if [ $DRY = 0 ]; then
  body=$(gh release view "$TAG" -R "$REPO" --json body -q .body)
  [[ $body =~ versionCode[[:space:]]*$CODE([^0-9]|$) ]] && ok "release body states versionCode $CODE" || die "published body lacks versionCode $CODE; fix it with gh release edit"
fi

# ---------------------------------------------------------------- Play
say "Google Play (manual)"
info "AAB:         $ROOT/$AAB"
info "versionCode: $CODE   versionName: $VNAME"
info "Upload it in Play Console -> eDEX Launcher -> Test and release -> Closed testing -> Create release."
info "See docs/RELEASING.md for the declarations Play asks about."
if [ $DRY = 1 ]; then
  say "Dry run finished: $FAILS preflight failure(s). Nothing was built, committed or published."
  [ $FAILS -eq 0 ] || exit 1
else
  say "Released $TAG: https://github.com/$REPO/releases/tag/$TAG"
fi
