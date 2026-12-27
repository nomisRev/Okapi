# Serve a protected WASI endpoint

Extract this ZIP into a new directory. You need Python 3.9+, curl, and Node
for the sample tokens. Choose Kotlin Toolchain or Gradle. Both builds use
the same source and local repository, and download third-party dependencies
and pinned Wasm tools. The crypto backend is precompiled. No Rust installation
is needed in this project.

[package.py](package.py) runs `do packageWasi` with the bundled Maven
repository and private caches in `.example-home`. The [application](app/src/Main.kt)
uses a [public JWK supplied by the host](app/src/TrustedKey.kt). Use
`node tokens.mjs RS256` in place of `node tokens.mjs` below for a 2048-bit
RSA example. The default is ES256 with P-256. Each run of
[tokens.mjs](tokens.mjs) generates a fresh key pair and signs tokens for this
local example. The private key stays in the Node process. Only send these
disposable credentials over loopback. Use TLS for deployed applications.

With Gradle 9.8.1 and JDK 21 or 25, replace `python3 package.py` below with
`gradle -Pcrypto=true packageWasiCrypto` and use `gradle-crypto-consumer.wasm`
in place of `app.wasm`. Set `-Ppython=python` on Windows.

On macOS or Linux run

```sh
python3 package.py
node tokens.mjs > build/tokens.json
export VERIFY_JWK=$(node -p "JSON.stringify(require('./build/tokens.json').jwk)")
build/wasi-http/wasmtime serve --env VERIFY_JWK --addr 127.0.0.1:8080 -S cli -W gc,exceptions,function-references build/wasi-http/app.wasm
```

In PowerShell on Windows x64 run

```powershell
python package.py
node tokens.mjs | Set-Content -Encoding ascii build/tokens.json
$env:VERIFY_JWK = node -p "JSON.stringify(require('./build/tokens.json').jwk)"
.\build\wasi-http\wasmtime.exe serve --env VERIFY_JWK --addr 127.0.0.1:8080 -S cli -W 'gc,exceptions,function-references' build/wasi-http/app.wasm
```

From a second terminal in the same directory, try a request without a token
and then one with the `profile` scope. Expect a 401 with a Bearer challenge
and then a 200 with the subject `ada`.

```sh
curl -i http://127.0.0.1:8080/me
token=$(node -p "require('./build/tokens.json').access.valid")
curl -i -H "Authorization: Bearer $token" http://127.0.0.1:8080/me
```

In PowerShell use

```powershell
curl.exe -i http://127.0.0.1:8080/me
$token = node -p "require('./build/tokens.json').access.valid"
curl.exe -i -H "Authorization: Bearer $token" http://127.0.0.1:8080/me
```

The tokens expire after ten minutes. To refresh them, stop the server,
generate a new set of tokens and start the server with the new public key.
