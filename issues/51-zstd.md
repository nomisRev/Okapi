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

[Zstd.kt](../http-compression-zstd/src/Zstd.kt) uses
[zstd-jni](https://github.com/luben/zstd-jni) with its default compression level,
an explicit 23-bit window and one frame per response. Flush keeps the frame open.
The shared JVM encoder closes the native stream on completion or cancellation.
The runtime needs a native library for the host, bundled by zstd-jni for supported
JVM platforms. Only applications adding this module take that dependency.

[Kompressor](https://github.com/ensody/Kompressor) also publishes for Kotlin/Native.
Its [ZstdCompressor](https://github.com/ensody/Kompressor/blob/main/kompressor-zstd--nativelib/src/nonJsMain/kotlin/com/ensody/kompressor/zstd/Zstd.nonjs.kt)
takes a level and optional dictionary. The public
[SliceTransform](https://github.com/ensody/Kompressor/blob/main/kompressor-core/src/commonMain/kotlin/com/ensody/kompressor/core/SliceTransform.kt)
provides a finish flag. This API has no explicit window size control or flush
operation that leaves the frame open. Native and Wasm remain open.

[ZstdTest](../http-compression-zstd/test/ZstdTest.kt) uses Aircompressor only
in tests, independently decoding the bytes emitted by zstd-jni.
