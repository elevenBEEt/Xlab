#!/bin/bash
# Counts the ARM instructions per pixel of the C++ merge and develop, in an emulator (qemu-user). This is a stand-in for
# work, and so for heat, that does not depend on the computer. It is not a temperature and not a time.
# Usage: tools/arm/count.sh [another xlab.cpp to compare with, beside its parts]...   Needs ANDROID_HOME with an NDK, and qemu-aarch64.
set -e
here=$(cd "$(dirname "$0")" && pwd)
clang=$(ls -d "$ANDROID_HOME"/ndk/*/toolchains/llvm/prebuilt/*/bin/aarch64-linux-android29-clang++ | tail -1)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
count() { # step, denoise
    qemu-aarch64 -cpu max,pauth-impdef=on -one-insn-per-tb -d exec,nochain -D /dev/stdout "$work/bench" "$1" "$work/out" "$2" | grep -c ^Trace > "$work/$1$2" || true
}
for source in "$here/../../core/src/main/cpp/xlab.cpp" "$@"; do
    printf '#include "%s"\n#include "%s"\n' "$(realpath "$source")" "$here/bench.inc" > "$work/bench.cpp"
    "$clang" -std=c++17 -O3 -ffast-math -static "$work/bench.cpp" -o "$work/bench"
    count nothing .6 & count merge .6 & count bracket .6 & count develop .6 & count develop 0 & wait
    per() { echo $((($(cat "$work/$1") - $(cat "$work/nothing.6")) / 12288)); }
    echo "$source: merge of 6 $(per merge.6), merge of a normal photo $(per bracket.6), develop $(per develop.6), develop without denoise $(per develop0)"
done
