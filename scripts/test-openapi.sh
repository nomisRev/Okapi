#!/bin/sh
# Fetch the published schemas once. The normal Kotlin tests never require Python or a network.
set -eu
cd "$(dirname "$0")/.."
mkdir -p build
OPENAPI_CONFORMANCE_DIR=$(mktemp -d "$PWD/build/openapi-run.XXXXXX")
export OPENAPI_CONFORMANCE_DIR
echo "OpenAPI calls and schemas in $OPENAPI_CONFORMANCE_DIR"
./kotlin test -m http-api-description -p jvm
./kotlin test -m http-openapi -p jvm
./kotlin test -m example -p jvm --include-classes=example.OpenApiTest

schema() {
    target="build/openapi-$1.json"
    if [ ! -s "$target" ]; then
        curl -fsSL --retry 3 "https://spec.openapis.org/oas/3.2/$2" -o "$OPENAPI_CONFORMANCE_DIR/$1.json"
        mv "$OPENAPI_CONFORMANCE_DIR/$1.json" "$target"
    fi
}
schema 3.2-schema schema/2026-11-12
schema base schema-base/2026-11-12
schema dialect dialect/2026-02-26
schema meta meta/2026-02-26

uv run --no-project --with jsonschema==4.25.1 python scripts/check-openapi.py "$OPENAPI_CONFORMANCE_DIR"

if [ "${1:-}" = --viewers ]; then
    sh documentations/http-openapi/viewers/run.sh "$OPENAPI_CONFORMANCE_DIR/events.json"
    node documentations/http-openapi/viewers/examples.mjs "$OPENAPI_CONFORMANCE_DIR" --forms --streams
    OPENAPI_VIEWER_TEST="$PWD/documentations/http-openapi/viewers/grant.mjs" \
        ./kotlin test -m http-oidc-tests -p jvm --include-classes=http.oidc.tests.ViewerGrantTest
fi
