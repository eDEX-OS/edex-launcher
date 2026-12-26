#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
# Fails if an image or video file under app/, core/ or edex/wallpaper/ is not in the allowlist below,
# so personal wallpaper photos/videos (or depth packs) never end up in the APK. Add a new asset here on purpose.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

media='\.(png|jpe?g|webp|gif|bmp|heic|heif|avif|tiff?|ico|mp4|webm|mkv|mov|avi|m4v|3gp|ogv)$'

allow=$(cat <<'LIST'
app/app/src/main/res/drawable-hdpi/ic_wikipedia.webp
app/app/src/main/res/drawable-mdpi/ic_wikipedia.webp
app/app/src/main/res/drawable-xhdpi/ic_wikipedia.webp
app/app/src/main/res/drawable-xxhdpi/ic_wikipedia.webp
app/app/src/main/res/drawable-xxxhdpi/ic_wikipedia.webp
core/base/src/debug/res/mipmap-hdpi/ic_launcher_foreground.png
core/base/src/debug/res/mipmap-mdpi/ic_launcher_foreground.png
core/base/src/debug/res/mipmap-xhdpi/ic_launcher_foreground.png
core/base/src/debug/res/mipmap-xxhdpi/ic_launcher_foreground.png
core/base/src/debug/res/mipmap-xxxhdpi/ic_launcher_foreground.png
core/base/src/main/res/drawable-xhdpi/ic_badge_gdrive.webp
core/base/src/main/res/drawable-xxhdpi/ic_badge_gdrive.webp
core/base/src/main/res/drawable-xxxhdpi/ic_badge_gdrive.webp
core/base/src/main/res/mipmap-hdpi/ic_launcher_foreground.png
core/base/src/main/res/mipmap-mdpi/ic_launcher_foreground.png
core/base/src/main/res/mipmap-xhdpi/ic_launcher_foreground.png
core/base/src/main/res/mipmap-xxhdpi/ic_launcher_foreground.png
core/base/src/main/res/mipmap-xxxhdpi/ic_launcher_foreground.png
core/base/src/nightly/res/mipmap-hdpi/ic_launcher_background.png
core/base/src/nightly/res/mipmap-hdpi/ic_launcher_foreground.png
core/base/src/nightly/res/mipmap-mdpi/ic_launcher_background.png
core/base/src/nightly/res/mipmap-mdpi/ic_launcher_foreground.png
core/base/src/nightly/res/mipmap-xhdpi/ic_launcher_background.png
core/base/src/nightly/res/mipmap-xhdpi/ic_launcher_foreground.png
core/base/src/nightly/res/mipmap-xxhdpi/ic_launcher_background.png
core/base/src/nightly/res/mipmap-xxhdpi/ic_launcher_foreground.png
core/base/src/nightly/res/mipmap-xxxhdpi/ic_launcher_background.png
core/base/src/nightly/res/mipmap-xxxhdpi/ic_launcher_foreground.png
LIST
)

fail=0
while IFS= read -r -d '' f; do
  lower="${f,,}"
  # Depth wallpaper packs / the owner's wallpaper set are user content: never commit one anywhere in the repo.
  if [[ "$lower" =~ evopack|evo[-_]?wall ]]; then echo "asset-guard: wallpaper pack: $f"; fail=1; continue; fi
  case "$f" in app/*|core/*|edex/wallpaper/*) ;; *) continue ;; esac
  [[ "$lower" =~ $media ]] || continue
  if ! grep -qxF -- "$f" <<<"$allow"; then echo "asset-guard: not allowlisted: $f"; fail=1; fi
done < <(git ls-files -z --cached --others --exclude-standard)

if (( fail )); then
  echo "asset-guard: FAIL (add intended assets to the allowlist in scripts/ci/asset-guard.sh)" >&2
  exit 1
fi
echo "asset-guard: OK"
