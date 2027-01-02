# CryptoKit provider: verifying a malformed ECDSA signature ends the process

Draft for https://github.com/whyoleg/cryptography-kotlin. Not filed.

## Summary

With the CryptoKit provider, `tryVerifySignature` and `verifySignature` of an ECDSA public key end the process when
the signature cannot be parsed:

- `ECDSA.SignatureFormat.RAW`: a signature whose size is not twice the size of the curve's order;
- `ECDSA.SignatureFormat.DER`: bytes that are not a DER signature.

The Swift side parses the signature with `try!`, so the error that CryptoKit reports becomes a trap (`SIGTRAP`,
exit code 133). Kotlin code cannot catch it: `runCatching` around the call does not help.

`cryptography-provider-optimal` brings the CryptoKit provider on Apple targets, and `CryptographyProvider.Default`
then verifies ECDSA with it. So this is what an application gets by default on macOS and iOS.

A signature is usually input from someone else, for example the third part of a JWT signed with ES256. One request
with a signature of the wrong size ends a server process on macOS. The Swift code is shared by all Apple targets, so I
expect the same for an iOS app that verifies a token. I ran only macOS.

## Versions

- cryptography-kotlin 0.6.0, and the same code is on `main` at `f3fca54` (2026-12-10)
- Kotlin 2.5.0, target `macosArm64`
- macOS 27.2.1, Xcode 27.2, Apple M4 Max

## Reproducer

The code is in [`verify/src/verify.kt`](verify/src/verify.kt):

```kotlin
fun verifyCutSignature(name: String, provider: CryptographyProvider, format: ECDSA.SignatureFormat) {
    val data = "data".encodeToByteArray()
    val keys = provider.get(ECDSA).keyPairGenerator(EC.Curve.P256).generateKeyBlocking()
    val signature = keys.privateKey.signatureGenerator(SHA256, format).generateSignatureBlocking(data)
    val verifier = keys.publicKey.signatureVerifier(SHA256, format)

    println("$name, $format, its own signature of ${signature.size} bytes: " + verifier.tryVerifySignatureBlocking(data, signature))

    val cut = signature.copyOf(signature.size - 1)
    println("$name, $format, the same signature without its last byte: " + runCatching { verifier.tryVerifySignatureBlocking(data, cut) })
}
```

[`on-macos/src/main.kt`](on-macos/src/main.kt) calls it with `CryptographyProvider.Apple` and then with
`CryptographyProvider.CryptoKit`. [`on-jvm/src/main.kt`](on-jvm/src/main.kt) calls it with `CryptographyProvider.JDK`.

The build files are those of Kotlin Toolchain 0.15.0. The three Kotlin files need nothing but `cryptography-core` and
the providers they name, so they can be copied into a Gradle project as they are.

```sh
./kotlin run -m on-macos           # RAW
./kotlin run -m on-macos -- der    # DER
./kotlin run -m on-jvm             # both formats with the JDK provider
```

## What happens

`./kotlin run -m on-macos`:

```
Apple, RAW, its own signature of 64 bytes: true
Apple, RAW, the same signature without its last byte: Failure(kotlin.IllegalStateException: Expected signature size 64, received: 63)
CryptoKit, RAW, its own signature of 64 bytes: true
DwcCryptoKitInterop/DwcEcdsa.swift:130: Fatal error: 'try!' expression unexpectedly raised an error: CryptoKit.CryptoKitError.incorrectParameterSize

ERROR: Task ':on-macos:runMacosArm64Debug' failed: Process failed with exit code 133 (terminated by signal 5)
```

`./kotlin run -m on-macos -- der`:

```
Apple, DER, its own signature of 72 bytes: true
Apple, DER, the same signature without its last byte: Success(false)
CryptoKit, DER, its own signature of 71 bytes: true
DwcCryptoKitInterop/DwcEcdsa.swift:108: Fatal error: 'try!' expression unexpectedly raised an error: CryptoKit.CryptoKitASN1Error.truncatedASN1Field

ERROR: Task ':on-macos:runMacosArm64Debug' failed: Process failed with exit code 133 (terminated by signal 5)
```

In both runs `The end of main.` is not printed.

## What I expected

`false`. The documentation of `tryVerifySignature` says: "Returns `true` if the signature is valid, `false` otherwise."
An exception would also be something a caller can handle. The end of the process is not.

## Where it comes from

`cryptography-providers/cryptokit/swift/Sources/DwcCryptoKitInterop/DwcEcdsa.swift`, the same lines at 0.6.0 and on
`main`:

| Function | Lines | Expression |
|---|---|---|
| `verifyDer` | 108, 114, 120 | `try! P256.Signing.ECDSASignature(derRepresentation: signature)`, and the same for P384 and P521 |
| `verifyRaw` | 130, 136, 142 | `try! P256.Signing.ECDSASignature(rawRepresentation: signature)`, and the same for P384 and P521 |

These six are the only `try!` in the Swift sources of the provider. Nothing checks the size of the signature before
them: `EcdsaVerifyFunction.tryVerify` in `CryptoKitEcdsa.kt` hands the bytes over as they are.

A sketch of a change, for each of the six:

```swift
guard let parsed = try? P256.Signing.ECDSASignature(rawRepresentation: signature) else { return false }
return (key as! P256.Signing.PublicKey).isValidSignature(parsed, for: digest.digest)
```

## The same call with the other providers

This is a second, smaller point. `tryVerifySignature` has three different results for a signature that is cut short,
and only one of them is the documented `false`:

| Provider | RAW, one byte short | DER, one byte short |
|---|---|---|
| CryptoKit | the process ends | the process ends |
| Apple | throws `IllegalStateException: Expected signature size 64, received: 63` | `false` |
| JDK (Java 25.0.5) | throws `IllegalStateException: Expected signature size 64, received: 63` | throws `java.security.SignatureException: Invalid encoding for signature` |

The `IllegalStateException` comes from the `check` in `convertDssRawSignatureToDer`
(`cryptography-providers/base/src/commonMain/kotlin/algorithms/BaseDss.kt`, line 40 on `main`).

## Not checked

- The OpenSSL3 and WebCrypto providers.
- iOS, tvOS and watchOS. The Swift code is the same for all Apple targets, and only `macosArm64` was run.
- P-384 and P-521. They have the same `try!` and were not run.
- Whether it is already reported: a keyword search of the issue tracker on 2026-12-19 found nothing. The words were
  `incorrectParameterSize`, `Fatal error`, `crash ECDSA`, `tryVerify` and `CryptoKit ECDSA`. I did not read every issue.
