#!/bin/sh
# Apply only to an isolated copy. The public stream API remains unchanged.
set -eu
cd "$(dirname "$0")/../.."
mkdir -p build
work=$(mktemp -d "$PWD/build/frames.XXXXXX")
echo "Examples in $work"
probe="$PWD/experiments/synchronous-frames"
git archive caabc55 kotlin http http-json-schema http-openapi | tar -x -C "$work"
(
    cd "$work"
    git apply --no-index "$probe/framing.patch"
    cp "$probe/Frames.kt" http/src/
    cp "$probe/FramesTest.kt" http-openapi/test@jvm/
    for file in http/module.yaml http-json-schema/module.yaml http-openapi/module.yaml; do
        sed '/^plugins:/,$d' "$file" > "$file.tmp"
        mv "$file.tmp" "$file"
    done
    printf 'modules:\n  - http\n  - http-json-schema\n  - http-openapi\n' > project.yaml
    FRAMES_DIR="$work" ./kotlin test -p jvm > test.log 2>&1 || {
        tail -55 test.log
        exit 1
    }
    awk '/tests successful/ {print}' test.log
)
revision=469c2b2bf5ed88e0cdf1e48975b93a87c710d229
schema="build/asyncapi-$revision.json"
if [ ! -s "$schema" ]; then
    curl -fsSL --retry 3 "https://raw.githubusercontent.com/asyncapi/spec-json-schemas/$revision/schemas/3.0.0.json" -o "$work/schema.json"
    mv "$work/schema.json" "$schema"
fi
uv run --no-project --with jsonschema==4.25.1 python "$probe/check.py" "$work" "$schema"
