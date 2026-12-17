#!/usr/bin/env bash
set -euo pipefail
ndk="${1:?NDK directory required}"
out="${2:?Output directory required}"
src="$(cd "$(dirname "$0")" && pwd)/controller.c"
toolchain="$ndk/toolchains/llvm/prebuilt"
host="$(find "$toolchain" -mindepth 1 -maxdepth 1 -type d -print -quit)"
for pair in 'arm64-v8a:aarch64-linux-android' 'armeabi-v7a:armv7a-linux-androideabi' 'x86_64:x86_64-linux-android' 'x86:i686-linux-android'; do
  abi="${pair%%:*}"
  target="${pair#*:}"
  mkdir -p "$out/$abi"
  "$host/bin/${target}28-clang" -std=c11 -D_GNU_SOURCE -Wall -Wextra -Werror -O2 -fPIE -pie \
    -Wl,-z,max-page-size=16384 "$src" -o "$out/$abi/libreeler_input.so"
done
