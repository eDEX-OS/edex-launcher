#!/usr/bin/env bash
# SPDX-License-Identifier: AGPL-3.0-or-later
# Builds p2ppeer.apk (test tool, not shipped) with the SDK's aapt2/javac/d8/apksigner; no Gradle.
# Output: $OUT (default /tmp/p2ppeer) /p2ppeer.apk, signed with the debug keystore.
set -euo pipefail
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
BT=$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)
JAR=$SDK/platforms/$(ls "$SDK/platforms" | sort -V | tail -1)/android.jar
OUT=${OUT:-/tmp/p2ppeer}
rm -rf "$OUT"; mkdir -p "$OUT/classes" "$OUT/dex"
"$BT/aapt2" link -o "$OUT/base.apk" --manifest AndroidManifest.xml -I "$JAR"
javac -source 17 -target 17 -cp "$JAR" -d "$OUT/classes" $(find src -name '*.java')
"$BT/d8" --min-api 33 --lib "$JAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
"$BT/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android --out "$OUT/p2ppeer.apk" "$OUT/aligned.apk"
echo "$OUT/p2ppeer.apk"
