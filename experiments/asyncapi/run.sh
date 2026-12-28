#!/bin/sh
set -eu
cd "$(dirname "$0")/../.."
probe="$PWD/experiments/asyncapi"
tools="$PWD/build/asyncapi-probe"
mkdir -p "$tools"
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
revision=469c2b2bf5ed88e0cdf1e48975b93a87c710d229
if [ ! -s "$tools/schema.json" ]; then
    curl -fsSL --retry 3 "https://raw.githubusercontent.com/asyncapi/spec-json-schemas/$revision/schemas/3.1.0.json" -o "$work/schema.json"
    mv "$work/schema.json" "$tools/schema.json"
fi
if [ ! -d "$tools/node_modules/@asyncapi/parser" ]; then
    npm install --prefix "$tools" --no-audit --no-fund --ignore-scripts @asyncapi/parser@3.6.6
fi
node "$probe/parse.cjs" "$work"
uv run --no-project --with jsonschema==4.25.1 python "$probe/check.py" "$work" "$tools/schema.json"
