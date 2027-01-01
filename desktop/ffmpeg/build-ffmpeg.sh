#!/bin/sh
# A slim FFmpeg for the desktop screensaver (LGPL-2.1+, shared libraries, source: ffmpeg.org), built
# in an Ubuntu 22.04 container: only what game videos need - MP4/MOV, MKV/WebM, AVI, FLV, Ogg, MP3
# files; H.264, HEVC, VP8, VP9, MPEG-4, MPEG-2, Theora video; AAC, MP3, Opus, Vorbis, FLAC, PCM audio
# - plus swscale and swresample. No network, no hardware decoding, nothing from the system but libc
# (--disable-autodetect), each library finding the others beside it ($ORIGIN). Output: out/lib, out/include.
set -eu
cd "$(dirname "$0")"
VER=8.1.4
mkdir -p out work
podman run --rm -v "$PWD:/w:Z" -w /w/work docker.io/library/ubuntu:22.04 sh -euc "
  export DEBIAN_FRONTEND=noninteractive
  apt-get update -qq >/dev/null
  apt-get install -y -qq --no-install-recommends gcc libc6-dev make nasm pkg-config patchelf curl ca-certificates xz-utils >/dev/null
  [ -d ffmpeg-$VER ] || curl -sfL https://ffmpeg.org/releases/ffmpeg-$VER.tar.xz | tar xJ
  cd ffmpeg-$VER
  ./configure --prefix=/w/out --enable-shared --disable-static --enable-pic \
    --disable-programs --disable-doc --disable-avdevice --disable-avfilter --disable-network --disable-autodetect \
    --disable-everything --enable-protocol=file \
    --enable-demuxer=mov,matroska,avi,flv,ogg,mp3 \
    --enable-decoder=h264,hevc,vp8,vp9,mpeg4,mpeg2video,theora,aac,aac_latm,mp3,mp3float,opus,vorbis,flac,pcm_s16le \
    --enable-parser=h264,hevc,vp8,vp9,mpeg4video,mpegvideo,aac,aac_latm,mpegaudio,opus,vorbis,flac \
    --enable-bsf=h264_mp4toannexb,hevc_mp4toannexb,vp9_superframe_split \
    --enable-swscale --enable-swresample > /w/work/configure.log 2>&1 || { tail -30 /w/work/configure.log; exit 1; }
  make -j\$(nproc) > /w/work/make.log 2>&1 || { tail -40 /w/work/make.log; exit 1; }
  make install > /w/work/install.log 2>&1
  # each library finds the others beside it (they are dlopen'ed by full path from the AppImage)
  for f in /w/out/lib/lib*.so.*.*.*; do patchelf --set-rpath '\$ORIGIN' \$f; done
  cp COPYING.LGPLv2.1 /w/out/LICENSE.txt
"
ls -la out/lib/*.so.*
