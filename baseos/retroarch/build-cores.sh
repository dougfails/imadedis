#!/bin/sh
# Cross-builds IMadeDis's own libretro cores for BaseOS (glibc 2.35 AArch64, Cortex-A53) in the
# same Ubuntu 22.04 container as build-retroarch.sh, without root or emulation.
# Output: baseos/retroarch/out/cores/<name>_libretro.so + SOURCES.txt (repository and commit of
# each core: the GPL cores need a source offer). Usage: build-cores.sh [core ...] (default: all).
#
#   core               systems        licence
#   gambatte           GB, GBC        GPL-2.0
#   gpsp               GBA            GPL-2.0
#   mgba               GBA (GB/GBC)   MPL-2.0
#   fceumm             NES            GPL-2.0
#   snes9x             SNES           Snes9x licence (free, non-commercial; not GPL)
#   mednafen_supafaust SNES           GPL-2.0
#   genesis_plus_gx    Genesis, SMS   Genesis Plus GX licence (free, non-commercial; not GPL)
#   pcsx_rearmed       PS1            GPL-2.0
set -eu
cd "$(dirname "$0")"
mkdir -p out/cores work/cores
CORES="${*:-gambatte gpsp mgba fceumm snes9x mednafen_supafaust genesis_plus_gx pcsx_rearmed}"
podman run --rm -v "$PWD:/w:Z" -w /w/work/cores docker.io/library/ubuntu:22.04 sh -euc "
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq >/dev/null
  apt-get install -y -qq --no-install-recommends gcc-aarch64-linux-gnu g++-aarch64-linux-gnu libc6-dev-arm64-cross make cmake git ca-certificates >/dev/null
  export CC=aarch64-linux-gnu-gcc CXX=aarch64-linux-gnu-g++ AR=aarch64-linux-gnu-ar
  get() { # name repo
    [ -d \$1 ] || git clone -q --depth 1 --recurse-submodules --shallow-submodules https://github.com/\$2.git \$1
    echo \"\$1  https://github.com/\$2  \$(git -C \$1 rev-parse HEAD)\" >> /w/out/cores/SOURCES.new
  }
  out() { aarch64-linux-gnu-strip \$1 -o /w/out/cores/\$(basename \$1); echo \"built \$(basename \$1)\"; }
  : > /w/out/cores/SOURCES.new
  for c in $CORES; do
    log=/w/work/cores/\$c.log
    case \$c in
      gambatte) get gambatte libretro/gambatte-libretro
        make -C gambatte -f Makefile.libretro platform=unix -j\$(nproc) CC=\$CC CXX=\$CXX >\$log 2>&1 && out gambatte/gambatte_libretro.so ;;
      gpsp) get gpsp libretro/gpsp
        make -C gpsp platform=arm64 -j\$(nproc) CC=\$CC CXX=\$CXX >\$log 2>&1 && out gpsp/gpsp_libretro.so ;;
      mgba) get mgba libretro/mgba
        # upstream mGBA: the libretro core is a CMake target; everything else off
        { cmake -S mgba -B mgba/build-lr -DCMAKE_SYSTEM_NAME=Linux -DCMAKE_SYSTEM_PROCESSOR=aarch64 -DCMAKE_C_COMPILER=\$CC -DCMAKE_CXX_COMPILER=\$CXX \
            -DCMAKE_BUILD_TYPE=Release -DBUILD_LIBRETRO=ON -DBUILD_SDL=OFF -DBUILD_QT=OFF -DBUILD_GL=OFF -DBUILD_GLES2=OFF -DBUILD_GLES3=OFF \
            -DUSE_FFMPEG=OFF -DUSE_ZLIB=OFF -DUSE_PNG=OFF -DUSE_LIBZIP=OFF -DUSE_SQLITE3=OFF -DUSE_ELF=OFF -DUSE_LUA=OFF -DUSE_EDITLINE=OFF \
            -DUSE_EPOXY=OFF -DUSE_DISCORD_RPC=OFF -DUSE_MINIZIP=OFF -DUSE_LZMA=OFF -DSKIP_LIBRARY=ON -DBUILD_SHARED=OFF -DBUILD_STATIC=OFF \
          && make -C mgba/build-lr mgba_libretro -j\$(nproc); } >\$log 2>&1 && out mgba/build-lr/mgba_libretro.so ;;
      fceumm) get fceumm libretro/libretro-fceumm
        make -C fceumm -f Makefile.libretro platform=unix -j\$(nproc) CC=\$CC CXX=\$CXX >\$log 2>&1 && out fceumm/fceumm_libretro.so ;;
      snes9x) get snes9x libretro/snes9x
        make -C snes9x/libretro platform=unix -j\$(nproc) CC=\$CC CXX=\$CXX >\$log 2>&1 && out snes9x/libretro/snes9x_libretro.so ;;
      mednafen_supafaust) get supafaust libretro/supafaust
        make -C supafaust platform=unix -j\$(nproc) CC=\$CC CXX=\$CXX >\$log 2>&1 && out supafaust/mednafen_supafaust_libretro.so ;;
      genesis_plus_gx) get genesis_plus_gx libretro/Genesis-Plus-GX
        make -C genesis_plus_gx -f Makefile.libretro platform=unix -j\$(nproc) CC=\$CC CXX=\$CXX >\$log 2>&1 && out genesis_plus_gx/genesis_plus_gx_libretro.so ;;
      pcsx_rearmed) get pcsx_rearmed libretro/pcsx_rearmed
        make -C pcsx_rearmed -f Makefile.libretro platform=unix ARCH=arm64 DYNAREC=ari64 -j\$(nproc) CC=\$CC CXX=\$CXX >\$log 2>&1 && out pcsx_rearmed/pcsx_rearmed_libretro.so ;;
      *) echo \"unknown core \$c\" ;;
    esac || { echo \"FAILED \$c (log: work/cores/\$c.log)\"; tail -15 \$log; }
  done
"
# keep the commits of every core built so far (one line per core, newest wins)
touch out/cores/SOURCES.txt
cat out/cores/SOURCES.txt out/cores/SOURCES.new | awk '{l[$1]=$0} END {for (k in l) print l[k]}' | sort > out/cores/SOURCES.tmp
mv out/cores/SOURCES.tmp out/cores/SOURCES.txt; rm -f out/cores/SOURCES.new
ls -la out/cores
