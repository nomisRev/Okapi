# WASI verification provider

[WasiCrypto](src/WasiCrypto.kt) implements the cryptography-kotlin 0.6.0
provider API for SHA-256 and ES256 verification. It accepts a public P-256
JWK and raw JWS signatures. Hashing and verification buffer messages up
to 64 KiB. The application bounds the JWK separately.
Private keys, signing and other curves are unsupported.

The [WIT interface](backend/wit/crypto.wit) separates Kotlin key decoding
from the [RustCrypto backend](backend/src/lib.rs). The backend validates
the public point and delegates verification and hashing to `p256` and
`sha2`. The provider module compiles without Rust or generated code.
The [HTTP experiment](../experiments/wasi-http/README.md) generates the
Kotlin imports in `bindings.crypto` and composes the backend into its
component. The HTTP bindings have no crypto dependency.

The application [installs its provider](../experiments/wasi-http/src/Crypto.kt)
once per component instance, before any use of `CryptographyProvider.Default`.

```kotlin
import bindings.crypto.Operations
import http.wasi.crypto.WasiCrypto

val provider = WasiCrypto(Operations::sha256, Operations::validP256Key, Operations::verifyEs256).install()
```

Run `python3 experiments/wasi-http/test.py -v` from the repository root.
Python checks the digest and Node signs the test tokens. Only the public
key crosses into Wasmtime.
