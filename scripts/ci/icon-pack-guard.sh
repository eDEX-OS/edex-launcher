#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
# Fails if any tracked or new (non-ignored) file names a specific third-party icon pack.
# The denylist lives only here; do not repeat these names in docs or code.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"

self="scripts/ci/icon-pack-guard.sh"

# Case-insensitive extended regex alternatives (names, authors, package ids).
deny='arcticons|arctic[ _-]?icons|lawn[ _-]?icons|donnnno|whicons|candycons|delta[ _-]?icons|frost[ _-]?icons|pix[ _-]?material[ _-]?you|lines[ _-]?icon[ _-]?pack|moxy[ _-]?icons|vector[ _-]?icons[ _-]?pack|aurora[ _-]?icons'

# Exact "path<TAB>line content" pairs that may match. Keep this to functional ids the owner chose to keep.
#  - upstream's grayscale-map provider list (a package id the installer must recognize, not a recommendation)
allow=$'services/icons/src/main/java/de/mm20/launcher2/icons/loaders/GrayscaleMapIconPackInstaller.kt\t        "app.lawnchair.lawnicons",'

fail=0
while IFS= read -r -d '' f; do
  [[ "$f" == "$self" ]] && continue
  [[ -f "$f" ]] || continue
  # -I skips binary files; -n gives line numbers.
  while IFS= read -r hit; do
    n="${hit%%:*}"; text="${hit#*:}"
    if [[ $'\n'"$allow"$'\n' == *$'\n'"$f"$'\t'"$text"$'\n'* ]]; then continue; fi
    echo "icon-pack-guard: $f:$n: $text"
    fail=1
  done < <(grep -InEi -- "$deny" "$f" || true)
done < <(git ls-files -z --cached --others --exclude-standard)

if (( fail )); then
  echo "icon-pack-guard: FAIL (do not name specific icon packs; see $self)" >&2
  exit 1
fi
echo "icon-pack-guard: OK"
