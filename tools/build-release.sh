#!/usr/bin/env bash
# Builds the signed Android release APK. Run it yourself: it asks for the release key's password
# (not shown, not saved; only passed to this one Gradle run).
set -euo pipefail
cd "$(dirname "$0")/.."
export JAVA_HOME="${JAVA_HOME:-$HOME/Android/jdk-21}"
# the SDK from local.properties, else ANDROID_HOME, else the usual place
grep -q '^sdk.dir=' local.properties 2>/dev/null || { [ -n "${ANDROID_HOME:-}" ] || [ ! -d "$HOME/Android/Sdk" ] || export ANDROID_HOME="$HOME/Android/Sdk"; }
DIR="${IMADEDIS_KEYS:-$HOME/.config/imadedis-release}"
[ -f "$DIR/imadedis-release.jks" ] || { echo "No release key in $DIR: run tools/make-release-key.sh first."; exit 1; }
grep -q '^screenscraper.devpassword=.' local.properties 2>/dev/null || echo "Note: no ScreenScraper developer login in local.properties: this build's scraper will offer libretro only."
read -rsp "Release key password: " IMADEDIS_KEY_PASSWORD; echo
export IMADEDIS_KEY_PASSWORD
./gradlew -q assembleRelease
APK=app/build/outputs/apk/release/app-release.apk
"$HOME/Android/Sdk/build-tools/$(ls "$HOME/Android/Sdk/build-tools" | sort -V | tail -1)/apksigner" verify --print-certs "$APK" | grep -E "SHA-256|DN"
echo "Signed: $APK"
