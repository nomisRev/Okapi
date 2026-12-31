# 63. Rate limiting

**Open.** A shop lets each merchant start three exports immediately, then one every
ten seconds. The fourth request reaches another replica. Should it succeed? For a
merchant quota the answer is no. For a limit protecting one process it might. Make
the scope visible when constructing the limiter. Bounding how many exports are
still running belongs to [64](64-concurrency-limits.md).

## Where does the check run?

Propose a suspending operation in common Kotlin. Construct one limiter per policy
at application startup. The policy name identifies the budget across routes.

```kotlin
val exports = localTokenBucket(
    name = "exports",
    capacity = 3,
    refillEvery = 10.seconds,
    maxKeys = 10_000,
)

fun interface RateLimiter {
    suspend fun take(key: String): Decision
}

sealed interface Decision {
    data object Allowed : Decision
    data class Limited(val retryAfter: Duration) : Decision
    data object Unavailable : Decision
}
```

These numbers describe the example. Install nothing by default. Start with one
token per admitted request. Never queue, sleep or refund after a handler failure
or disconnect. A caller retry costs another token.

* For a merchant, call `exports.take(merchant.id)` in a shared wrapper around the
  authenticated handler, before starting the export. Use a stable, bounded ID
  scoped to its issuer. This permits charging several operations together. It also
  means authentication and possibly input decoding have already cost work.
* For an earlier anonymous check, adapt the same operation to
  [`Middleware`](../http/src/Middleware.kt). Use `Route.around` for selected routes
  or `routes(…).with(…)` to count misses too. Keep CORS outside so preflights
  can finish and browsers can read refusals. Expose `Retry-After` via
  [CORS](36-cors.md) when needed.
* Use the direct peer or [60's trusted client address](60-trusted-proxies.md).
  Never key on raw forwarding fields, credentials, path captures or a claimed
  username. Shared networks pool unrelated callers. Require an explicit fallback
  on engines without a peer, for example one shared anonymous bucket.

[Ktor's interceptor](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-server/ktor-server-plugins/ktor-server-rate-limit/common/src/io/ktor/server/plugins/ratelimit/RateLimitInterceptors.kt#L60-L78)
combines provider name and [request key](https://ktor.io/docs/server-rate-limit.html)
and supports weights. [http4s Throttle](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/server/shared/src/main/scala/org/http4s/server/middleware/Throttle.scala#L146-L161)
takes a bucket and a function producing the refusal. Try that separation here so
the application owns the error type.

## What does the client receive?

```kotlin
data class Limited(val seconds: Int)

val quota = case(Status.TooManyRequests, Header.int("Retry-After"))
    .transform(::Limited, Limited::seconds)
```

Include this case in the endpoint's errors so the client and OpenAPI see it.
Raise `Limited(seconds)` in the typed handler or return
`quota.response(Limited(seconds), accept = request.accept)` from middleware.
A blanket refusal on an undeclared endpoint yields `UnexpectedStatus`.
For a body, explain the exhausted policy without revealing the key.
429 responses cannot be cached ([RFC 6585 §4](https://www.rfc-editor.org/rfc/rfc6585.html#section-4)).
Choose delay seconds, rounding a positive wait up and validating the configured
interval fits the header type. The delay estimates when to try again, without
reserving a token ([RFC 9110 §10.2.3](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.2.3)).
Leave retries to the caller.

## Local or shared?

Start local. In one atomic update per key, refill from elapsed monotonic time,
preserve fractional progress, cap at capacity and consume if possible. New buckets
start full. Reclaim only fully replenished buckets, lazily and with bounded work.
At capacity, return `Unavailable` for a new key if nothing can be reclaimed.
Evicting active keys grants fresh bursts. A fixed window simplifies counters but
allows two bursts across a boundary. Restarting resets local state and three
replicas can admit nine immediate exports.

For a shared budget, try a separate Redis adapter first on JVM. Keep the driver
out of common code. [Effect's Redis store](https://github.com/Effect-TS/effect/blob/ca5495d5670a1a870b9bfc1cf25c9460d181016a/packages/effect/src/persistence/RateLimiter.ts#L1169)
uses a token bucket script. Use one short [atomic script](https://redis.io/docs/latest/develop/programmability/eval-intro/)
per decision with Redis time, a versioned policy namespace and one key. Clamp
backward clock movement and expire only when full. Budget for a network round
trip and possible lost charges on [asynchronous failover](https://redis.io/docs/latest/operate/oss_and_stack/management/replication/).
An ingress quota saves that trip if the ingress already knows the verified identity.

Bound the store call. A timeout may follow a successful debit, so avoid automatic
retries. Propagate caller cancellation. Propose a declared 503 on `Unavailable`
for enforced quotas. Allow explicit fail-open for advisory limits. Count decisions
and store failures by policy in [metrics](33-metrics.md), never by key.

## What would settle the design?

* On JVM, Wasm and macOS, use a fake clock. Race ten calls for three tokens,
  advance 9.1 seconds and expect a one-second header, then admit exactly one
  at ten seconds. Check isolation, expiry and saturation without sleeps.
* Extend [MiddlewareTest](../http/test/MiddlewareTest.kt) with a typed client
  round trip, zero handler calls on refusal, spoofed forwarding fields and
  missing peer fallback. Check the generated 429 header in OpenAPI.
* Against real Redis, race two instances on one key. Verify one shared burst,
  expiry, cancellation and both outage policies, including a lost reply.
* Decide whether to ship Redis with the first release, require an explicit
  outage policy, and support weighted requests. Which applications need an
  exact rolling window instead of a burst allowance?
