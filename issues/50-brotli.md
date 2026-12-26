# 50. Brotli as an optional response coding

```kotlin
val public = routes(home).with(compression(brotli(), gzip()))
```

Keep negotiation in [the common middleware](46-compression.md). The optional
`http-compression-brotli` module supplies `br` (RFC 7932 and the
[IANA HTTP content coding registry](https://www.iana.org/assignments/http-parameters/#content-coding)).
Open one encoder per collection, flush each nonempty input chunk and finish even
an empty stream. Release the encoder on cancellation or failure. Test streaming
without waiting for EOF and decode the result with an independent implementation.

## JVM

[Brotli4j 1.24.0](https://github.com/hyperxpro/Brotli4j/tree/v1.24.0) owns the
encoder. `brotli()` checks availability when configuring the application and
defaults to quality 4 as a starting point for dynamic responses. A caller can
choose 0 through 11, or -1 for the encoder default. The shared JVM
`streamCoding` adapter bounds the size of writes, flushes each slice and
closes the native encoder. [BrotliTest](../http-compression-brotli/test@jvm/BrotliTest.kt)
decodes these streams with the pure Java decoder `org.brotli:dec`.

The Toolchain resolved `native-osx-aarch64` automatically on this Mac.
When building on one host for another, include the Brotli4j native artifact for
the deployment OS and CPU. Keep these dependencies in this optional module's JVM source set.

## macOS Arm64 and Wasm/JS

[The native encoder](../http-compression-brotli/src@macosArm64/Brotli.kt) uses the
C bindings published with [Kompressor 0.5.0](https://github.com/ensody/Kompressor)
and the pinned NativeBuilds libbrotli libraries. The bindings are in an internal
package, so check the [native round trip](../http-compression-brotli/test@macosArm64/BrotliTest.kt)
on upgrades. Calling the [Brotli API](https://www.brotli.org/encode.html)
directly lets us flush every slice and destroy the state on cancellation.

On Node and Deno use `brotli()` with [node:zlib](https://nodejs.org/api/zlib.html).
For other hosts `brotli(quality = -1)` requests the host's default quality
through CompressionStream when it supports Brotli. See [platform differences](46-compression.md).
