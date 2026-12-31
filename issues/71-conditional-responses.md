# 71. Conditional responses

**Open.** A browser has the Brotli version of `site.css` from replica A.
Replica B receives `If-None-Match: "build-42-br"`. Can it answer 304 without
opening the file? What if B has only gzip? An API returning a product catalogue
has the same question before running an expensive query or serializing JSON.

[Static assets](../http/src/StaticAssets.kt) already compare `If-None-Match`
inside the `Precompressed` branch. [Issue 54](54-multiplatform-files.md) gives
each coding its own strong tag. Keep those wire values. Move the decision into
common Kotlin so embedded bytes, directories and typed handlers agree. Start
with GET and HEAD. Leave ranges, `If-Range` and conditional writes separate.
A middleware that checks a version after a PUT has already lost the race.
A write needs the check and mutation in one storage operation.

## Where can we save work?

Proposed shape for a handler that already knows which representation it will send.
The names here are illustrative.

```kotlin
val snapshot = catalogue.snapshot(shop, language)
val validators = Validators(
    tag = EntityTag.weak(snapshot.viewRevision),
    lastModified = snapshot.updatedAt,
)
return when (conditions.evaluate(validators)) {
    Proceed -> Catalogue.Found(snapshot.render(), validators)
    NotModified -> Catalogue.Unchanged(validators)
    PreconditionFailed -> Catalogue.PreconditionFailed
}
```

Read conditions from declared request headers. Authenticate, authorize, establish
existence and negotiate the format first. Keep 401, 403, 404, 405 and 406 intact.
The revision must cover every input to that view, including language and rendering
changes. Render from the same snapshot. Reading the latest rows again after checking
the revision could attach yesterday's validator to today's bytes.

Declare 200, a bodyless 304 with headers and 412 in the endpoint's
[`Output`](../http/src/Output.kt). A client can then distinguish an unchanged
view from an empty catalogue. An undeclared status raises `UnexpectedStatus`.
Show all cases in OpenAPI. Leave storage and reuse of the previous body to the
caller. Expose `ETag` through [CORS](36-cors.md) for cross-origin browser clients
that manage validators themselves.

[Spring MVC](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-caching.html)
lets controllers supply validators with a response. [Ktor ConditionalHeaders](https://ktor.io/docs/server-conditional-headers.html)
also derives modification times for static files. Its
[`ResponseBodyReadyForSend` hook](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-server/ktor-server-plugins/ktor-server-conditional-headers/common/src/io/ktor/server/plugins/conditionalheaders/ConditionalHeaders.kt#L102-L122)
checks versions and can replace the prepared body with a status. That approach
would work for raw handlers. In the catalogue example it would run after
`snapshot.render()` and could introduce an undeclared status. Prefer the
explicit check before rendering. Avoid hashing
arbitrary outgoing streams. Collecting one to discover its tag costs the read even
on a hit and may never finish.

## What should the check decide?

Follow [RFC 9110 §13.2](https://datatracker.ietf.org/doc/html/rfc9110#section-13.2)
for an existing representation that would otherwise return 200.

1. Require a strong match for `If-Match`. Only when absent, check
   `If-Unmodified-Since`. A failed condition returns 412.
2. Compare `If-None-Match` weakly. A match returns 304. Only when absent,
   check `If-Modified-Since`. Return 304 when the modification time is at
   or before the supplied date. Otherwise proceed.

For either tag condition, `*` tests existence even without an ETag. Read repeated
fields as a list, preserving commas inside opaque tags. Compare case-sensitively.
Ignore invalid dates or dates without a known modification time. Support all
[HTTP date formats](https://datatracker.ietf.org/doc/html/rfc9110#section-5.6.7)
in common code and compare at whole seconds. Emit dates in IMF-fixdate.

Build [304](https://datatracker.ietf.org/doc/html/rfc9110#section-15.4.5)
with the same Date, ETag, Vary, Content-Location, Cache-Control and Expires
fields the 200 would send. Include Last-Modified when useful for date validation.
Omit Content-Length, content and trailers. A [cache updates its stored response](https://datatracker.ietf.org/doc/html/rfc9111#section-4.3.4)
from those fields. Leave freshness and public sharing to application policy.

## Which version reaches the client?

* Select the final coding before comparing. [Dynamic compression](../http/src/Compression.kt)
  drops strong tags on transformation and retains weak ones. A strong identity
  tag checked too early could yield a false 304 or hide a 406. Give a mount
  one owner for coding negotiation. Preserve every existing Vary dimension when
  adding Accept-Encoding.
* Keep validators opt-in. Prefer an immutable build revision shared by replicas
  or a per-file digest from a build manifest. A rebuild invalidates unrelated
  files with the first choice. The second requires publishing metadata and
  assets together. Machine-local timestamps and equal file lengths cannot
  guarantee byte equality. A stale replica can still validate stale data.
  Use versioned asset URLs or route validation to a current snapshot when that matters.
* [Cloudflare](https://developers.cloudflare.com/cache/reference/etag-headers/)
  can weaken or remove strong tags when changing encodings. Check both sides
  of the CDN. Never restore strength by stripping `W/`.

## Decisions and acceptance tests

Should malformed tag lists fail with 400 or be ignored for reads? Should plain
static mounts opt into modification dates where available? Start without inferred
dates given same-second edits and embedded assets with no timestamp.

* Table-test precedence, wildcards without tags, weak versus strong matches,
  repeated fields, quoted commas, invalid dates and equal seconds on JVM,
  Wasm and macOS.
* Extend [StaticAssetsTest](../http/test/StaticAssetsTest.kt) across two mounts.
  Replay a tag against the same build, a changed build and a missing Brotli
  sibling. Expect 304, 200 and 200 with acceptable gzip, respectively.
* Count renders and stream collections. Require zero on a hit. Check GET and
  HEAD over the wire for empty 304 responses and matching cache headers.
  Round-trip all typed cases and verify their OpenAPI descriptions.
