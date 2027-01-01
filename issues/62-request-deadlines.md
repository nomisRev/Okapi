# 62. Request deadlines

**Open.** The API, defaults and wire format below are proposals.

Checkout has 800 ms. Authentication takes 120 ms, inventory takes 350 ms and the
retry waits 100 ms. There are 230 ms left for the second attempt **and** the reply.
A fresh 800 ms timeout around each call loses that constraint. Cancelling checkout
can stop a local call, but how does inventory know whether to start another query?

[Issue 21](21-timeouts.md) leaves a slow handler and a quiet event stream alone.
Keep Netty's 75 s idle limit, optional header limit and each engine's connection
settings independent. Start counting at entry to the server middleware. Time receiving
the head before that belongs to the engine.

## One budget in common Kotlin

For a single local operation, use `withTimeout` today. Add something only if a child
needs to inspect or pass on the remaining time. Try this in `http` with no deadline
and no propagation by default.

```kotlin
val app = routes(checkout).with(requestDeadline(800.milliseconds))
val inventory = client.with(propagateDeadline("Request-Timeout-Ms"))

withDeadline(300.milliseconds) {
    inventory.exchange(request) { response -> readStock(response) }
}
```

* Let `currentDeadline(): Deadline?` read a coroutine context element with
  `remaining(): Duration`. Pass a deadline explicitly to business logic that requires
  one. An ordinary parent `withTimeout` still cancels its children even though this
  API cannot read its expiry.
* Require a positive finite duration when installing a limit. Capture a mark from
  [TimeSource.Monotonic](https://kotlinlang.org/api/core/kotlin-stdlib/kotlin.time/-time-source/-monotonic/)
  and subtract elapsed time, flooring at zero. Kotlin documents a fallback on
  targets without a monotonic clock. Check each supported runtime. Inject a time
  source tied to the coroutine test scheduler for tests.
* Like [Go's WithDeadline](https://pkg.go.dev/context#WithDeadline), keep the earlier
  expiry. A route's [around](../http/src/Middleware.kt) can shorten the outer limit.
  Parallel calls inherit the same expiry. Start the timer outside retries and
  backoff. Check again before dispatch even if the timer has yet to run.

## Between services

[gRPC](https://grpc.io/docs/guides/deadlines/#deadline-propagation) deducts elapsed
time before sending a relative timeout. [Connect](https://connectrpc.com/docs/protocol/#unary-request)
uses one to ten decimal digits for milliseconds in `Connect-Timeout-Ms`. For ordinary
HTTP, try that grammar with a field agreed between services. The example name is
private to this deployment. An absolute timestamp would count network transit too,
but clock skew could exhaust or extend a short budget.

1. Accept a field only on an explicitly configured internal listener behind an
   ingress that strips external values and writes its own. Verify the immediate
   peer where available, as in [issue 60](60-trusted-proxies.md). Ignore public
   values even if they look valid.
2. Read exactly one value with `Headers.all`. Ignore duplicates, lists, signs,
   non-ASCII digits and oversized input, retaining the local cap. Zero expires
   before invoking the handler. Take the minimum of the trusted duration,
   inherited remainder and required local cap.
3. Install propagation on a client dedicated to an approved origin, inside retry
   middleware. Replace any previous value on each send. Round down to whole
   milliseconds, cap at 9,999,999,999 and skip dispatch below 1 ms. Strip the
   field when no budget exists. Disable automatic cross-origin redirects where
   the engine could forward it without running middleware again.

Transit and queuing after serialization can leave the receiver working past the
caller's deadline. Keep enforcing the caller's timer. Should the caller reserve
time for the reply by shortening the child deadline?

## Who observes expiry?

On the client, wrap the whole [exchange](../http/src/Client.kt), including the
streaming read block and any wait for upload completion. Wire middleware returns
at the response head. Its timer alone would miss a stalled download.

[http4s Timeout](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/server/shared/src/main/scala/org/http4s/server/middleware/Timeout.scala#L30-L69)
applies `timeoutTo` to the effect producing the response. The body stream runs
separately. Its default fallback is 503 and even that waits for uncancellable work.

Try the same scope on the server here, timing the handler through return, including request body
reads there. A lazy response body runs later. Leave SSE and upgraded sessions
unbounded by this timer. A separate whole-response option would need engine
support to cover a blocked write, even when the producer has finished. After
commit, abort the stream without sending another status.

Keep [S9–S12 and C4](../docs/engines.md) intact. Cancellation is cooperative.
Propagate disconnects, shutdown and parent cancellation. If offering a fallback,
use `withTimeoutOrNull` around a non-null result wrapper to recognize only the
timer this scope owns. Preserve the existing reported 500 for an unhandled
handler timeout. Allow an explicit `Output.response` for a declared error before
commit. [408](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.9) concerns
receiving a request. [504](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.6.5)
fits a gateway waiting on upstream. Should a client expose its own expiry as a
typed failure or keep coroutine cancellation?

## Tests before deciding

* Advance virtual time through checkout. Assert 230 ms on retry, no send at
  expiry and no extension from a longer nested limit. Exercise every invalid
  field above, an untrusted zero and a trusted value above the cap.
* In `http-engine-tests`, stall before the head and during a body read. Assert
  cancellation releases the exchange and a subsequent call succeeds. Race
  disconnect with expiry and check that disconnect alone produces no error report.
* Verify an inner handler timeout still follows S11, a declared fallback decodes
  on the typed client and a quiet SSE stream survives the handler deadline.
