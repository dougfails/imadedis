#!/usr/bin/env bash
# Makes IMadeDis's Android release signing key. Run it yourself in a terminal: keytool asks for the
# password (typed, not shown, never written anywhere by this script).
#
# The key lives outside the project: ~/.config/imadedis-release/imadedis-release.jks (IMADEDIS_KEYS
# moves it). Every update must be signed with this same key, or Android refuses to install it over
# the old version: back up the .jks file AND the password (password manager + an offline copy).
# Losing either means users have to uninstall to get a new version.
set -euo pipefail
KEYTOOL="${JAVA_HOME:-$HOME/Android/jdk-21}/bin/keytool"
DIR="${IMADEDIS_KEYS:-$HOME/.config/imadedis-release}"
KEY="$DIR/imadedis-release.jks"
if [ -e "$KEY" ]; then echo "A release key already exists: $KEY (not touched)."; exit 1; fi
mkdir -p "$DIR"; chmod 700 "$DIR"
echo "Making the release key in $KEY"
echo "Choose a strong password and save it in your password manager first. keytool asks twice."
# The certificate is public (it is inside every APK): only the app's name goes in it, nothing personal.
"$KEYTOOL" -genkeypair -keystore "$KEY" -storetype PKCS12 -alias imadedis \
    -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=IMadeDis, O=IMadeDis"
chmod 600 "$KEY"
echo
echo "Done. Public fingerprint (safe to share; keytool asks for the password once more):"
"$KEYTOOL" -list -v -keystore "$KEY" -alias imadedis | grep -E "SHA256:" || true
echo
echo "Now back up $KEY (e.g. a USB stick kept somewhere safe) together with the password."
