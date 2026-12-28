#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
probe="$PWD/experiments/asyncapi"
mkdir -p build
work=$(mktemp -d "$PWD/build/asyncapi.XXXXXX")
echo "Documents in $work"
git archive 32796e7 kotlin http http-json-schema | tar -x -C "$work"
(
    cd "$work"
    cp "$probe/Socket.kt" http/src/
    mkdir -p http-json-schema/test@jvm
    cp "$probe/Projection.kt" "$probe/ProbeTest.kt" http-json-schema/test@jvm/
    for file in http/module.yaml http-json-schema/module.yaml; do
        sed '/^plugins:/,$d' "$file" > "$file.tmp"
        mv "$file.tmp" "$file"
    done
    printf 'modules:\n  - http\n  - http-json-schema\n' > project.yaml
    PROBE_DIR="$work" ./kotlin test -m http-json-schema -p jvm > test.log 2>&1 || {
        tail -65 test.log
        exit 1
    }
    tail -14 test.log
)
sh scripts/test-asyncapi.sh "$work"
