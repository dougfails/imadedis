#!/bin/sh
# Builds the card folder for BaseOS: System/frontend (the IMadeDis binary) and System/imadedis/
# (assets, libraries, RetroArch and cores when built, licence texts). Used by deploy.sh (SSH to a
# handheld) and package.sh (the release zip). Usage: baseos/make-card.sh [out folder]
# IMADEDIS_RELEASE=1 leaves the development-only legacy art out (docs/ASSETS.md).
set -eu
cd "$(dirname "$0")/.."
JAVA_HOME=${JAVA_HOME:-$HOME/Android/jdk-21} ./gradlew -q :baseos:linkReleaseExecutableLinuxArm64
OUT=${1:-baseos/build/spike-card}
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
# licence texts (GPL for IMadeDis, third-party notices)
cp LICENSE "$OUT/System/imadedis/LICENSE.txt"
cp docs/notices/THIRD_PARTY_NOTICES.txt "$OUT/System/imadedis/"
