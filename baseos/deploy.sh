#!/bin/sh
# Builds IMadeDis for BaseOS and copies it to a handheld running BaseOS over SSH, then restarts the
# frontend session (BaseOS's init starts it again). Usage: deploy-spike.sh [host]  (default rgsp.local)
# The card gets System/frontend (BaseOS runs it before any other frontend) and System/imadedis/.
# To go back to another frontend, delete System/frontend from the card.
set -eu
HOST=${1:-rgsp.local}
KEY=${KEY:-$HOME/.ssh/imadedis_rgsp}
cd "$(dirname "$0")/.."
JAVA_HOME=${JAVA_HOME:-$HOME/Android/jdk-21} ./gradlew -q :baseos:linkReleaseExecutableLinuxArm64
OUT=baseos/build/spike-card
rm -rf "$OUT"; mkdir -p "$OUT/System"
cp baseos/build/bin/linuxArm64/releaseExecutable/frontend.kexe "$OUT/System/frontend"
# IMadeDis's own (release-safe) art and the libraries it brings
mkdir -p "$OUT/System/imadedis/assets" "$OUT/System/imadedis/lib"
cp -r app/src/main/assets/shells app/src/main/assets/boards app/src/main/assets/wallpapers app/src/main/assets/theme app/src/main/assets/esde app/src/main/assets/i18n app/src/main/assets/sfx app/src/main/assets/web app/src/main/assets/fit_defaults.json "$OUT/System/imadedis/assets/"
cp baseos/lib/libturbojpeg.so.0 baseos/lib/libturbojpeg.copyright "$OUT/System/imadedis/lib/"
cp baseos/lib/libpdfium.so "$OUT/System/imadedis/lib/"; cp -r baseos/lib/pdfium-licenses "$OUT/System/imadedis/lib/"
cp -r baseos/assets/slots baseos/assets/fonts "$OUT/System/imadedis/assets/"
# development deploys only: the original Slot / Markus / Fragile art (Art = Original in the System page,
# as Android's debug builds). A release package must leave this folder out (docs/ASSETS.md).
[ "${IMADEDIS_RELEASE:-}" = 1 ] || [ ! -d app/src/debug/assets/legacy ] || cp -r app/src/debug/assets/legacy "$OUT/System/imadedis/assets/"
cp baseos/scripts/wifi.sh "$OUT/System/imadedis/"
cp baseos/assets/bootlogo.bmp "$OUT/System/imadedis/assets/"
# RetroArch (built by baseos/retroarch/build-retroarch.sh), when there is one
if [ -f baseos/retroarch/out/retroarch ]; then mkdir -p "$OUT/System/imadedis/retroarch"; cp baseos/retroarch/out/retroarch "$OUT/System/imadedis/retroarch/"; fi
# our own libretro cores (built by baseos/retroarch/build-cores.sh), found before any other front end's
if ls baseos/retroarch/out/cores/*_libretro.so >/dev/null 2>&1; then mkdir -p "$OUT/System/imadedis/cores"; cp baseos/retroarch/out/cores/*_libretro.so baseos/retroarch/out/cores/SOURCES.txt "$OUT/System/imadedis/cores/"; fi
SSH="ssh -i $KEY -o StrictHostKeyChecking=accept-new root@$HOST"
tar -C "$OUT" -cf - System | $SSH 'cd /mnt/sdcard && tar -xf - && sync'
# End the running frontend (the session execs it, so it is the session's process); init then
# respawns frontend-session, which starts System/frontend. Daemons the old frontend started
# (Wi-Fi, SSH) keep running until a reboot - after a reboot System/frontend has no Wi-Fi of its own yet.
$SSH 'rm -rf /mnt/sdcard/imadedis-spike.log /mnt/sdcard/System/imadedis-spike; rm -f /mnt/sdcard/imadedis.log; for p in $(ps | grep -E "System/(slot|frontend)" | grep -v grep | awk "{print \$1}"); do kill $p; done; true'
echo "deployed to $HOST; log: ssh root@$HOST cat /mnt/sdcard/imadedis.log"
