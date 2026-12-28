#!/bin/sh
# With a directory, validate the compatible fixture from experiments/asyncapi.
set -eu
cd "$(dirname "$0")/.."
tools="$PWD/build/asyncapi-probe"
mkdir -p "$tools"
if [ "$#" -eq 0 ]; then
    work=$(mktemp -d "$PWD/build/asyncapi.XXXXXX")
    echo "Documents in $work"
    ASYNCAPI_CONFORMANCE_DIR="$work" ./kotlin test -m http-asyncapi -p jvm
else
    work=$1
fi
revision=469c2b2bf5ed88e0cdf1e48975b93a87c710d229
if [ ! -s "$tools/schema.json" ]; then
    curl -fsSL --retry 3 "https://raw.githubusercontent.com/asyncapi/spec-json-schemas/$revision/schemas/3.1.0.json" -o "$work/schema.json"
    mv "$work/schema.json" "$tools/schema.json"
fi
if [ ! -d "$tools/node_modules/@asyncapi/parser" ]; then
    npm install --prefix "$tools" --no-audit --no-fund --ignore-scripts @asyncapi/parser@3.6.6
fi
node "scripts/parse-asyncapi.cjs" "$work"
uv run --no-project --with jsonschema==4.25.1 python "scripts/check-asyncapi.py" "$work" "$tools/schema.json"
if [ "$#" -eq 0 ]; then
    uv run --no-project --python 3.13 --with jsonschema==4.25.1 --with cbor2==5.7.1 --with grpcio-tools==1.76.0 \
        python scripts/check-binary.py "$work" "$tools/schema.json"
fi
