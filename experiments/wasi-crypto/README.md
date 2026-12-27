# WASI verification provider

[WasiCrypto](src/WasiCrypto.kt) implements the cryptography-kotlin 0.6.0
provider API for SHA-256 and ES256 verification. It accepts a public P-256
JWK and raw JWS signatures. Operations buffer at most 64 KiB of input.
Private keys, signing and other curves are unsupported.

The [WIT interface](backend/wit/crypto.wit) separates Kotlin key decoding
from the [RustCrypto backend](backend/src/lib.rs). The backend validates
the public point and delegates verification and hashing to `p256` and
`sha2`. The build generates the Kotlin imports in `bindings.crypto`
inside `wasi-crypto`. The HTTP bindings have no crypto dependency.
The [HTTP experiment](../wasi-http/README.md) composes both components
and installs the provider before creating the JWT verifier.
This keeps Rust and the provider opt-in out of the published libraries.

Run `python3 experiments/wasi-http/test.py -v` from the repository root.
Python checks the digest and Node signs the test tokens. Only the public
key crosses into Wasmtime.
