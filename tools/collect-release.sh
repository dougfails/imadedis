#!/usr/bin/env bash
# Gathers a release's files into dist/<version>/ with their release names, writes SHA256SUMS.txt
# and signs it with the update key (OpenSSL asks for the update key's passphrase). Run it yourself
# after building:
#   tools/build-release.sh                        (the signed APK; asks for the release key password)
#   IMADEDIS_RELEASE=1 desktop/appimage.sh        (the AppImage)
#   baseos/package.sh                             (the RG SP zip)
# Then attach everything in dist/<version>/ to the GitHub release (tag v<version>).
set -euo pipefail
cd "$(dirname "$0")/.."
VERSION=$(sed -n 's/^imadedis.version=//p' gradle.properties)
PUB=$(sed -n 's/^imadedis.updateKey=//p' gradle.properties)
KEY="${IMADEDIS_KEYS:-$HOME/.config/imadedis-release}/imadedis-update.pem"
[ -f "$KEY" ] && [ -n "$PUB" ] || { echo "No update key: run tools/make-update-key.sh first."; exit 1; }
OUT="dist/$VERSION"
mkdir -p "$OUT"
copy() { if [ -f "$1" ]; then cp "$1" "$OUT/$2"; echo "  $2"; else echo "  missing: $1 (skipped)"; fi; }
echo "Collecting $VERSION into $OUT:"
copy app/build/outputs/apk/release/app-release.apk "IMadeDis-$VERSION-Android.apk"
copy desktop/build/IMadeDis-x86_64.AppImage "IMadeDis-$VERSION-x86_64.AppImage"
copy "baseos/build/IMadeDis-$VERSION-RG-SP-BaseOS.zip" "IMadeDis-$VERSION-RG-SP-BaseOS.zip"
# the APK must carry this version (an old build lying around would otherwise be sent out under a new name)
if [ -f "$OUT/IMadeDis-$VERSION-Android.apk" ]; then
    AAPT="$HOME/Android/Sdk/build-tools/$(ls "$HOME/Android/Sdk/build-tools" | sort -V | tail -1)/aapt2"
    V=$("$AAPT" dump badging "$OUT/IMadeDis-$VERSION-Android.apk" 2>/dev/null | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")
    [ "$V" = "$VERSION" ] || { echo "The APK says version '$V', not $VERSION: rebuild it with tools/build-release.sh."; exit 1; }
fi
(cd "$OUT" && rm -f SHA256SUMS.txt SHA256SUMS.txt.sig && sha256sum IMadeDis-* > SHA256SUMS.txt)
echo "Signing SHA256SUMS.txt (OpenSSL asks for the update key's passphrase):"
openssl pkeyutl -sign -inkey "$KEY" -rawin -in "$OUT/SHA256SUMS.txt" -out "$OUT/SHA256SUMS.txt.sig"
# check it with the public key from gradle.properties, as IMadeDis will
DER=$(mktemp); trap 'rm -f "$DER"' EXIT
{ printf '\x30\x2a\x30\x05\x06\x03\x2b\x65\x70\x03\x21\x00'; echo "$PUB" | xxd -r -p; } > "$DER"
openssl pkeyutl -verify -pubin -keyform DER -inkey "$DER" -rawin -in "$OUT/SHA256SUMS.txt" -sigfile "$OUT/SHA256SUMS.txt.sig" >/dev/null \
    && echo "Signature checks out against gradle.properties' update key." \
    || { echo "The signature does NOT match gradle.properties' update key."; exit 1; }
echo
cat "$OUT/SHA256SUMS.txt"
echo "Attach everything in $OUT to the GitHub release v$VERSION."
