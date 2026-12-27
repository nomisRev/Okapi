#!/bin/sh
# Use a private two-module build. Leave the user's modules and the running build alone.
set -eu
here="$(cd "$(dirname "$0")" && pwd)"
cd "$here/../.."
work="$(mktemp -d "${TMPDIR:-/tmp}/typed-derive.XXXXXX")"
echo "Isolated project in $work"
cp -R kotlin http http-openapi "$work/"
(
    cd "$work"
    for file in http/module.yaml http-openapi/module.yaml; do
        sed '/^plugins:/,$d' "$file" > "$file.tmp"
        mv "$file.tmp" "$file"
    done
    printf 'modules:\n  - http\n  - http-openapi\n' > project.yaml
    mkdir -p http-openapi/test@jvm
    sed "s|PROBE_OUTPUT|$work|g" "$here/DerivationTest.kt" > http-openapi/test@jvm/DerivationTest.kt
    ./kotlin test -m http-openapi -p jvm > initial.log 2>&1 || { tail -60 initial.log; exit 1; }
    cp evidence.txt baseline.txt
    cat baseline.txt
    patch -p1 < "$here/library.patch"
    sed "s|PROBE_OUTPUT|$work|g" "$here/WireTest.kt" > http-openapi/test@jvm/WireTest.kt
    ./kotlin test -m http-openapi -p jvm > patched.log 2>&1 || { tail -60 patched.log; exit 1; }
    tail -14 patched.log
)
uv run --no-project --with jsonschema==4.25.1 python experiments/openapi-derivation/check.py "$work"
