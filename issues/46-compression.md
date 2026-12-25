# 46. Response compression

Offer `routes(…).with(compression(gzip()))`. Negotiate once in common code (RFC 9110,
12.5.3), with a platform codec that works on a flow. Start with the JDK's gzip.
Keep an explicit identity preference, account for wildcards, and vary even an identity
response. Test negotiation independently of the compressor and inflate real bytes.

Start with an opt-in middleware for public content. Keep event streams prompt, leave
ranges and existing encodings alone, and remove stale byte metadata. Let an application
choose eligible responses. Leave request decoding, automatic client decoding and
additional platform codecs for separate work.

## Use on the JVM

```kotlin
val public = routes(home, feed).with(compression(gzip()))
```

The first offered coding wins equal weights. No `Accept-Encoding` leaves the response
unchanged except for `Vary`. If identity and every offered coding are excluded, an
eligible response becomes a 406. The optional trailing predicate replaces the media
type selection. Keep secrets and reflected input out of the same compressed response.
See [CompressionTest](../http/test/CompressionTest.kt) and [GzipTest](../http/test@jvm/GzipTest.kt).

For a JVM server offering all three codings, add the optional
[http-compression-brotli](50-brotli.md) and [http-compression-zstd](51-zstd.md)
modules. Each ships separately because each needs a platform library.

```kotlin
val site = routes(home).with(compression(brotli(), zstd(), gzip()))
```

This order prefers Brotli when the client gives all three equal weight. A client
can request Zstandard first with `Accept-Encoding: zstd, br;q=0.8, gzip;q=0.5`.
The encoders work on demand and flush each slice of at most 128 KiB.
