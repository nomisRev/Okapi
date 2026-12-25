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

## JVM and native dependencies

[Brotli4j 1.24.0](https://github.com/hyperxpro/Brotli4j/tree/v1.24.0) owns the
encoder. `brotli()` checks availability when configuring the application and
defaults to quality 4 as a starting point for dynamic responses. A caller can
choose 0 through 11, or -1 for the encoder default. The shared JVM
`streamCoding` adapter bounds the size of writes, flushes each slice and
closes the native encoder. [BrotliTest](../http-compression-brotli/test/BrotliTest.kt)
decodes these streams with the pure Java decoder `org.brotli:dec`.

The Toolchain resolved `native-osx-aarch64` automatically on this Mac.
When building on one host for another, include the Brotli4j native artifact for
the deployment OS and CPU. Keep these dependencies in this optional JVM module.

[Kompressor](https://github.com/ensody/Kompressor) has both JVM and Kotlin/Native
artifacts. Its [SliceTransform](https://github.com/ensody/Kompressor/blob/main/kompressor-core/src/commonMain/kotlin/com/ensody/kompressor/core/SliceTransform.kt)
provides a finish flag. The [native encoder](https://github.com/ensody/Kompressor/blob/main/kompressor-brotli--nativelib/src/nativeMain/kotlin/com/ensody/kompressor/brotli/BrotliCompressor.native.kt)
uses process and finish operations and a cleaner. We need an explicit flush for
a reader waiting on the first chunk and an explicit close on cancellation.
Wasm/JS and Kotlin/Native need other bindings for those guarantees.
