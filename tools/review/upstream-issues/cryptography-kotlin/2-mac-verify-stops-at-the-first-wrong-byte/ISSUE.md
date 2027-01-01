# MAC verification compares the tags with `contentEquals`

Draft for https://github.com/whyoleg/cryptography-kotlin. Not filed.

## Summary

`tryVerifySignature` of an HMAC key (and of an AES-CMAC key) computes the tag and compares it to the given one with
`ByteArray.contentEquals`. That comparison stops at the first byte that differs, so the time of a failed verification
says how many leading bytes of a guessed tag were right. The usual way to compare a MAC is one that reads every byte
whatever the content: `MessageDigest.isEqual` on the JVM, `HMAC.isValidAuthenticationCode` in CryptoKit,
`CRYPTO_memcmp` in OpenSSL.

This is hardening, and the measured difference is small. It is 21 to 34 ns for a tag of 64 bytes with the two Apple
providers, and between 0 and 4 ns with the JDK provider. I have no attack to show.

The topic is known in the repository. The description of pull request #121 (closed without merge, 2025-09-07) lists
"Add constant-time equals for MAC/CMAC/HMAC verifiers" as a follow-up. I found no issue that tracks it.

## Versions

- cryptography-kotlin 0.6.0, and the same code is on `main` at `f3fca54` (2026-12-10)
- Kotlin 2.5.0, targets `jvm` (Java 25.0.5, aarch64) and `macosArm64` (release build)
- macOS 27.2.1, Apple M4 Max

## Where it is

The same line in four providers, at the same line numbers at 0.6.0 and on `main`:

```kotlin
override fun tryVerify(signature: ByteArray, startIndex: Int, endIndex: Int): Boolean {
    checkBounds(signature.size, startIndex, endIndex)
    return signToByteArray().contentEquals(signature.copyOfRange(startIndex, endIndex))
}
```

| Provider | File | Line | Used by |
|---|---|---|---|
| JDK | `cryptography-providers/jdk/src/jvmMain/kotlin/operations/JdkMacSignature.kt` | 49 | HMAC, AES-CMAC |
| Apple | `cryptography-providers/apple/src/commonMain/kotlin/algorithms/CCHmac.kt` | 112 | HMAC |
| CryptoKit | `cryptography-providers/cryptokit/src/commonMain/kotlin/algorithms/CryptoKitHmac.kt` | 107 | HMAC |
| OpenSSL3 | `cryptography-providers/openssl3/api/src/commonMain/kotlin/operations/EvpMac.kt` | 82 | HMAC, AES-CMAC |

On the JVM `contentEquals` is `java.util.Arrays.equals(byte[], byte[])`. The WebCrypto provider is not in the table:
it hands the verification to `crypto.subtle.verify` (`WebCryptoSignatureVerifier.kt`).

## Reproducer

[`measure/src/measure.kt`](measure/src/measure.kt) times `tryVerifySignatureBlocking` of an HMAC-SHA512 key for three
wrong tags:

- one that is wrong in its first byte;
- a second one that is wrong in its first byte, as a control: the difference between these two is the noise;
- one that is wrong only in its last byte.

It runs 400 rounds of 20,000 calls for each tag, changes the order of the three every round, and prints the median
time of a call. [`on-jvm/src/main.kt`](on-jvm/src/main.kt) runs it with `CryptographyProvider.JDK`, and
[`on-macos/src/main.kt`](on-macos/src/main.kt) with `CryptographyProvider.Apple` and `CryptographyProvider.CryptoKit`.

The build files are those of Kotlin Toolchain 0.15.0. The three Kotlin files need nothing but `cryptography-core` and
the providers they name.

```sh
./kotlin run -m on-macos -v release
./kotlin run -m on-jvm
```

## What it prints

`./kotlin run -m on-macos -v release`, the first of three runs:

```
Apple, HMAC-SHA512, a tag of 64 bytes, median of 400 rounds of 20000 calls, in ns per call:
  wrong in the first byte            1223.86
  wrong in the first byte, control   1221.15
  wrong in the last byte             1255.32
  last - first                       31.45
  control - first                    -2.71
CryptoKit, HMAC-SHA512, a tag of 64 bytes, median of 400 rounds of 20000 calls, in ns per call:
  wrong in the first byte            3201.34
  wrong in the first byte, control   3202.78
  wrong in the last byte             3229.67
  last - first                       28.32
  control - first                    1.43
```

`./kotlin run -m on-jvm`, the fourth of five runs:

```
Java 25.0.5, aarch64
JDK, HMAC-SHA512, a tag of 64 bytes, median of 400 rounds of 20000 calls, in ns per call:
  wrong in the first byte            379.09
  wrong in the first byte, control   379.09
  wrong in the last byte             382.66
  last - first                       3.56
  control - first                    0.0
```

All runs, in ns:

| Provider | `last - first` | `control - first` |
|---|---|---|
| Apple | 31.45, 29.93, 34.19 | -2.71, 1.35, -0.58 |
| CryptoKit | 28.32, 21.23, 25.21 | 1.43, 0.31, -1.32 |
| JDK | 3.14, 3.24, -0.44, 3.56, 2.35 | -0.38, -0.03, -0.45, 0.0, -0.1 |

With the two Apple providers the tag that is wrong in its last byte takes 21 to 34 ns longer in every run, and the
control stays within 3 ns. That is 0.3 to 0.5 ns for each byte that is right.

With the JDK provider four runs show 2 to 4 ns and one shows nothing. `Arrays.equals` compares several bytes in one
step, which fits a difference that small. I would not call the JDK result established.

## What I expected

A comparison whose time does not depend on where the tags differ. For example one function in
`cryptography-provider-base` for the four providers:

```kotlin
internal fun ByteArray.constantTimeEquals(other: ByteArray): Boolean {
    if (size != other.size) return false
    var difference = 0
    for (index in indices) difference = difference or (this[index].toInt() xor other[index].toInt())
    return difference == 0
}
```

On the JVM `java.security.MessageDigest.isEqual(a, b)` does the same.

## How much it matters

Little in practice, and I would report it as hardening. A caller of `tryVerifySignature` who can time many failed
verifications learns a tag byte by byte only if they can resolve a fraction of a nanosecond per byte, through
everything else a request does. As far as I know, the remote timing attacks in the literature resolve differences of
about 100 ns and more. I did not look this up again for this draft. The reason to change it is that a MAC comparison
that stops early is what an audit flags (CWE-208, observable timing discrepancy), and the change is one line for each
provider.

## Not checked

- The OpenSSL3 provider was read, not run.
- Linux, Windows and iOS.
- No measurement over a network, and no attempt to recover a tag.
- The numbers are from one machine, with other programs running on it.
