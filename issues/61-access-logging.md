# 61. Access logging and redaction

Open proposal. [31](31-request-logging.md) owns request IDs, middleware, the launcher,
exception reporting and the completion signal shared with [metrics](33-metrics.md).
This follow-up asks what a sink may see, how to join records across services and what
happens when logging fails. Reuse that one signal and ID. All names and defaults below
are open for review.

An invitation link contains a token in the path. A browser follows it, gets a 200 and
leaves halfway through the response. An operator needs to find the unfinished exchange
and its upstream calls. Even a log that removes every query and every header can disclose
the token if it prints the path on a route miss.

## What reaches a sink?

Proposed common Kotlin API, with construction of the record internal to the adapter.

```kotlin
fun interface AccessSink {
    fun tryEmit(event: AccessEvent): Boolean
}

class AccessEvent internal constructor(
    val endedAt: Instant,
    val elapsed: Duration,
    val requestId: RequestId,
    val method: Method?,
    val route: RouteTemplate?,
    val status: Status?,
    val outcome: Outcome,
    val trace: TraceIds?,
)

enum class Outcome { Completed, Failed, Cancelled }
```

Use a wall clock for the instant and a monotonic clock for elapsed time. Keep known
methods and explicitly registered extensions. Map other [method tokens](../http/src/Method.kt)
to absent because the caller can put arbitrary text there. Build the template once
from the declared operation, including capture names. Record the actual HEAD method
when GET supplies its route. Leave the template absent on a miss, an ambiguous 405 or
an early refusal by middleware. [Route middleware](../http/src/Middleware.kt) knows
the operation but misses unmatched calls and can parse captures twice. Prefer a hook
where the router has already selected the operation.

Exclude raw targets, headers in both directions, cookies, peer addresses, principals,
baggage, bodies, configuration and exception text before invoking any sink. Give a
filter only the event. A structured encoder escapes control characters. Even IDs can
link activity across requests. Document restricted access, retention and deletion at
the deployment boundary, following [RFC 9110 §§17.8–9](https://www.rfc-editor.org/rfc/rfc9110.html#section-17.8).

Two alternatives illustrate the tradeoff.

* [Ktor CallLogging](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-server/ktor-server-plugins/ktor-server-call-logging/jvm/src/io/ktor/server/plugins/calllogging/CallLogging.kt)
  lets a formatter inspect the call and supports [MDC](https://ktor.io/docs/server-call-logging.html).
  That makes custom fields easy. Every formatter then needs its own privacy review.
* [http4s ResponseLogger](https://github.com/http4s/http4s/blob/473f5b728c0ea602118a62fb03238293744b4c97/server/shared/src/main/scala/org/http4s/server/middleware/ResponseLogger.scala)
  defaults its redaction predicate to sensitive header names. Its optional body logging
  collects chunks for finalization. A new private header can escape a denylist and an
  event stream can run for hours. Start with neither facility.

## Which exchange and which trace?

Start at handler entry. Finish once when the engine finishes writing, fails or observes
cancellation. [Engine rules S8–S13](../docs/engines.md) put stream collection outside
the middleware context. Save the IDs on the exchange before returning the response.
Fetch can report only what its host exposes. Completion there means local production
ended, with no guarantee of delivery. Count pre-handler protocol refusals separately
at the edge.

| Observation | Committed status | Outcome |
| --- | --- | --- |
| Declared 404 delivered | 404 | Completed |
| Handler throws and engine sends 500 | 500 | Failed |
| Event stream throws after headers | 200 | Failed |
| Peer leaves before headers | absent | Cancelled |

Generate a fresh local ID per attempt under 31. Propose no echo or inbound ID reuse by
default. A retry through two replicas gets distinct IDs. When tracing is enabled,
take the trace ID and local server span ID together from the active instrumentation,
including an agent-owned span. Map them to [OpenTelemetry log fields](https://opentelemetry.io/docs/specs/otel/logs/data-model/#field-traceid).
Keep the local ID when traces are sampled out. Leave propagation to tracing. Propose
restarting at public ingress and continuing valid parents across trusted internal hops
under [W3C Trace Context §3.4](https://www.w3.org/TR/trace-context/#mutating-the-traceparent-field).
Never use these IDs as metric labels.

## Delivery and tests

Default to disabled. Offer line-delimited JSON on supported hosts and optional JVM
SLF4J or OpenTelemetry adapters. A bounded queue can drop a record and count a failed
offer without blocking the engine. Let [shutdown](30-server-app.md) drain it within
a deadline. Contain ordinary sink exceptions, preserve cancellation and avoid recursive
logging. Loss is acceptable only for diagnostics. A durable audit trail needs separate
delivery guarantees.

* Run a recording sink in common tests. Put markers in captures, misses, method tokens,
  repeated mixed-case headers, redirects, cookies, bodies and thrown messages. Inspect
  both the event and encoded output. Verify exactly one JSON line per accepted event.
* Exercise the table in shared engine tests. Hold an SSE stream open, assert no event,
  then disconnect. Reset one HTTP/2 stream while its sibling completes. Check one
  terminal event per exchange and agreement with metrics.
* Extend the [overlapping trace test](../experiments/app-observation/modules/invitations/test/TraceTest.kt)
  with a retry and forged ingress IDs. Check isolation across suspension. Fill the
  queue and throw from a sink after a [committed write](../experiments/app-observation/modules/invitations/test/SpanTest.kt).
  Assert one write, the original answer and bounded shutdown.

Still open. Should deployments be able to omit correlation IDs entirely? Should a
reviewed set of typed fields be extensible? Should WebSocket access time end at
upgrade or at session close?
