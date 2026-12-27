#!/bin/sh
# Compile the real example API and its existing generated Parts/Cases in a private project.
set -eu
cd "$(dirname "$0")/../.."
mkdir -p build
work=$(mktemp -d "$PWD/build/typed-examples.XXXXXX")
echo "Probe and generated files in $work"
cp -R kotlin http http-json-schema http-openapi http-ksp "$work/"
mkdir -p "$work/probe/src" "$work/probe/test"
cp example/src/Api.kt "$work/probe/src/"
cp experiments/openapi-examples/*.kt "$work/probe/test/"
cat > "$work/probe/module.yaml" <<'YAML'
product: jvm/lib
dependencies:
  - ../http-openapi
test-dependencies:
  - org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0
settings:
  kotlin:
    version: 2.5.0
    freeCompilerArgs: ["-XXLanguage:+CollectionLiterals", "-Xname-based-destructuring=complete", "-XXLanguage:+CompanionBlocks"]
    serialization: enabled
    ksp:
      processors:
        - ../http-ksp
YAML
(
  cd "$work"
  for file in http/module.yaml http-json-schema/module.yaml http-openapi/module.yaml; do
    sed '/^plugins:/,$d' "$file" > "$file.tmp"
    mv "$file.tmp" "$file"
  done
  printf 'modules:\n  - http\n  - http-json-schema\n  - http-ksp\n  - http-openapi\n  - probe\n' > project.yaml
  EXAMPLES_DIR="$work" ./kotlin test -m probe -p jvm > test.log 2>&1 || { tail -65 test.log; exit 1; }
  tail -14 test.log
)
