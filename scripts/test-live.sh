#!/bin/sh
# Exercise the same WasmJS application on all three server runtimes.
set -eu
cd "$(dirname "$0")/.."
./kotlin build -m http-fetch-live
dir=build/tasks/_http-fetch-live_buildWasmJsAppWasmJsDebug
npm install --prefix "$dir" --no-save --ignore-scripts ws@8.23.4
app="$dir/http-fetch-live.mjs"
node "$app"
bun --no-install "$app"
deno run --allow-net --allow-read "$app"
deno run --node-modules-dir=manual --allow-sys --allow-env=NODE_USE_SYSTEM_CA,WS_NO_BUFFER_UTIL \
    --allow-net --allow-read "$app" --node-http2
