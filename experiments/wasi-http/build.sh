#!/bin/sh
# Build the component without adding generated WIT sources to the main project.
set -eu
cd "$(dirname "$0")/../.."
root=$PWD
src=$root/experiments/wasi-http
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
    tar -xf wasmtime.tar.xz --strip-components=1 wasmtime-v52.0.1-aarch64-macos/wasmtime
    tar -xf wasm-tools.tar.gz --strip-components=1 wasm-tools-1.264.0-aarch64-macos/wasm-tools
    export PATH="$work:$PATH"
fi

download reactor.wasm https://github.com/bytecodealliance/wasmtime/releases/download/v52.0.1/wasi_snapshot_preview1.reactor.wasm \
    9032d5cc47f31ddeeba5bea0ec40586e2757ff80a04c3e4f6deca95f7b93d57f
download bindgen.tar.gz https://codeload.github.com/Kotlin/wit-bindgen/tar.gz/2a4877c7a2c486700501b79b76fde0ad75aee4e2 \
    08629243e2d696c2ca3d5157ae3b49310daefe86c807ed07c5abe62268a0012c
download sample.tar.gz https://codeload.github.com/Kotlin/sample-wasi-http-kotlin/tar.gz/9fa5b53c74046a27f3f3e15e743832d2ba57dfb3 \
    349358837367d85ebfd600c1556202ef57168ce7929de6970789f6a32fa50191
mkdir -p bindgen wit project/experiments/wasi-http/src
tar -xf bindgen.tar.gz --strip-components=1 -C bindgen
tar -xf sample.tar.gz --strip-components=2 -C wit sample-wasi-http-kotlin-9fa5b53c74046a27f3f3e15e743832d2ba57dfb3/wit/deps
cp "$src/world.wit" wit/
crypto="$root/experiments/wasi-crypto"
mkdir -p wit/deps/crypto
cp "$crypto/backend/wit/crypto.wit" wit/deps/crypto/
cargo build --locked --release --target wasm32-wasip2 --target-dir "$work/rust" \
    --manifest-path "$crypto/backend/Cargo.toml"
(cd bindgen && cargo build --locked --no-default-features --features kotlin --bin wit-bindgen)

# Use the repository's actual http module, including its Dokka plugin.
[ -L project/http ] || ln -s "$root/http" project/http
[ -L project/tools ] || ln -s "$root/tools" project/tools
[ -L project/experiments/wasi-crypto ] || ln -s "$crypto" project/experiments/wasi-crypto
# Compile the same JWT sources with the experimental provider. Keep the
# published targets unchanged until the provider covers more algorithms.
mkdir -p project/kmp-jwt/src
cp "$root/kmp-jwt/src/"*.kt project/kmp-jwt/src/
sed -e 's/^    - wasmJs$/    - wasmWasi/' -e '/cryptography-provider-optimal/d' \
    "$root/kmp-jwt/module.yaml" >project/kmp-jwt/module.yaml
cat >project/project.yaml <<'YAML'
modules:
  - experiments/wasi-crypto
  - experiments/wasi-http
  - http
  - kmp-jwt
  - tools/dokka-analysis-patch
  - tools/dokka-mkdocs
plugins:
  - ./tools/dokka-mkdocs
YAML
app=project/experiments/wasi-http
cp "$src/module.yaml" "$app/"
cp "$src/src/"*.kt "$app/src/"
bindgen/target/debug/wit-bindgen kotlin --kotlin-imports 'impl.*' \
    --generate-cabi-realloc-export=false wit --out-dir="$app/src/bindings"
"$root/kotlin" build --project-dir "$work/project" -m wasi-http
core=project/build/artifacts/CompiledWebArtifact/wasi-httpwasmWasidebug/kotlin-output/wasi-http.wasm
wasm-tools component embed wit "$core" -o embedded.wasm
wasm-tools component new embedded.wasm --adapt wasi_snapshot_preview1=reactor.wasm -o http.wasm
wasm-tools compose http.wasm -d rust/wasm32-wasip2/release/crypto.wasm -o server.wasm
wasm-tools validate server.wasm
echo "$work/server.wasm"
