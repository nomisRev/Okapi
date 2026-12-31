# 66. Request body limits

**Open.** A shop accepts 8 KiB of text to rename a product and 25 MB to import a
catalogue. Tomorrow someone adds a streaming import. How can the shop keep the
25 MB ceiling on every route, even when the new import has no limit of its own?
What happens if the handler reads the first record and returns success?

## What already works?

* [Body.limit](../http/src/Format.kt) replaces the 1 MiB server default for
  buffered reads. [Content.whole](../http/src/Message.kt) checks a known length
  before collecting and counts incoming bytes anyway. A declared limit also
  applies when the client reads that body.
* [stream().byteSize(max = …)](../http/src/Stream.kt) validates bytes as the flow
  runs. Counting records or bounding one line still allows arbitrarily many
  small records. A handler can leave the rest unread.
* [multipartStream().limit(…)](../docs/forms.md#configure-multipart-limits)
  includes framing and unknown parts. [The route](../http/src/Readings.kt)
  finishes constrained multipart input before success. Keep the independent
  limits on fields, section headers, padding and part count.

[Axum](https://docs.rs/axum/latest/axum/extract/struct.DefaultBodyLimit.html)
gives extractors built on `Bytes` a 2 MiB default. In the local Axum checkout,
[`RequestExt.with_limited_body`](https://github.com/tokio-rs/axum/blob/b04b2988591c79793d964ebdac2b50e88eccc648/axum-core/src/ext_traits/request.rs#L316-L332)
looks up a request extension and wraps the body only when called. A custom
reader can skip that step, just as a raw handler here can skip `receiver()`.
[Tower HTTP](https://docs.rs/tower-http/latest/tower_http/limit/index.html)
offers a separate layer that answers 413 for a known excess and reports a read
error for an oversized stream. Try the same split here.

## Where to count

Proposed server API in common Kotlin, with example values only.

```kotlin
val renameBody = text().limit(8_192)
val shop = routes(rename, importCatalogue).with(requestBodyLimit(25_000_000))
```

Keep today's defaults. Allow the same middleware on a group via `around`.
The smallest applicable ceiling wins. Raising the shop ceiling leaves the
buffered default intact. Installing a lower one never changes client writes.
A middleware around all routes can reject a known excess before routing or
authentication. Move the check into the authenticated input reader where refusal
order matters. Keep CORS and access logging outside the check.

Check `Content.Bytes` and the engine's known stream length immediately. Leave
HTTP framing to the engine. Wrap unknown and accepted streams once, before
framing into records. Start each request with a nonnegative `Long` allowance.
If a chunk exceeds the remaining bytes, refuse before forwarding it. Otherwise
subtract its size. Zero accepts empty content. Count content after transfer
framing, including multipart delimiters. If request decompression is added,
bound encoded input and expanded output separately. A length for one cannot
predict the other.

A middleware can bound bytes delivered to readers while preserving backpressure.
It cannot prove that an unread suffix would fit. Propose that guarantee only
for endpoints that explicitly require complete input. Extend the multipart
finish check there, remembering any overflow even if the handler catches it.
Draining by default would delay early answers and could hang on an endless
producer. Buffering every upload before dispatch would lose streaming.
For imports, stage changes and publish only after successful collection.
A late refusal cannot undo writes.

## Who answers?

Use [413 Content Too Large](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.14).
Omit `Retry-After` for a fixed ceiling. Route read failures should use the existing
`Problem(In.Body, …)` and `malformed` mapping. For an early middleware answer,
accept a refusal function using [Output.response](../http/src/Middleware.kt)
with the request's `Accept`. Declare the same 413 case for the typed client and
[OpenAPI](../docs/openapi.md#responses-and-credentials). An undeclared status
can give `UnexpectedStatus`. A proxy's HTML 413 can also fail a declared JSON decoder.

Stop collecting on overflow. Propagate caller cancellation, disconnects and
handler failures unchanged. After response commitment terminate the affected
stream without attempting another response. For unread HTTP/1.1 input
[close after answering](https://www.rfc-editor.org/rfc/rfc9112.html#section-9.3)
unless the engine consumed the entire body. With HTTP/2 the server can
[finish the response then reset that stream](https://www.rfc-editor.org/rfc/rfc9113.html#section-8.1)
with `NO_ERROR`. Leave sibling requests running.

## Across replicas

Apply the same configuration to each replica. Each request has one counter.
A daily byte quota shared by a merchant's concurrent uploads would need
shared accounting and a policy for retries and interrupted transfers.
Keep it separate from [request rates](63-rate-limits.md). Pair large uploads
with [deadlines](62-request-deadlines.md) and bounded concurrency.

[nginx defaults to 1m](https://nginx.org/en/docs/http/ngx_http_core_module.html#client_max_body_size).
Configure the import location to admit the full envelope. Leave headroom for
the application to return its typed error. Keep origin checks for direct traffic.
[Engine buffering](../docs/engines.md) and host limits still apply. As with
[56](56-streaming-limits.md), measure what the host delivers separately from
what the application accepts.

## Decisions and checks

* Should complete consumption be an endpoint option or a prerequisite for
  advertising a total limit? Should typed routes install the check inside
  `receiver()` to preserve 415 precedence and reuse `malformed` for both paths?
* Test zero, exactly N and N + 1 in common tests. Vary chunk boundaries,
  multibyte text, multipart overhead and missing lengths. Prove a known excess
  never collects the producer. Exercise nested limits and independent requests.
* Test ignored input, partial collection, caught overflow, cancellation during
  finish and a producer's cleanup running once. Round-trip a typed refusal and
  check generated OpenAPI.
* Extend the shared engine suite with a chunked upload and a subsequent request.
  Check concurrent HTTP/2 streams on Netty, host cancellation on Fetch and
  a proxy refusal that never reaches the handler.
