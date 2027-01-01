#!/bin/sh
# Cross-builds RetroArch for BaseOS (glibc 2.35 AArch64, Mali fbdev EGL + GLES, ALSA, linuxraw
# joystick input; no X11/Wayland/KMS/udev) in an Ubuntu 22.04 container, without root or
# emulation. Output: baseos/retroarch/out/retroarch. RetroArch is GPLv3 (source: libretro/RetroArch).
set -eu
cd "$(dirname "$0")"
VER=1.19.1
mkdir -p out work
podman run --rm -v "$PWD:/w:Z" -w /w/work docker.io/library/ubuntu:22.04 sh -euc "
  export DEBIAN_FRONTEND=noninteractive
  dpkg --add-architecture arm64
  sed -i 's/^deb /deb [arch=amd64] /' /etc/apt/sources.list
  printf 'deb [arch=arm64] http://ports.ubuntu.com/ubuntu-ports jammy main universe\ndeb [arch=arm64] http://ports.ubuntu.com/ubuntu-ports jammy-updates main universe\n' > /etc/apt/sources.list.d/arm64.list
  apt-get update -qq >/dev/null
  apt-get install -y -qq --no-install-recommends gcc-aarch64-linux-gnu g++-aarch64-linux-gnu libc6-dev-arm64-cross make pkg-config curl ca-certificates >/dev/null
  # the ARM headers and libraries RetroArch builds against, unpacked into a sysroot (installing them
  # beside the amd64 ones clashes); BaseOS supplies the real libEGL/libGLESv2/libasound at run time
  mkdir -p /sysroot /debs && cd /debs
  apt-get download -qq libegl-dev:arm64 libgles-dev:arm64 libegl1:arm64 libgles2:arm64 libglvnd0:arm64 libgles1:arm64 \
    libasound2-dev:arm64 libasound2:arm64 libglvnd-dev:arm64 libgl-dev:arm64 libgl1:arm64 libglx-dev:arm64 libglx0:arm64 libx11-dev:arm64 x11proto-dev 2>/dev/null || true
  for d in *.deb; do dpkg -x \$d /sysroot; done
  cd /w/work
  [ -d RetroArch-$VER ] || curl -sL https://github.com/libretro/RetroArch/archive/refs/tags/v$VER.tar.gz | tar xz
  cd RetroArch-$VER
  export CC=aarch64-linux-gnu-gcc CXX=aarch64-linux-gnu-g++
  export PKG_CONFIG_LIBDIR=/sysroot/usr/lib/aarch64-linux-gnu/pkgconfig:/sysroot/usr/share/pkgconfig PKG_CONFIG_SYSROOT_DIR=/sysroot
  export CFLAGS='-O2 -march=armv8-a+crc -mtune=cortex-a53 -I/sysroot/usr/include -I/sysroot/usr/include/aarch64-linux-gnu'
  export CXXFLAGS=\"\$CFLAGS\"
  export LDFLAGS='-L/sysroot/usr/lib/aarch64-linux-gnu -Wl,-rpath-link,/sysroot/usr/lib/aarch64-linux-gnu'
  ./configure --host=aarch64-linux-gnu \
    --disable-x11 --disable-wayland --disable-kms --disable-vulkan --disable-qt --disable-sdl --disable-sdl2 \
    --disable-pulse --disable-jack --disable-oss --disable-udev --disable-ffmpeg --disable-discord --disable-freetype \
    --disable-opengl1 --disable-opengl_core --disable-videocore --disable-v4l2 \
    --enable-alsa --enable-egl --enable-opengles --enable-opengles3 --enable-mali_fbdev \
    > /w/work/configure.log 2>&1 || { tail -30 /w/work/configure.log; exit 1; }
  grep -E 'Checking.*(mali|EGL|OpenGLES|ALSA|udev)|MALI|GLES' /w/work/configure.log | head -20
  make -j\$(nproc) > /w/work/make.log 2>&1 || { tail -40 /w/work/make.log; exit 1; }
  aarch64-linux-gnu-strip retroarch -o /w/out/retroarch
"
ls -la out/retroarch
