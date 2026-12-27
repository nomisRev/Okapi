# WASI verification provider

[WasiCrypto](src/WasiCrypto.kt) implements the cryptography-kotlin 0.6.0
provider API for SHA-256 hashing and ES256 and RS256 verification. It accepts
public JWKs and raw JWS signatures. Hashing and verification buffer messages
up to 64 KiB. Private keys, signing, key generation and encryption are unsupported.

| Algorithm | Public key | Signature |
| --- | --- | --- |
| ES256 | EC on P-256 | 64 bytes, R followed by S |
| RS256 | RSA, 2048–8192 bits, odd exponent from 3 to 2³³−1 | PKCS#1 v1.5 with SHA-256, one octet per modulus octet |

The [RS256 decoder](src/Rs256.kt) accepts `n` and `e` as unpadded base64url
integers without leading zero octets ([RFC 7518, 6.3.1](https://www.rfc-editor.org/rfc/rfc7518.html#section-6.3.1)).
The upper bounds are RustCrypto's limits. The shared JWT parser permits
RSA keys up to 16384 bits. The [example](../experiments/wasi-http/src/TrustedKey.kt)
imports the configured public key before verifying any tokens.

The [WIT interface](backend/wit/crypto.wit) separates Kotlin key decoding
from the [RustCrypto backend](backend/src/lib.rs). The backend validates
the public key and delegates verification and hashing to `p256`, `rsa` and
`sha2`. The WIT interface is now `typed-http:crypto/operations@0.2.0`.
Regenerate the bindings and backend together or extract a fresh example.
The provider module compiles without Rust or generated code.
The [HTTP experiment](../experiments/wasi-http/README.md) generates the
Kotlin imports in `bindings.crypto` and composes the backend into its
component. The HTTP bindings have no crypto dependency.

The [Toolchain](../experiments/wasi-http-consumer/README.md#try-a-protected-endpoint)
and [Gradle](../experiments/wasi-gradle-consumer/README.md#opt-in-to-bearer-verification)
examples depend on `wasi-crypto`. Its [installer](../wasi-crypto/src/Install.kt)
connects the generated imports to the provider. Call it once per component
instance, before any use of `CryptographyProvider.Default`.

```kotlin
import http.wasi.crypto.installWasiCrypto

val provider = installWasiCrypto()
```

An application that generates its own bindings can wire them directly,
as in the [demo](../experiments/wasi-http/src/Crypto.kt).

```kotlin
import bindings.crypto.Operations
import http.wasi.crypto.WasiCrypto

val provider = WasiCrypto(
    Operations::sha256, Operations::validP256Key, Operations::verifyEs256,
    Operations::validRsaKey, Operations::verifyRs256,
).install()
```

Run `python3 experiments/wasi-http/test.py -v` from the repository root.
Python checks the digest and Node signs the test tokens. Only the public
key crosses into Wasmtime.
