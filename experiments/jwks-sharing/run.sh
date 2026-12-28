#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
here="$PWD/experiments/jwks-sharing"
# A parent pnpm workspace can redirect the Wasm tests' Playwright installation.
work=$(mktemp -d "${TMPDIR:-/tmp}/jwks-sharing.XXXXXX")
echo "$work"
git archive f168d87 | tar -xf - -C "$work"
cd "$work"
git apply "$here/integration.patch"
cp "$here/JwksCache.kt" "$here/SharedState.kt" kmp-jwt/src/
cp "$here/StoreTest.kt" "$here/CoordinationTest.kt" "$here/RecoveryTest.kt" kmp-jwt/test/
mkdir -p kmp-jwt/test@jvm
cp "$here/ThreadedTest.kt" kmp-jwt/test@jvm/
cp "$here/SharingTest.kt" "$here/ParityTest.kt" "$here/HttpOverlapTest.kt" http-jwt/test/
case "${1:-jvm}" in
    stage) exit 0 ;;
    restart)
        cp "$here/ProcessRestart.kt" kmp-jwt/test@jvm/
        export JWKS_CHECKPOINT="$work/checkpoint.json"
        for action in write read; do
            JWKS_ACTION="$action" ./kotlin test -m kmp-jwt -p jvm \
                --include-classes=io.github.nomisrev.jwt.ProcessRestart >"$action.log" 2>&1 || {
                tail -45 "$action.log"; exit 1
            }
            test -s "$JWKS_CHECKPOINT"
            echo "$action passed"
        done
        exit 0 ;;
    jvm) platform="-p jvm" ;;
    all) platform="" ;;
    *) echo "Use stage, restart, jvm or all" >&2; exit 2 ;;
esac
for module in kmp-jwt http-jwt; do
    ./kotlin test -m "$module" $platform >"$module.log" 2>&1 || { tail -50 "$module.log"; exit 1; }
    echo "$module passed"
done
./kotlin build -m http-jwt -p wasmWasi >wasi.log 2>&1 || { tail -50 wasi.log; exit 1; }
echo "http-jwt compiled for wasmWasi"
