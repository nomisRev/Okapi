#!/bin/sh
# Use the published bundles without installing their build dependencies.
set -eu
cd "$(dirname "$0")/../../.."
events=${1:?Pass the events.json path printed by the OpenAPI conformance run}
test -s "$events"
mkdir -p build/viewers
(
    cd build/viewers
    unpack() {
        mkdir -p "$1"
        archive=$(npm pack --silent --ignore-scripts "$2")
        tar -xzf "$archive" -C "$1" --strip-components=1
    }
    unpack scalar @scalar/api-reference@1.89.0
    unpack swagger swagger-ui-dist@5.36.0
    unpack redoc redoc@3.4.2
    unpack playwright playwright-core@1.66.1
)
node documentations/http-openapi/viewers/probe.mjs "$events"
