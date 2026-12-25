#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
#
# Draft GitHub release notes for eDEX Launcher from the commits since the last release tag.
#
#   scripts/edex-release-notes.sh [--since <tag>] <version> <versionCode> > notes.md
#
# Output follows the existing releases (see v0.1.5, v0.2.1): Download/SHA-256 header carrying
# "versionCode N" (parsed by the in-app updater), a summary line, "## New" bullets, "Includes
# everything from", then "## Install / update" (which the in-app updater hides). Edit the result:
# replace the TODO summary and rewrite the bullets for users. @SHA256@ is filled in by
# scripts/edex-release.sh. Internal commits (CI, docs, store listing, ...) are listed on stderr only.
set -euo pipefail

REPO=eDEX-OS/edex-launcher
ROOT=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
SINCE=
args=()
while [ $# -gt 0 ]; do
  case $1 in
    --since) SINCE=${2:?--since needs a tag}; shift ;;
    -h|--help) sed -n '4,6p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) args+=("$1") ;;
  esac
  shift
done
[ ${#args[@]} -eq 2 ] || { echo "usage: $0 [--since <tag>] <version> <versionCode>" >&2; exit 2; }
VER=${args[0]} CODE=${args[1]}
[[ $VER =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "version must look like 0.2.2" >&2; exit 2; }
[[ $CODE =~ ^[1-9][0-9]*$ ]] || { echo "versionCode must be a positive integer" >&2; exit 2; }

cd "$ROOT"
[ -n "$SINCE" ] || SINCE=$(git describe --tags --abbrev=0 --match 'v[0-9]*.[0-9]*.[0-9]*' HEAD)
PREV=${SINCE#v}
echo "drafting $VER from $SINCE..HEAD" >&2

# Commits that don't change the app for users go to stderr instead of the notes.
INTERNAL_RE='^(CI|ci|Docs?|docs?|Play listing|Store|store|Privacy|README|Readme|Build|build|Release|release|Merge|Revert "?[0-9])[: ]|^[0-9]+\.[0-9]+\.[0-9]+$'
bullets=() internal=()
while IFS= read -r subj; do
  [ -n "$subj" ] || continue
  if [[ $subj =~ $INTERNAL_RE ]]; then internal+=("$subj"); continue; fi
  subj=$(sed -E 's/^[0-9]+\.[0-9]+\.[0-9]+: //' <<<"$subj")   # "0.2.1: fix ..." -> "fix ..."
  bullets+=("- $subj")
done < <(git log --no-merges --reverse --format=%s "$SINCE..HEAD")

if [ ${#internal[@]} -gt 0 ]; then
  echo "left out (internal):" >&2
  printf '  %s\n' "${internal[@]}" >&2
fi
[ ${#bullets[@]} -gt 0 ] || bullets=("- TODO: no user-facing commits since $SINCE")

cat <<EOF
**Download:** \`eDEX-Launcher-$VER.apk\` (Android 8.0+, versionCode $CODE)
**SHA-256:** \`@SHA256@\`

TODO: one-line summary of $VER.

## New
$(printf '%s\n' "${bullets[@]}")

Includes everything from [$PREV](https://github.com/$REPO/releases/tag/$SINCE).

## Install / update
The launcher offers this update itself (Settings → About → Updates), or install it over 0.1.x directly (same signing key). For a new install, see [0.1.0](https://github.com/$REPO/releases/tag/v0.1.0). If you installed from Google Play, uninstall that copy once and install this APK instead (Play uses a different signing key).

Verify: \`sha256sum -c SHA256SUMS\`
EOF
