#!/bin/bash
# Plants known KNEE changes, checks that the tests fail, and always puts the files back.
# Usage: tools/mutation-check.sh
#    or: ./gradlew :core:mutationCheck
# Needs a clean tree and libraries already fetched (the Gradle runs use --offline).
set -euo pipefail
cd "$(dirname "$0")/.."

kotlin=core/src/main/kotlin/com/xlab/core/raw/Develop.kt
cpp=core/src/main/cpp/xlab.cpp
kotlin_orig='private const val KNEE = 0.6f'
kotlin_mut='private const val KNEE = 0.2f'
cpp_orig='static const float KNEE = 0.6f;'
cpp_mut='static const float KNEE = 0.2f;'

if [ -n "$(git status --porcelain)" ]; then
    echo "working tree is not clean" >&2
    git status --porcelain >&2
    exit 1
fi

work=$(mktemp -d)
cp "$kotlin" "$work/Develop.kt"
cp "$cpp" "$work/xlab.cpp"
gradle_pid=

restore() {
    cp "$work/Develop.kt" "$kotlin"
    cp "$work/xlab.cpp" "$cpp"
}

stop_gradle() {
    if [ -n "${gradle_pid:-}" ] && kill -0 "$gradle_pid" 2>/dev/null; then
        kill -TERM "$gradle_pid" 2>/dev/null || true
        wait "$gradle_pid" 2>/dev/null || true
    fi
    gradle_pid=
}

cleanup() {
    stop_gradle
    restore
    rm -rf "$work"
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

once() { # file, exact text
    local n
    n=$(grep -F -c -- "$2" "$1" || true)
    if [ "$n" != 1 ]; then
        echo "$1: expected 1 occurrence of $2, found $n" >&2
        exit 1
    fi
}

replace() { # file, old, new
    python3 - "$1" "$2" "$3" <<'PY'
import pathlib, sys
path, old, new = sys.argv[1:]
p = pathlib.Path(path)
text = p.read_text()
n = text.count(old)
if n != 1:
    raise SystemExit(f"{path}: expected 1 occurrence of {old!r}, found {n}")
p.write_text(text.replace(old, new, 1))
PY
}

once "$kotlin" "$kotlin_orig"
once "$cpp" "$cpp_orig"

expect_fail() { # label, gradle args...
    local label=$1
    shift
    local log status
    log="$work/gradle.log"
    set +e
    ./gradlew --offline --rerun-tasks "$@" >"$log" 2>&1 &
    gradle_pid=$!
    wait "$gradle_pid"
    status=$?
    gradle_pid=
    set -e
    restore
    if [ "$status" -eq 0 ]; then
        echo "$label: tests passed; the planted change was not caught" >&2
        cat "$log" >&2
        exit 1
    fi
    if ! grep -q "There were failing tests" "$log"; then
        echo "$label: Gradle failed, but not because a test failed" >&2
        cat "$log" >&2
        exit 1
    fi
    echo "$label: tests failed as expected"
    grep -E "FAILED$|tests completed" "$log" || true
}

echo "1/3 Kotlin KNEE 0.6 -> 0.2, NativeTest must catch the drift"
replace "$kotlin" "$kotlin_orig" "$kotlin_mut"
expect_fail "Kotlin-only KNEE" :core:test --tests com.xlab.core.NativeTest

echo "2/3 C++ KNEE 0.6 -> 0.2, NativeTest must catch the drift"
replace "$cpp" "$cpp_orig" "$cpp_mut"
expect_fail "C++-only KNEE" :core:test --tests com.xlab.core.NativeTest

echo "3/3 KNEE 0.6 -> 0.2 in both, DevelopTest must catch the picture change"
replace "$kotlin" "$kotlin_orig" "$kotlin_mut"
replace "$cpp" "$cpp_orig" "$cpp_mut"
expect_fail "paired KNEE" :core:test --tests com.xlab.core.raw.DevelopTest

restore
if [ -n "$(git status --porcelain)" ] || ! git diff --quiet || ! git diff --cached --quiet; then
    echo "files were not restored" >&2
    git status --porcelain >&2
    git diff >&2
    exit 1
fi
echo "tree is clean"
