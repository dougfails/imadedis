#!/bin/sh
# Builds IMadeDis for desktop Linux (x86-64) and assembles a runnable folder:
#   desktop/build/IMadeDis/imadedis        the program (Kotlin/Native, SDL2 found at run time)
#   desktop/build/IMadeDis/assets/          IMadeDis's art, fonts, web page, ES-DE's *Linux* tables
# Usage: desktop/stage.sh [deck-host]   - with a host, the folder is copied to ~/IMadeDis-dev on it
# (SSH as deck@host with ~/.ssh/imadedis_deck) and can be started there with ~/IMadeDis-dev/imadedis.
set -eu
cd "$(dirname "$0")/.."
JAVA_HOME=${JAVA_HOME:-$HOME/Android/jdk-21} ./gradlew -q :baseos:linkReleaseExecutableLinuxX64
OUT=desktop/build/IMadeDis
rm -rf "$OUT"; mkdir -p "$OUT/assets"
cp baseos/build/bin/linuxX64/releaseExecutable/imadedis.kexe "$OUT/imadedis"
cp -r app/src/main/assets/shells app/src/main/assets/boards app/src/main/assets/wallpapers app/src/main/assets/theme \
      app/src/main/assets/i18n app/src/main/assets/sfx app/src/main/assets/web app/src/main/assets/fit_defaults.json "$OUT/assets/"
cp -r baseos/assets/slots baseos/assets/fonts "$OUT/assets/"
cp -r desktop/assets/esde "$OUT/assets/"
# the libraries IMadeDis brings itself (x86-64): PDFium for manuals, libjpeg-turbo; licences beside them
mkdir -p "$OUT/lib" && cp -r desktop/lib/. "$OUT/lib/"
# development builds only: the original Slot / Markus / Fragile art (a release must leave it out, docs/ASSETS.md)
[ "${IMADEDIS_RELEASE:-}" = 1 ] || [ ! -d app/src/debug/assets/legacy ] || cp -r app/src/debug/assets/legacy "$OUT/assets/"
if [ $# -ge 1 ]; then
  SSH="ssh -i $HOME/.ssh/imadedis_deck -o StrictHostKeyChecking=accept-new deck@$1"
  $SSH 'pkill -x imadedis 2>/dev/null; rm -rf ~/IMadeDis-dev && mkdir -p ~/IMadeDis-dev'
  tar -C "$OUT" -cf - . | $SSH 'tar -C ~/IMadeDis-dev -xf -'
  echo "copied to $1:~/IMadeDis-dev"
fi
echo "staged: $OUT"
