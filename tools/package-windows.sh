#!/usr/bin/env bash
# Builds a portable Windows version (no installation, no Java needed): dist/AVVOMIKA-Windows-x64.zip
# Usage: tools/package-windows.sh /path/to/OpenJDK21U-jre_x64_windows_hotspot_*.zip [version]
# (Temurin JRE: https://adoptium.net, verify its .sha256.txt). On Windows itself, "gradlew packageMsi" builds an installer instead.
set -euo pipefail
cd "$(dirname "$0")/.."
JRE_ZIP="$1"
VERSION="${2:-$(grep "^appVersion=" gradle.properties | cut -d= -f2)}"
./gradlew -q :desktopApp:packageUberJarForCurrentOS -PappVersion="$VERSION"
JAR=$(ls desktopApp/build/compose/jars/*.jar | head -1)
OUT=dist/AVVOMIKA-Windows-x64
rm -rf "$OUT" "$OUT.zip"; mkdir -p "$OUT/app"
unzip -q "$JRE_ZIP" -d "$OUT"; mv "$OUT"/jdk-*-jre "$OUT/jre"
cp "$JAR" "$OUT/app/avvomika.jar"
zip -q -d "$OUT/app/avvomika.jar" 'libskiko-linux-*' || true   # Linux native renderer is not needed on Windows
cp desktopApp/icons/avvomika.ico "$OUT/app/translator-ts4.ico"
printf '@echo off\r\nstart "" "%%~dp0jre\\bin\\javaw.exe" -Xmx2g -Dfile.encoding=UTF-8 -jar "%%~dp0app\\avvomika.jar" %%*\r\n' > "$OUT/AVVOMIKA.bat"
printf '@echo off\r\nchcp 65001 >nul\r\n"%%~dp0jre\\bin\\java.exe" -Xmx2g -Dfile.encoding=UTF-8 -jar "%%~dp0app\\avvomika.jar" %%*\r\npause\r\n' > "$OUT/AVVOMIKA-diagnostika.bat"
cp LICENSE "$OUT/LICENSE.txt"; [ -f THIRD_PARTY_NOTICES.md ] && cp THIRD_PARTY_NOTICES.md "$OUT/"
{ printf "\xEF\xBB\xBF"; cat docs/README-Windows.txt; } > "$OUT/PROCHTI-README.txt"
(cd dist && zip -qr AVVOMIKA-Windows-x64.zip AVVOMIKA-Windows-x64)
ls -la dist/AVVOMIKA-Windows-x64.zip

# Installer (Setup.exe) — needs NSIS 3 (makensis): apt install nsis / https://nsis.sourceforge.io
if command -v makensis >/dev/null; then
  makensis -V2 -DVERSION="$VERSION" -DSRC="$PWD/$OUT" -DOUTFILE="$PWD/dist/AVVOMIKA-Setup-$VERSION.exe" installer/avvomika.nsi
  ls -la "dist/AVVOMIKA-Setup-$VERSION.exe"
else
  echo "makensis not found: installer skipped (portable zip is ready)"
fi
