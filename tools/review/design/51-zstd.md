# 51. Zstandard response compression

Offer `compression(zstd(), gzip())` from an optional `http-compression-zstd`
module. Keep the existing negotiation in `http`. Select the codec by its support
for streaming and the HTTP window limit. Check the published Kotlin targets
before committing to a JVM dependency.

An HTTP `zstd` stream uses Zstandard frames (RFC 8878, 7.2), each with an
8 MiB maximum window (RFC 9659, 3). Verify a response larger than the window,
a slow or cancelled source, empty input and a fresh encoder per collection.
Check the wire bytes with an independent decoder.

## JVM implementation

```kotlin
val public = routes(home).with(compression(zstd(), gzip()))
```

[Zstd.kt](../../../compression/http-compression-zstd/src@jvm/Zstd.kt) uses
[zstd-jni](https://github.com/luben/zstd-jni) with its default compression level,
an explicit 23-bit window and one frame per response. Flush keeps the frame open.
The shared JVM encoder closes the native stream on completion or cancellation.
The runtime needs a native library for the host, bundled by zstd-jni for supported
JVM platforms. Only applications adding this module take that dependency.

[ZstdTest](../../../compression/http-compression-zstd/test@jvm/ZstdTest.kt) uses Aircompressor only
in tests, independently decoding the bytes emitted by zstd-jni.

## macOS Arm64 and Wasm/JS

[The native encoder](../../../compression/http-compression-zstd/src@macosArm64/Zstd.kt) uses
[local Kotlin/Native bindings](../../../compression/http-compression-zstd/cinterop@macosArm64/zstd.def)
generated from the upstream 1.6.0 headers. Upgrade the headers and the NativeBuilds
libzstd library together. Run the [native round trip](../../../compression/http-compression-zstd/test@macosArm64/ZstdTest.kt)
on upgrades. We need direct control over the Zstandard window and the flush
operation, and release the context even when collection stops early.

On Node and Deno [node:zlib](https://nodejs.org/api/zlib.html) offers
`createZstdCompress` and `ZSTD_c_windowLog`. The generic CompressionStream API
cannot set this window. See [platform differences](46-compression.md).
