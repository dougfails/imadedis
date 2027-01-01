#!/bin/sh
# Builds the RG SP (BaseOS) release zip: the card folder without development art, plus INSTALL.txt.
# Usage: baseos/package.sh   -> baseos/build/IMadeDis-<version>-RG-SP-BaseOS.zip
set -eu
cd "$(dirname "$0")/.."
VERSION=$(sed -n 's/^private const val VERSION = "\(.*\)"/\1/p' baseos/src/linuxMain/kotlin/dev/imadedis/baseos/Main.kt)
[ -f baseos/retroarch/out/retroarch ] || { echo "RetroArch not built (baseos/retroarch/build-retroarch.sh): a release needs it"; exit 1; }
OUT=baseos/build/release-card
IMADEDIS_RELEASE=1 baseos/make-card.sh "$OUT"
[ ! -d "$OUT/System/imadedis/assets/legacy" ] || { echo "legacy art in a release package"; exit 1; }
cat > "$OUT/INSTALL.txt" <<TXT
IMadeDis $VERSION for the Anbernic RG SP (BaseOS)

1. Put BaseOS on the SD card first (https://github.com/pvaibhav/BaseOS).
2. Copy the System folder from this zip to the root of the card, merging it with the System
   folder already there. You get System/frontend and System/imadedis/.
3. Put your games in a folder at the card's root: ROMs/<system> (ES-DE's layout, e.g. ROMs/gb),
   or the Slot / NextUI layouts (Games/GB, Roms/...). BIOS files go in BIOS/.
4. Start the RG SP. BaseOS runs System/frontend, which is IMadeDis.

Wi-Fi: Start Menu (the M button) > System > Wi-Fi network.
To go back to another front end, delete System/frontend from the card.

Bug reports: Start Menu > About > Make a bug report, then attach the file to a new issue at
https://github.com/dougfails/imadedis/issues
Licences: System/imadedis/LICENSE.txt and THIRD_PARTY_NOTICES.txt. This package includes two
emulator cores that are free for non-commercial use only: pass it on freely, never sell it.
TXT
ZIP="$PWD/baseos/build/IMadeDis-$VERSION-RG-SP-BaseOS.zip"
rm -f "$ZIP"
(cd "$OUT" && zip -qr -X "$ZIP" INSTALL.txt System)
echo "built $ZIP ($(du -h "$ZIP" | cut -f1))"
