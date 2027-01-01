# 46. Response compression

Offer `routes(…).with(compression(gzip()))`. Negotiate once in common code (RFC 9110,
12.5.3), with a platform codec that works on a flow.
Keep an explicit identity preference, account for wildcards, and vary even an identity
response. Test negotiation independently of the compressor and inflate real bytes.

Start with an opt-in middleware for public content. Keep event streams prompt, leave
ranges and existing encodings alone, and remove stale byte metadata. Let an application
choose eligible responses. Leave request decoding and automatic client decoding for separate work.

## Use from common code

```kotlin
val public = routes(home, feed).with(compression(gzip()))
```

The first offered coding wins equal weights. No `Accept-Encoding` leaves the response
unchanged except for `Vary`. If identity and every offered coding are excluded, an
eligible response becomes a 406. The optional trailing predicate replaces the media
type selection. Keep secrets and reflected input out of the same compressed response.
See [CompressionTest](../../../http/test/CompressionTest.kt) and [GzipTest](../../../http/test@jvm/GzipTest.kt).

For a server offering all three codings, add the optional
[http-compression-brotli](50-brotli.md) and [http-compression-zstd](51-zstd.md)
modules. Each ships separately because each needs a platform library.

```kotlin
val site = routes(home).with(compression(brotli(), zstd(), gzip()))
```

This order prefers Brotli when the client gives all three equal weight. A client
can request Zstandard first with `Accept-Encoding: zstd, br;q=0.8, gzip;q=0.5`.
[chunkCoding](../../../http/src/ChunkCoding.kt) bounds input slices to 128 KiB.
On the JVM, macOS, Node and Deno each slice flushes before reading the next.

| Target | gzip | br | zstd |
|---|---|---|---|
| JVM | JDK | Brotli4j | zstd-jni |
| macOS Arm64 | System zlib | libbrotlienc | libzstd |
| Wasm/JS on Node or Deno | node:zlib | node:zlib | node:zlib with Zstandard |
| Other Wasm/JS hosts | CompressionStream | CompressionStream with Brotli and `quality = -1` | Unavailable |

On Node and Deno [webCoding](../../../http/src@web/Compression.kt) checks
`process.getBuiltinModule("node:zlib")` at middleware configuration. The
[live tests](../../../engines/live/http-fetch-live/src/Compression.kt) run with Node 22.22.2 and
Deno 2.9.6. No npm dependency is required for compression. Only offer the
codings the host can supply. An unsupported factory throws
`UnsupportedOperationException` before the application serves responses.

The [Compression Streams API](https://compression.spec.whatwg.org/) chooses when
to flush and may buffer input until the stream ends. Use this fallback for finite
responses. [GzipTest](../../../http/test@web/GzipTest.kt) runs in headless Chrome.
The zlib [macOS test](../../../http/test@macosArm64/GzipTest.kt) covers full output
buffers and empty input.

[Precompressed files](54-multiplatform-files.md) need no runtime encoder.
On [Workers](https://github.com/nomisRev/Okapi/blob/adcc0a34c0d49e0a268dba78e2db78fc8bd6ad5d/experiments/cloudflare-worker/README.md), the adapter recovers
the original client preferences from `request.cf.clientAcceptEncoding` when
the incoming field is the host's `br, gzip` replacement. An explicit service
binding override with a different value wins. Responses with a content coding
use `encodeBody: "manual"` so workerd sends the supplied bytes once. The local
Worker supports all three codecs through its Node compatibility layer. Check
the capabilities of the deployment before enabling a codec.
