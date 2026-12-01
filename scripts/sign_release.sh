#!/bin/sh
# Signs the release APK with the own key AND the key-rotation lineage (old debug key -> release key),
# so the app installs as an update over the early test versions (signed with the debug key).
# Usage: scripts/sign_release.sh <in.apk> <out.apk>
set -e
cd "$(dirname "$0")/.."
BT=${BUILD_TOOLS:-$(ls -d ${ANDROID_HOME:-/opt/android-sdk}/build-tools/* | tail -1)}
set -a; . ./keystore.properties; set +a
# v2 is signed with the old key (oldest in the lineage), v3 with the release key plus lineage: Android 9+ sees the release key.
"$BT/apksigner" sign --ks keystore/old-debug.keystore --ks-pass pass:android --ks-key-alias androiddebugkey \
  --next-signer --ks "keystore/$(basename "$storeFile")" --ks-pass "pass:$storePassword" --ks-key-alias "$keyAlias" --key-pass "pass:$keyPassword" \
  --lineage keystore/lineage.bin --rotation-min-sdk-version 28 --v1-signing-enabled false \
  --out "$2" "$1"
"$BT/apksigner" verify --print-certs "$2" | grep "DN"
