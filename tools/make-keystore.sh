#!/usr/bin/env bash
# Creates the signing key for the Android APK (once). Keep keystore/avvomika-release.jks safe:
# updates of the installed app must be signed with the same key.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p keystore
PASS="${AVVOMIKA_KS_PASS:-avvomika-local}"
[ -f keystore/avvomika-release.jks ] && { echo "keystore/avvomika-release.jks already exists"; exit 0; }
keytool -genkeypair -v -keystore keystore/avvomika-release.jks -alias avvomika -keyalg RSA -keysize 3072 -validity 18250 \
  -storepass "$PASS" -keypass "$PASS" -dname "CN=AVVOMIKA, O=AVVOMIKA, C=RU"
