# 68. Outbound client resilience

**Open.** Checkout asks inventory for a price and gets a 503. A second
GET might save the sale. Checkout then sends the order and loses the
connection before the reply. Did the warehouse accept it? Even an empty
POST could ship the order twice.

[HttpClient.with](../http/src/Client.kt) already lets middleware send again.
[`retried`](../http/test/MiddlewareTest.kt) is a private test helper. What
should we offer in common Kotlin beyond that example?

## Start with one dependency

Leave both policies off. Try the following on a client dedicated to inventory.
The names and limits are proposals.

```kotlin
val budget = retryBudget(capacity = 10, refill = 1.seconds)
val breaker = circuitBreaker(window = 20, minimumCalls = 10, cooldown = 5.seconds)
val inventory = http.with(breaker, retryReads(budget))
val price = Price.get.client(inventory)
```

The first middleware is outermost. Here the breaker sees one final outcome
per invocation of the retry middleware. Reversing them counts each attempt
and can refuse a retry after the first failure. Keep the two independently
usable. A service mesh might already own retries.

## When can we send again?

* Try GET and HEAD with `Content.Empty` only. Require both idempotent semantics
  and a reproducible request. A PUT can be idempotent and still consume a
  one-shot stream. Never collect a stream to make it replayable. Should a
  later policy admit bytes and an explicit application guarantee that the
  server deduplicates writes? A request ID alone proves nothing.
* Allow one extra send. [RFC 9110 §9.2.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.2)
  advises against retrying a failed automatic retry. Consider a
  `ConnectionFailed` before the response reaches middleware, or a 502, 503
  or 504. Which engines distinguish transient failures from permanent TLS
  or configuration errors? Start with statuses alone where we cannot tell.
  Leave [429](https://www.rfc-editor.org/rfc/rfc6585.html#section-4) opt-in.
  One customer's quota says little about the health of inventory.
* Decide from the head. [Ktor](https://ktor.io/docs/client-request-retry.html)
  offers separate predicates for responses and exceptions plus configurable
  delay. Would a fixed read policy cover enough calls here? Let the final
  response reach the usual decoder unchanged, including a declared 503
  raised as `E`. Preserve the last transport exception. Never repeat a
  decoder, the caller's streaming block or a partially read response.
* Before committing to another attempt, check time and acquire a retry
  token. Otherwise return the original response with its body readable.
  Once committed, call `response.body.discard()` before sleeping. Waiting for
  [C6](../docs/engines.md) cleanup at call exit can hold the only connection
  needed for the retry.

## How long can we wait?

Try a random delay from zero to 100 ms. For a service deliberately allowing
more attempts, double that ceiling per retry up to a configured cap and
sample afresh. Treat [Retry-After](https://www.rfc-editor.org/rfc/rfc9110.html#section-10.2.3)
as a floor. [Ktor's delayMillis](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-client/ktor-client-core/common/src/io/ktor/client/plugins/HttpRequestRetry.kt#L179-L185)
takes the larger of the configured delay and the server's delay in seconds.
An HTTP date fails its integer parse, leaving only the configured delay.
Support both forms here, using an injected wall clock for dates. Treat past dates as zero. Skip the retry on duplicate, malformed,
overflowing or excessive values. Never shorten the server's wait to fit.

Share [one deadline](62-request-deadlines.md) across attempts, delay and
reading. Skip a wait that leaves no time to send. Use cancellable `delay`,
check cancellation and remaining time again before dispatch, and propagate
cancellation unchanged. Recompute any outgoing deadline inside retry.

Two attempts at each of three layers can turn one checkout into eight
inventory requests. [Amazon's experience](https://aws.amazon.com/builders-library/timeouts-retries-and-backoff-with-jitter/)
suggests picking one layer and limiting extra sends with a token bucket.
Share the example bucket across calls, adding one token per second using
monotonic time. First attempts cost nothing. Each replica has its own burst.
Count calls, sends and skipped retries by configured dependency and reason.
Check engine recovery and proxy retries separately.

[Credential senders](../http/src/Client.kt) can call `Call.send` again.
Retrying an encoded [DPoP request](../http-oauth/src/DPoP.kt) can reuse a
proof. Exclude signed calls until a new proof can be made per attempt and
nonce challenges share the send limit. Can the client enforce that boundary
before encoding, or should retry belong on the typed call?

## Do we need a breaker too?

Compare the bucket alone with [Resilience4j's sliding window](https://resilience4j.readme.io/docs/circuitbreaker).
Try opening at half qualifying failures after the minimum sample. While
open, fail locally before sending. Should this throw a distinct
`CircuitOpen` outside endpoint errors? After cooldown admit one probe without
retries. On success clear the window, on failure reopen, on cancellation
release the probe without recording failure. Ignore late results from an
earlier window. Keep state transitions atomic across targets and hold no
lock during I/O. A breaker still allows a surge before failures return.
Consider [concurrency limits](64-concurrency-limits.md) separately.

## Evidence before shipping

1. With virtual time and seeded jitter, assert exact sends, budget depletion
   and refill, both date and seconds delays, cancellation during backoff
   and zero sends after expiry. Race callers at cooldown and count one probe.
2. Run a declared 503 followed by success and two declared failures through
   the same typed endpoint. Check the final body and one decoder invocation.
   Verify a lost POST reply, stream upload and failed response collection
   each produce one send.
3. In [engine tests](../http-engine-tests), leave the first 503 streaming
   indefinitely. Prove disposal before delay and progress on a constrained
   pool. Compare server receipt counts with middleware attempts per engine.
