#!/bin/bash
# Runs tools/arm/check.inc under qemu-aarch64: the NEON shortcuts of xlab.cpp, which the tests on this computer never reach, against
# plain loops. Usage: tools/arm/check.sh [an xlab.cpp to check instead]   Needs ANDROID_HOME with an NDK, and qemu-aarch64.
set -e
here=$(cd "$(dirname "$0")" && pwd)
clang=$(ls -d "$ANDROID_HOME"/ndk/*/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android29-clang++ | tail -1)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cat "${1:-$here/../../core/src/main/cpp/xlab.cpp}" "$here/check.inc" > "$work/check.cpp"
"$clang" -std=c++17 -O3 -ffast-math -static "$work/check.cpp" -o "$work/check"
qemu-aarch64 -cpu max "$work/check" && echo "ARM shortcuts agree with plain loops"
