#!/bin/sh
# Apply only to an isolated copy. No changes to the library or its public API.
set -eu
cd "$(dirname "$0")/../.."
mkdir -p build
work=$(mktemp -d "$PWD/build/body-examples.XXXXXX")
echo "Examples in $work"
probe="$PWD/experiments/openapi-body-examples"
# Reproduce the original viewer comparison before form examples shipped.
git archive 8ba6ffb kotlin http http-json-schema http-openapi | tar -x -C "$work"
cd "$work"
git apply --no-index "$probe/projection.patch"
cp "$probe/BodyExamples.kt" http/src/
cp "$probe/BodyExamplesTest.kt" http-openapi/test@jvm/
for file in http/module.yaml http-json-schema/module.yaml http-openapi/module.yaml; do
    sed '/^plugins:/,$d' "$file" > "$file.tmp"
    mv "$file.tmp" "$file"
done
printf 'modules:\n  - http\n  - http-json-schema\n  - http-openapi\n' > project.yaml
EXAMPLES_DIR="$work" ./kotlin test -m http-openapi -p jvm --include-classes=http.openapi.BodyExamplesTest > test.log 2>&1 || {
    tail -55 test.log
    exit 1
}
tail -14 test.log
