#!/bin/sh
# Builds IMadeDis-x86_64.AppImage: desktop/stage.sh's folder laid out as an AppDir, squashed with
# mksquashfs and put behind the AppImage type-2 runtime (desktop/appimage/runtime-x86_64, fetched
# once from a pinned AppImage/type2-runtime release and checked against its SHA-256).
# Usage: desktop/appimage.sh   (IMADEDIS_RELEASE=1 leaves the legacy art out, as for a release)
set -eu
cd "$(dirname "$0")/.."
RUNTIME=desktop/appimage/runtime-x86_64
[ -f "$RUNTIME" ] || { echo "missing $RUNTIME (see desktop/appimage/RUNTIME.txt)"; exit 1; }
desktop/stage.sh
APPDIR=desktop/build/IMadeDis.AppDir
rm -rf "$APPDIR"; mkdir -p "$APPDIR/usr/bin" "$APPDIR/usr/share/imadedis" "$APPDIR/usr/lib"
cp desktop/build/IMadeDis/imadedis "$APPDIR/usr/bin/"
cp -r desktop/build/IMadeDis/assets "$APPDIR/usr/share/imadedis/"
cp -r desktop/build/IMadeDis/lib/. "$APPDIR/usr/lib/"
cp desktop/appimage/AppRun desktop/appimage/imadedis.desktop "$APPDIR/"
cp LICENSE "$APPDIR/usr/share/imadedis/LICENSE.txt"; cp docs/notices/THIRD_PARTY_NOTICES.txt "$APPDIR/usr/share/imadedis/"
cp desktop/imadedis.png "$APPDIR/imadedis.png"; ln -s imadedis.png "$APPDIR/.DirIcon"
OUT=desktop/build/IMadeDis-x86_64.AppImage
rm -f "$OUT" desktop/build/appdir.squashfs
mksquashfs "$APPDIR" desktop/build/appdir.squashfs -root-owned -noappend -comp zstd -quiet
cat "$RUNTIME" desktop/build/appdir.squashfs > "$OUT"
chmod +x "$OUT"
rm desktop/build/appdir.squashfs
echo "built $OUT ($(du -h "$OUT" | cut -f1))"
