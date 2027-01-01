#!/bin/sh
# Run the same engine contracts with both Kotlin backends on each server runtime.
set -eu
cd "$(dirname "$0")/.."
./kotlin task :http-fetch-live-js:linkJs :http-fetch-live-wasm:buildWasmJsAppWasmJsDebug

run_live() {
    dir=$1
    app="$dir/$2.mjs"
    echo "Running $2"
    # JS links one directory per Kotlin module. WasmJS links the whole app together.
    cp http-fetch-live/peer.mjs "$dir/$3/"
    npm install --prefix "$dir" --no-save --ignore-scripts ws@8.23.4
    node http-fetch-live/signal.mjs "$app"
    if [ "$2" = http-fetch-live-js ]; then
        node --import ./http-fetch-live/node-io.mjs "$app"
        bun --no-install --preload ./http-fetch-live/node-io.mjs "$app"
    else
        node "$app"
        bun --no-install "$app"
    fi
    deno run --allow-net --allow-read "$app"
    deno run --node-modules-dir=manual --allow-sys --allow-env=NODE_USE_SYSTEM_CA,WS_NO_BUFFER_UTIL \
        --allow-net --allow-read "$app" --node-http2
}

run_live build/artifacts/CompiledWebArtifact/http-fetch-live-jsjsrelease/kotlin-output http-fetch-live-js kotlin_http_fetch_live
run_live build/tasks/_http-fetch-live-wasm_buildWasmJsAppWasmJsDebug http-fetch-live-wasm .
