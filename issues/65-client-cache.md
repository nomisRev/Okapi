# Conditional endpoints and a private client cache

For the [open design](https://github.com/nomisRev/Okapi/issues/71), compare
[explicit 428 responses](https://github.com/nomisRev/Okapi/tree/design/71-conditional-endpoints/experiments/conditional-endpoints/current)
with [errors contributed by request parts](https://github.com/nomisRev/Okapi/tree/design/71-conditional-endpoints/experiments/conditional-endpoints/contributions).
The [earlier read and write comparisons](https://github.com/nomisRev/Okapi/issues/87) include secured and streamed responses.

An endpoint can declare `conditions()` and `conditional(text())`. Its server
selects a representation after authorization and negotiation. Its client can
tell a 304 from an empty 200. OpenAPI sees both and the 412. A JWKS client
keeps the validators with its accepted keys and decides when to validate them.

An ordinary client can instead install `client.with(cache(storage))`. It sees
the body on a hit. HTTP owns freshness, validation and invalidation. The
pluggable Cache owns space and eviction. Use a fresh private store per client
installation, including when a client supplies a default origin. Start with
bounded memory on every target, Caffeine on JVM and Cache4k where available.
A distributed store needs its own consistency and isolation contract.

* Cache complete GET responses with explicit freshness or validators. Keep a
  single variant per target and compare the request fields named in Vary.
  Origin, path segments and ordered query distinguish targets. Bypass requests
  with credentials, ranges or their own preconditions. Only use this for
  clients where all identity and variant headers are visible.
* Revalidate stale entries. Never serve stale on error. Keep response age,
  update metadata on a matching 304 and retry once without validators on
  mismatch. Never pair a body with another target's validators.
* Bound each body. Record a stream only after normal completion. Invalidate
  the target after a successful unsafe request. An earlier read must never
  undo that invalidation.
* Test with a controlled clock, both ordinary and conditional endpoints,
  incomplete bodies, variants, concurrent writes and each storage adapter.

See [HTTP caching](https://www.rfc-editor.org/rfc/rfc9111.html) and
[issuer validation](26-http-revalidation.md).
