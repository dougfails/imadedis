#!/usr/bin/env bash
# Makes IMadeDis's update-signing key (Ed25519). Run it yourself in a terminal: OpenSSL asks for a
# passphrase (typed, not shown, never written anywhere by this script).
#
# The AppImage and RG SP builds only install an update whose SHA256SUMS.txt is signed with this key
# (tools/collect-release.sh signs it). The private key lives outside the project:
# ~/.config/imadedis-release/imadedis-update.pem (IMADEDIS_KEYS moves it), encrypted with the
# passphrase. Back up the file AND the passphrase like the release key: without them, those builds
# can't be updated from inside IMadeDis any more (people would have to download by hand).
# The public half goes into gradle.properties (imadedis.updateKey): it is public, commit it.
set -euo pipefail
cd "$(dirname "$0")/.."
DIR="${IMADEDIS_KEYS:-$HOME/.config/imadedis-release}"
KEY="$DIR/imadedis-update.pem"
if [ -e "$KEY" ]; then echo "An update key already exists: $KEY (not touched)."; exit 1; fi
mkdir -p "$DIR"; chmod 700 "$DIR"
echo "Making the update key in $KEY"
echo "Choose a strong passphrase and save it in your password manager first. OpenSSL asks twice."
( umask 077; openssl genpkey -algorithm ed25519 -aes-256-cbc -out "$KEY" )
chmod 600 "$KEY"
echo "OpenSSL asks for the passphrase once more, to read the public half:"
PUB=$(openssl pkey -in "$KEY" -pubout -outform DER | tail -c 32 | od -An -tx1 | tr -d ' \n')
[ ${#PUB} -eq 64 ] || { echo "Could not read the public key"; exit 1; }
sed -i "s/^imadedis.updateKey=.*/imadedis.updateKey=$PUB/" gradle.properties
echo
echo "Done. Public key (now in gradle.properties as imadedis.updateKey): $PUB"
echo "Back up $KEY together with the passphrase."
