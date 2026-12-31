#!/bin/sh
# Baut hole.c fuer beide Prozessorarten. Braucht nur clang und lld.
set -e
cd "$(dirname "$0")"
out=../../app/src/main/jniLibs
for t in "arm64-v8a aarch64-linux-android28" "armeabi-v7a armv7a-linux-androideabi28"; do
  set -- $t
  mkdir -p "$out/$1"
  # Seiten zu 16 KB verlangen neuere Android-Versionen.
  clang --target="$2" -O2 -fPIC -ffreestanding -fno-stack-protector -fno-unwind-tables -fno-asynchronous-unwind-tables -fvisibility=hidden -Wall -Werror -nostdlib -shared -fuse-ld=lld \
    -Wl,-soname,libhole.so -Wl,-z,max-page-size=16384 -Wl,--build-id=none -Wl,-s -Wl,--hash-style=both -o "$out/$1/libhole.so" hole.c
done
ls -l "$out"/*/libhole.so
