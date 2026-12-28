#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
here="$PWD/experiments/jwks-sharing"
mkdir -p build
work=$(mktemp -d "$PWD/build/jwks-sharing.XXXXXX")
echo "$work"
git archive f168d87 | tar -xf - -C "$work"
cd "$work"
git apply "$here/integration.patch"
cp "$here/JwksCache.kt" "$here/SharedState.kt" kmp-jwt/src/
cp "$here/StoreTest.kt" kmp-jwt/test/
cp "$here/SharingTest.kt" "$here/ParityTest.kt" http-jwt/test/
case "${1:-jvm}" in
    stage) exit 0 ;;
    jvm) platform="-p jvm" ;;
    all) platform="" ;;
    *) echo "Use stage, jvm or all" >&2; exit 2 ;;
esac
for module in kmp-jwt http-jwt; do
    ./kotlin test -m "$module" $platform >"$module.log" 2>&1 || { tail -50 "$module.log"; exit 1; }
    echo "$module passed"
done
./kotlin build -m http-jwt -p wasmWasi >wasi.log 2>&1 || { tail -50 wasi.log; exit 1; }
echo "http-jwt compiled for wasmWasi"
