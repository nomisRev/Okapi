# 64. Concurrency limits and load shedding

**Open.** A shop has eight connections available for exports. A merchant starts
one export every ten seconds, within [63's quota](63-rate-limits.md). When the
database slows down and each export takes two minutes, the ninth request arrives
while all eight connections are busy. Should it wait, and who owns its place
if the caller disconnects?

## What occupies a permit?

Start with an opt-in limit around a suspending function in common Kotlin. Require
a positive capacity, chosen from the resource budget. Create one instance at
startup and pass it to every route using that resource. Two instances allow
twice the work, even in one process. Try this API for exports that finish
building the file before returning.

```kotlin
val exports = ConcurrencyLimit(permits = 8)

data object Busy
val busy = only(case(Status.ServiceUnavailable), Busy)

val admitExports: Middleware = { next ->
    { request ->
        exports.runOrElse(
            onBusy = { busy.response(Busy, accept = request.accept) },
        ) { next(request) }
    }
}
```

Install with `route.around { admitExports }` to reject before decoding. Keep CORS
and access logging outside, and leave health probes independent. For a database
limit, narrow the scope to the query inside the authenticated handler and use
`onBusy = { raise(Busy) }`. This avoids tying up a permit during a slow upload.
If the connection pool already bounds waiters and wait time, what does another
queue buy us?

Declare `busy` among the endpoint errors so typed clients and OpenAPI see the
503. A blanket `routes(…).with(admitExports)` can also reject unmatched requests
and give clients of undeclared operations `UnexpectedStatus`. Use 503 for
[temporary overload](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.6.4).
Omit `Retry-After` unless the application can estimate recovery. A permit could
return at any time. Keep the 429 for a caller exceeding its quota. When checking
[63](63-rate-limits.md) first, a shed request still spends a token.

## When does it come back?

Use [kotlinx.coroutines Semaphore](https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.sync/-semaphore/)
and `tryAcquire()` for immediate refusal. Check cancellation before admission.
After acquisition, use `try/finally` to release exactly once on success, raised
error, exception or cancellation. Run child work in a structured scope inside
the permit. A disconnect can request cancellation while a blocking query keeps
running. Release when the protected work exits. Never turn cancellation into Busy.

[http4s MaxActiveRequests](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/server/shared/src/main/scala/org/http4s/server/middleware/MaxActiveRequests.scala#L51-L71)
defaults to 503 and uses [ConcurrentRequests](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/server/shared/src/main/scala/org/http4s/server/middleware/ConcurrentRequests.scala#L26-L33)
to count a request until its response body completes or an error occurs.
With that lifetime a slow reader can occupy an export slot long after the
database connection returns to the pool.

[Engine rules S3 and S8](../docs/engines.md) matter here. A
[handler](../http/src/Message.kt) returns before a cold response flow runs.
The example limits handlers. For an export that reads rows during collection,
protect the producer itself, accepting that once headers are sent it is too
late to return 503. Holding a permit from admission through the last byte needs
an exchange finalizer that also runs on HEAD, a discarded body, failed writes
and disconnect before collection. A flow's `finally` alone misses an uncollected
body. Decide separately whether SSE and upgraded WebSocket sessions need their
own limits through close.

## How much waiting?

[Tower](https://docs.rs/tower/latest/tower/limit/concurrency/struct.GlobalConcurrencyLimitLayer.html)
shares a semaphore across services and offers
[LoadShed](https://docs.rs/tower/latest/tower/load_shed/struct.LoadShed.html)
when the inner service is unready. Share the value here and shed immediately
by default. [ASP.NET Core](https://learn.microsoft.com/en-us/aspnet/core/performance/rate-limit#concurrency-limiter)
also exposes queue length and order. A short queue can absorb a burst, but each
suspended caller retains request state and spends its [deadline](62-request-deadlines.md).

If we add waiting, require both a maximum number of waiters and a finite positive
wait. Admit in FIFO order with no jumping ahead. Reject overflow immediately.
Time out only acquisition, bounded by the remaining request budget. Remove
cancelled waiters and return any permit handed off concurrently. Distinguish
local queue timeout (Busy) from parent cancellation. Plain `withPermit` leaves
the number waiting unbounded. Record active, waiting, wait duration and refusals
by configured policy in [metrics](33-metrics.md).

## Eight across the fleet?

Three replicas allow 24 exports. Static shares are cheap but strand capacity and
must account for deployment overlap. For asynchronous exports, consider a
durable queue with bounded backlog and eight workers across the fleet. Return
202 with a job reference only after enqueue succeeds. That changes the endpoint
contract and requires deduplication on redelivery.

For synchronous work, should we offer a separate adapter? With
[etcd transactions and leases](https://etcd.io/docs/v3.6/learning/api/#lease-api),
atomically claim one of eight empty slots with a unique owner and renewable lease.
Release only the matching owner's slot. Bound coordinator calls, refuse new work
on outage and cancel work on lease loss. Expiry recovers crashed workers but a
paused worker can resume after reassignment. Strict enforcement needs the
resource to reject stale owners or enforce capacity itself.

## What would settle it?

* On JVM, Wasm and macOS, hold eight calls across two routes with barriers.
  Verify the ninth gets typed Busy without entering the handler, OpenAPI lists
  503, and each exit path restores exactly one place.
* With virtual time, race cancellation against handoff, check FIFO and overflow,
  then prove all permits are reusable. Compare latency and completed exports
  under saturation before adding queueing.
* In engine tests, delay collection and disconnect before and during writes.
  Verify the documented release point. Is handler scope sufficient for v1?
* Before shipping a shared adapter, race two replicas for one slot, lose a
  successful claim reply, expire the lease and attempt a stale release.
