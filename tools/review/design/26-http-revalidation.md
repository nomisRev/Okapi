# Conditional GET for one representation

[Issuer keys](26-jwt-without-http.md#conditional-reads-of-issuer-keys) and other
typed clients can share the HTTP exchange. A 200 replaces the body. A matching
304 updates the metadata. The caller decides when to read, whether the new body
is acceptable and which representation it belongs to. Use one stable client,
path and set of request headers per representation. Retain the metadata only
alongside its accepted value. Never derive the origin from the token.

[Ktor's HttpCache](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-client/ktor-client-core/common/src/io/ktor/client/plugins/cache/HttpCache.kt#L187-L268)
selects an entry, sends available validators and handles 304 in the client.
It [merges headers and updates the variant](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-client/ktor-client-core/common/src/io/ktor/client/plugins/cache/HttpCache.kt#L348-L401).
Adopt the shared HTTP logic. Make unchanged content explicit so a verifier can
keep the parsed keys and publish a new validation time only after a successful read.

The [private client cache](65-client-cache.md) selects a variant by URL and Vary,
handles invalidation after writes and bounds storage. The issuer client uses
the same [endpoint parts](../../../http/src/Conditional.kt) and age calculation.
It bypasses transparent storage on every read. A cache cannot decide how long an issuer key is
trusted or coordinate publication across guests. [RFC 9111 §6](https://www.rfc-editor.org/rfc/rfc9111.html#section-6)
distinguishes application reuse from HTTP caching. An unfamiliar key may require
an immediate origin check even with a fresh response. The application can also
keep parsed keys under its own policy when HTTP would require validation.
