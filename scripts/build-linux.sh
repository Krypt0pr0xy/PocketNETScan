#!/usr/bin/env bash
# Baut die PC-Version für Linux x86_64 (mit eigener kleiner Java-Laufzeit, nichts weiter nötig):
#   desktop/build/dist/PocketNETScan.deb            Debian/Ubuntu/Mint:  sudo apt install ./PocketNETScan.deb
#   desktop/build/dist/PocketNETScan.pkg.tar.zst    Arch/Manjaro:        sudo pacman -U PocketNETScan.pkg.tar.zst
set -euo pipefail
cd "$(dirname "$0")/../desktop"
BUILD_ID=${1:-$(date +%s)}
VER=$(grep -oP 'versionName = "\K[^"]+' ../app/build.gradle.kts)
./gradlew -q jarLinux nativeLib -PbuildId="$BUILD_ID"
DIST=$PWD/build/dist

# Laufzeit per jlink aus einem Temurin-JDK mit AWT/X11 (das JDK auf dem Server ist "headless")
CACHE="$HOME/.cache/pocketnote-jdk/linux"
JDK=$(ls -d "$CACHE"/jdk-21* 2>/dev/null | tail -1 || true)
if [ -z "$JDK" ]; then
  mkdir -p "$CACHE"
  curl -sfL "https://api.adoptium.net/v3/binary/latest/21/ga/linux/x64/jdk/hotspot/normal/eclipse" | tar -xz -C "$CACHE"
  JDK=$(ls -d "$CACHE"/jdk-21* | tail -1)
fi
R=build/pkg; rm -rf "$R"; mkdir -p "$R/opt/pocketnetscan/lib" "$R/usr/bin" "$R/usr/share/applications" "$R/usr/share/icons/hicolor/256x256/apps"
"$JDK/bin/jlink" --module-path "$JDK/jmods" --output "$R/opt/pocketnetscan/runtime" \
  --add-modules java.base,java.desktop,java.logging,java.naming,java.xml,java.management,jdk.unsupported,jdk.crypto.ec,jdk.accessibility,jdk.localedata \
  --include-locales=de,en --strip-debug --no-header-files --no-man-pages --compress=zip-6
[ -f "$R/opt/pocketnetscan/runtime/lib/libawt_xawt.so" ] || { echo "Laufzeit ohne Oberfläche (AWT)" >&2; exit 1; }
cp "$DIST/PocketNETScan.jar" build/native/libpnsnative.so "$R/opt/pocketnetscan/lib/"
cp ../docs/icon.png "$R/usr/share/icons/hicolor/256x256/apps/pocketnetscan.png"
cat > "$R/usr/bin/pocketnetscan" <<'SH'
#!/bin/sh
D=/opt/pocketnetscan
exec "$D/runtime/bin/java" -Xmx768m -Djava.library.path="$D/lib" -jar "$D/lib/PocketNETScan.jar" "$@"
SH
chmod 755 "$R/usr/bin/pocketnetscan"
cat > "$R/usr/share/applications/pocketnetscan.desktop" <<'TXT'
[Desktop Entry]
Type=Application
Name=PocketNETScan
Comment=Netzwerk-Scanner und -Werkzeuge
Comment[en]=Network scanner and tools
Exec=pocketnetscan
Icon=pocketnetscan
Categories=Network;System;Monitor;
Terminal=false
StartupWMClass=app-pocketnetscan-desktop-MainKt
TXT
find "$R" -type d -exec chmod 755 {} +
DESC="Netzwerk-Scanner und -Werkzeuge: Geräte, Ports, WLAN, Speedtest, Netz-Sicherheit, Berichte"

# ---- Debian ----
rm -rf build/deb; cp -a "$R" build/deb; mkdir -p build/deb/DEBIAN
cat > build/deb/DEBIAN/control <<TXT
Package: pocketnetscan
Version: $VER
Architecture: amd64
Maintainer: PocketNETScan <pocketnetscan@users.noreply.github.com>
Installed-Size: $(du -sk "$R" | cut -f1)
Depends: libc6, libx11-6, libxext6, libxrender1, libxtst6, libxi6, libfontconfig1, libfreetype6, libgl1, iproute2, iputils-ping, xdg-utils
Recommends: network-manager, iw, fonts-dejavu-core
Section: net
Priority: optional
Homepage: https://github.com/Krypt0pr0xy/PocketNETScan
Description: $DESC
 PC-Version der Android-App PocketNETScan mit denselben Prüfungen.
TXT
dpkg-deb --root-owner-group -Zxz --build build/deb "$DIST/PocketNETScan.deb" >/dev/null

# ---- Arch ----
{
  echo "pkgname = pocketnetscan"; echo "pkgbase = pocketnetscan"; echo "pkgver = $VER-1"; echo "pkgdesc = $DESC"
  echo "url = https://github.com/Krypt0pr0xy/PocketNETScan"; echo "builddate = $(date +%s)"
  echo "packager = PocketNETScan <pocketnetscan@users.noreply.github.com>"; echo "size = $(( $(du -sk "$R" | cut -f1) * 1024 ))"
  echo "arch = x86_64"; echo "license = custom"
  for d in glibc libx11 libxext libxrender libxtst libxi fontconfig freetype2 libglvnd iproute2 iputils xdg-utils ttf-dejavu; do echo "depend = $d"; done
  echo "optdepend = networkmanager: WLAN-Liste"; echo "optdepend = iw: Signal des verbundenen WLANs"
} > "$R/.PKGINFO"
OUT="$DIST/PocketNETScan.pkg.tar.zst"; rm -f "$OUT"
( cd "$R" && export LC_ALL=C.UTF-8 && fakeroot -- bsdtar -czf .MTREE --format=mtree --options='!all,use-set,type,uid,gid,mode,time,size,sha256,link' .PKGINFO opt usr \
  && fakeroot -- bsdtar -cf - .MTREE .PKGINFO opt usr | zstd -q -15 -T0 -o "$OUT" )
ls -1sh "$DIST"/PocketNETScan.deb "$OUT"
