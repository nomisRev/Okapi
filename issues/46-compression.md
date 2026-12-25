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
