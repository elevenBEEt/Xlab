#!/bin/sh
# Signs the release build with the key outside this repository and checks the result.
# Usage: tools/sign.sh out.apk     The key: ${XLAB_KEY:-~/.xlab-key}/xlab.p12 and password.txt
set -eu
cd "$(dirname "$0")/.."
out=${1:?where should the signed app go}
key=${XLAB_KEY:-$HOME/.xlab-key}
in=app/build/outputs/apk/release/app-release-unsigned.apk
tools=${ANDROID_HOME:?}/build-tools/37.0.0
expected=2db42c8fbd424c2e45a58350b2aa809cd1000fcd3393926d3fac7e5d1b836cc8

part=$out.part
trap 'rm -f "$part"' EXIT
"$tools/zipalign" -c -P 16 4 "$in"
"$tools/apksigner" sign --ks "$key/xlab.p12" --ks-key-alias xlab --ks-pass "file:$key/password.txt" \
    --lineage app/key-history.bin --min-sdk-version 29 --rotation-min-sdk-version 29 \
    --v1-signing-enabled false --v2-signing-enabled false --v4-signing-enabled false --out "$part" "$in"
"$tools/apksigner" verify --min-sdk-version 29 --print-certs "$part" | grep -q "SHA-256 digest: $expected" ||
    { echo "not signed with the key of this app" >&2; exit 1; }
mv "$part" "$out"
echo "signed: $out"
