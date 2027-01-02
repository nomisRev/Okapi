# Conditional reads and caching

If the application needs to know whether a view changed, declare that in the
endpoint. If the application always wants the value, install a private cache on
its client. Both can read the same route.

## Skip rendering an unchanged catalogue

A shop identifies a catalogue. A caller can also send the version it has already
seen. Import `http.*` and `http.cache.*`. The usual `@Parts` generator combines
the capture and the optional headers into one input.

```kotlin
--8<-- "examples/docs-samples/src/Caching.kt:endpoint"
```

The server first checks access, finds the shop and selects the representation.
Use a snapshot that covers the whole view, including its language and format.
The revision and the body must come from that same snapshot.

```kotlin
--8<-- "examples/docs-samples/src/Caching.kt:server"
```

The server only calls `render` for a 200. OpenAPI describes every case.

| Result | Response | Meaning |
| --- | --- | --- |
| `Conditional.Found` | 200 | Read the value and its metadata. |
| `Conditional.NotModified` | 304 | Keep the previous value for this variant and update its metadata. |
| `Conditional.PreconditionFailed` | 412 | A required match or modification date failed. |

Use `EntityTag.strong` only when equal revisions mean identical bytes, including
the content coding. A weak tag can identify equivalent views. An `If-Match`
comparison needs a strong match. For either tag condition `EntityTags.Any`
tests whether a representation exists. For an explicit HEAD use `conditional()`
without a body. These checks are for reads. A conditional write needs an atomic
check and mutation in storage.

## Ask whether a view changed

A client that already holds the catalogue can send its validators. Keep them
with the accepted value for this shop, origin and request variant.

```kotlin
--8<-- "examples/docs-samples/src/Caching.kt:client"
```

Read the validators from `found.metadata.validators`. On a 304,
`found.metadata.refreshedBy(reply.metadata)` updates the fields. If it returns
`null`, fetch a complete representation. For a cross-origin browser request,
allow the conditional request headers in CORS and expose the response validators.

## Keep a private cache on the client

A client that wants a string every time can keep its existing endpoint. Create
the client once. Fresh reads can skip the request. Stale reads with validators
go back to the server and a matching 304 reuses the saved body.

```kotlin
--8<-- "examples/docs-samples/src/Caching.kt:cache"
```

Choose storage independently from the HTTP rules. The default `cache()` uses
128 entries and a 1 MiB limit per body. A larger body still reaches the caller.
A stream enters storage only after the caller reads it through to the end.

| Storage | Module | Targets |
| --- | --- | --- |
| `memoryCache(100)` | `http` | JVM, macOS Arm64, JS, WasmJS, WASI |
| `caffeineCache(100)` | `http-cache-caffeine` | JVM |
| `cache4k(100)` | `http-cache-cache4k` | JVM, macOS Arm64, JS, WasmJS |

A custom in-process `Cache` implements `get`, `put` and `remove`. Preserve the
identity of each stored entry. Each installation has its own keys. It retains
one variant per origin, path and ordered query, matching the fields in `Vary`.
Only complete GET 200s with explicit freshness or validators are candidates.
There is no heuristic freshness or fallback to stale content on failure.
Successful writes through that client invalidate the target.

Use a separate client for each user. Install caching inside middleware that
adds request fields so the cache can see them. Avoid it when an engine or
browser silently attaches cookies or credentials. Requests with Authorization,
Cookie, range or precondition fields pass through. Responses with Set-Cookie,
no-store or Vary star stay out of storage. `withoutCache { … }` bypasses this
middleware for reads, as the issuer key client does for its own refresh policy.

## Issuer key refresh

Keep one `Jwks` instance per issuer and key set. The [HTTP adapter](../auth/http-jwt/src/Jwks.kt)
keeps validators alongside the parsed keys. A matching 304 updates their metadata.
A successful 200 replaces the keys. A response with `no-store` serves only the current caller.

By default, the first token that needs keys triggers a read. After five minutes a
token can trigger a refresh. An unfamiliar key ID can trigger one sooner. During
a refresh or an outage, known keys remain usable for up to fifteen minutes from
the last successful read. HTTP response age counts toward that limit, and the
issuer can shorten it with freshness directives and `must-revalidate`.

Callers that need a refresh share a read within the instance. Token-triggered reads
allow a burst of ten and recover one attempt per minute. A failed read also pauses
retries for one second. An explicit `keys.read()` bypasses both limits. See the
[refresh tests](../auth/http-jwt/test/IssuerRefreshTest.kt) and
[HTTP revalidation tests](../auth/http-jwt/test/RevalidationTest.kt).
