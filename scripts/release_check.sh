#!/bin/sh
# Release check, run before every bigger release (see docs/RELEASE.md):
# unit tests including the layout audit on 7 screen configurations, lint, release build.
# Afterwards look through the screenshots in app/build/layout-audit/<screen>/.
set -e
cd "$(dirname "$0")/.."
./gradlew --offline -q testDebugUnitTest lintDebug assembleRelease
echo "OK: tests, layout audit and lint passed."
echo "Screenshots: app/build/layout-audit/ ($(find app/build/layout-audit -name '*.png' | wc -l) pages)"
echo "Next: scripts/sign_release.sh app/build/outputs/apk/release/app-release.apk releases/PocketNETScan-<version>.apk"
