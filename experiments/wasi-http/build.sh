#!/bin/sh
# Build the component without adding generated WIT sources to the main project.
set -eu
cd "$(dirname "$0")/../.."
root=$PWD
case "${1-}" in
    "") module=wasi-http; output=server ;;
    --tests) module=wasi-http-tests; output=tests ;;
    *) echo "usage: $0 [--tests]" >&2; exit 2 ;;
esac
src=$root/experiments/$module
work=$root/build/wasi-http
mkdir -p "$work"
cd "$work"

download() {
    if [ ! -f "$1" ]; then
        curl -fsSL --retry 2 "$2" -o "$1.part"
        echo "$3  $1.part" | shasum -a 256 -c -
        mv "$1.part" "$1"
    fi
    echo "$3  $1" | shasum -a 256 -c -
}

# Official release binaries for the development machine. Elsewhere use PATH.
if [ "$(uname -sm)" = "Darwin arm64" ]; then
    download wasmtime.tar.xz https://github.com/bytecodealliance/wasmtime/releases/download/v52.0.1/wasmtime-v52.0.1-aarch64-macos.tar.xz \
        3b4db97627b6f58737f9fda994a861a49a38044382eaf357625233361fa57ef3
    download wasm-tools.tar.gz https://github.com/bytecodealliance/wasm-tools/releases/download/v1.264.0/wasm-tools-1.264.0-aarch64-macos.tar.gz \
        d62e818727b3ee2d7c90835ab8cf6f0c5aea3eb14e02ea883dc8332b8ee6a3f1
    # Never overwrite the executable of a running contract host in place.
    bin=$(mktemp -d "$work/bin.XXXXXX")
    tar -xf wasmtime.tar.xz -C "$bin" --strip-components=1 wasmtime-v52.0.1-aarch64-macos/wasmtime
    tar -xf wasm-tools.tar.gz -C "$bin" --strip-components=1 wasm-tools-1.264.0-aarch64-macos/wasm-tools
    mv "$bin/wasmtime" "$bin/wasm-tools" "$work/"
    rmdir "$bin"
    export PATH="$work:$PATH"
fi

download reactor.wasm https://github.com/bytecodealliance/wasmtime/releases/download/v52.0.1/wasi_snapshot_preview1.reactor.wasm \
    9032d5cc47f31ddeeba5bea0ec40586e2757ff80a04c3e4f6deca95f7b93d57f
download bindgen.tar.gz https://codeload.github.com/Kotlin/wit-bindgen/tar.gz/2a4877c7a2c486700501b79b76fde0ad75aee4e2 \
    08629243e2d696c2ca3d5157ae3b49310daefe86c807ed07c5abe62268a0012c
download sample.tar.gz https://codeload.github.com/Kotlin/sample-wasi-http-kotlin/tar.gz/9fa5b53c74046a27f3f3e15e743832d2ba57dfb3 \
    349358837367d85ebfd600c1556202ef57168ce7929de6970789f6a32fa50191
mkdir -p bindgen
tar -xf bindgen.tar.gz --strip-components=1 -C bindgen
(cd bindgen && cargo build --locked --no-default-features --features kotlin --bin wit-bindgen)

# Each component has its own WIT world and generated bindings.
mkdir -p "$output"
cd "$output"
app=project/experiments/$module
mkdir -p wit "$app/src" project/wasi-bindings/src
tar -xf ../sample.tar.gz --strip-components=2 -C wit sample-wasi-http-kotlin-9fa5b53c74046a27f3f3e15e743832d2ba57dfb3/wit/deps
dependencies="http tools wasi-dispatcher http-wasi"
modules="experiments/$module http http-wasi kmp-jwt tools/dokka-analysis-patch tools/dokka-mkdocs wasi-bindings wasi-dispatcher"
if [ "$output" = tests ]; then
    sed '/typed-http:crypto/d' "$root/experiments/wasi-http/world.wit" >wit/world.wit
    # Toolchain resolves the native and JS test dependencies during import too.
    dependencies="$dependencies http-engine-tests http-jwt http-oauth kmp-jwt"
    modules="$modules http-engine-tests http-jwt http-oauth"
else
    cp "$src/world.wit" wit/
    crypto="$root/experiments/wasi-crypto"
    mkdir -p wit/deps/crypto
    cp "$crypto/backend/wit/crypto.wit" wit/deps/crypto/
    cargo build --locked --release --target wasm32-wasip2 --target-dir "$work/rust" \
        --manifest-path "$crypto/backend/Cargo.toml"
    dependencies="$dependencies experiments/wasi-crypto"
    modules="$modules experiments/wasi-crypto"
    # Compile JWT with the experimental provider only in the demo.
    mkdir -p project/kmp-jwt/src
    cp "$root/kmp-jwt/src/"*.kt project/kmp-jwt/src/
    sed -e 's/^    - wasmJs$/    - wasmWasi/' -e '/cryptography-provider-optimal/d' \
        "$root/kmp-jwt/module.yaml" >project/kmp-jwt/module.yaml
fi
for dependency in $dependencies; do
    [ -L "project/$dependency" ] || ln -s "$root/$dependency" "project/$dependency"
done
{
    echo modules:
    printf '  - %s\n' $modules | LC_ALL=C sort
    echo plugins:
    echo '  - ./tools/dokka-mkdocs'
} >project/project.yaml
cat >project/wasi-bindings/module.yaml <<'YAML'
product:
  type: kmp/lib
  platforms: [wasmWasi]

settings:
  kotlin:
    version: 2.5.0
YAML

# The pinned generator assumes the app and WIT imports share a module.
# Keep the resource constructors inside the binding module. Pass in the
# application's handler as the receiver of the generated ABI adapter.
bindings=project/wasi-bindings/src
../bindgen/target/debug/wit-bindgen kotlin --generate-cabi-realloc-export=false wit --out-dir="$bindings"
sed -e '/^@kotlin.wasm.WasmExport/d' \
    -e 's/^fun __wasm_export_handle(/fun IncomingHandler.invokeHandle(/' \
    -e 's/IncomingHandlerImpl.handle(/handle(/' \
    "$bindings/InternalServer.kt" >internal.kt
mv internal.kt "$bindings/InternalServer.kt"
cp "$src/module.yaml" "$app/"
cp "$src/src/"*.kt "$app/src/"
cat >"$app/src/Export.kt" <<'KOTLIN'
package impl

import bindings.invokeHandle

@OptIn(kotlin.wasm.ExperimentalWasmInterop::class)
@kotlin.wasm.WasmExport("wasi:http/incoming-handler@0.2.9#handle")
fun handle(request: Int, response: Int) = IncomingHandlerImpl.invokeHandle(request, response)
KOTLIN

"$root/kotlin" build --project-dir "$PWD/project" -m "$module"
core=project/build/artifacts/CompiledWebArtifact/${module}wasmWasidebug/kotlin-output/$module.wasm
wasm-tools component embed wit "$core" -o embedded.wasm
wasm-tools component new embedded.wasm --adapt wasi_snapshot_preview1=../reactor.wasm -o http.wasm
if [ "$output" = tests ]; then
    cp http.wasm ../tests.wasm
else
    wasm-tools compose http.wasm -d ../rust/wasm32-wasip2/release/crypto.wasm -o ../server.wasm
fi
wasm-tools validate "../$output.wasm"
echo "$work/$output.wasm"
