#!/usr/bin/env bash
# Baut die Release-APK und legt sie auf den Branch "apk" (ein einziger Commit,
# wird jedes Mal ersetzt). Download am Handy:
#   https://github.com/Krypt0pr0xy/PocketNETScan/raw/apk/PocketNETScan.apk
# version.json dort liest die Update-Funktion der App.
set -euo pipefail
cd "$(dirname "$0")/.."
BUILD_ID=$(date +%s)
if [ "${1:-}" = "--no-build" ]; then BUILD_ID=0; else ./gradlew -q assembleRelease -PselfUpdate -PbuildId="$BUILD_ID"; fi
APK=app/build/outputs/apk/release/PocketNETScan-signed.apk
# own key + rotation lineage (installs over the early debug-signed versions), see sign_release.sh
scripts/sign_release.sh app/build/outputs/apk/release/app-release.apk "$APK" >/dev/null
VER=$(grep -oP 'versionName = "\K[^"]+' app/build.gradle.kts)
CODE=$(grep -oP 'versionCode = \K[0-9]+' app/build.gradle.kts)
REV=$(git rev-parse --short HEAD)
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
git -C "$TMP" init -q -b apk
cp "$APK" "$TMP/PocketNETScan.apk"
# PC-Version: Debian- und Arch-Paket
scripts/build-linux.sh "$BUILD_ID" >/dev/null
cp desktop/build/dist/PocketNETScan.deb desktop/build/dist/PocketNETScan.pkg.tar.zst "$TMP/"
SHA=$(sha256sum "$APK" | cut -d' ' -f1)
printf '{"versionCode":%s,"buildId":%s,"versionName":"%s","commit":"%s","sha256":"%s","url":"https://github.com/Krypt0pr0xy/PocketNETScan/raw/apk/PocketNETScan.apk"}\n' \
  "$CODE" "$BUILD_ID" "$VER" "$REV" "$SHA" > "$TMP/version.json"
printf 'PocketNETScan %s (Commit %s)\n\nAndroid: https://github.com/Krypt0pr0xy/PocketNETScan/raw/apk/PocketNETScan.apk\nDebian/Ubuntu: https://github.com/Krypt0pr0xy/PocketNETScan/raw/apk/PocketNETScan.deb\nArch Linux: https://github.com/Krypt0pr0xy/PocketNETScan/raw/apk/PocketNETScan.pkg.tar.zst\n' "$VER" "$REV" > "$TMP/README.md"
git -C "$TMP" add -A
git -C "$TMP" -c user.name="$(git config user.name)" -c user.email="$(git config user.email)" commit -qm "APK $VER ($REV)"
git fetch -q "$TMP" apk
git push -qf origin FETCH_HEAD:refs/heads/apk
echo "https://github.com/Krypt0pr0xy/PocketNETScan/raw/apk/PocketNETScan.apk"
