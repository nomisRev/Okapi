# 59. Request IDs and propagation

A customer reports a failed checkout. The handler called inventory twice and payments
once. Which inventory attempt failed? Can support find all four exchanges if tracing
was off?

This is the ID part of [request logging](31-request-logging.md). The design below is
open. Try it with access logs disabled and without a tracing SDK.

## What does one ID identify?

Propose a fresh local `RequestId` for each exchange that reaches a server handler.
Return it to the caller on request and use it in the access log and error report.
For services that need to search several logs together, optionally propagate a separate
`CorrelationId`. In the checkout example the values could look like this.

| Server exchange | Local request ID | Correlation ID | Result |
| --- | --- | --- | --- |
| Checkout | A | A | 502 |
| Inventory | B | A | 503 |
| Inventory retry | C | A | 200 |
| Payments | D | A | 502 |

The letters stand for UUIDs. Start correlation with the first local ID when there is
no trusted upstream value. A subsequent checkout request from the public internet
starts again. Neither ID authorizes a request or makes a retry safe. Keep any
application idempotency key separate.

[Envoy](https://www.envoyproxy.io/docs/envoy/latest/configuration/http/http_conn_man/headers#x-request-id)
replaces external `x-request-id` by default and lets applications forward that
one value between services. That saves a header and works with existing proxy logs.
It also leaves B and C indistinguishable by ID. Would we prefer that convention with
an attempt number over two fields?

## Proposed wire policy

[Ktor CallId](https://ktor.io/docs/server-call-id.html) separates retrieval, generation,
verification and reply. Keep those choices independent here.

On the client, [Ktor's CallId.kt](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-client/ktor-client-plugins/ktor-client-call-id/common/src/io/ktor/client/plugins/callid/CallId.kt#L87-L102)
tries the coroutine's ID before custom generators and writes `X-Request-Id` by
default. A generator that checks the destination can therefore be skipped. Put
the origin check where the client writes the header.

* Install once around `routes(...)` with [`HttpHandler.with`](../http/src/Middleware.kt),
  outside logging, CORS and authentication. A route's `around` misses an unmatched
  request. Generate a [UUIDv4](https://www.rfc-editor.org/rfc/rfc9562.html#section-5.4)
  in common code. Allow an injected generator for tests.
* Ignore incoming IDs by default. Allow an internal listener behind a gateway that
  strips and replaces external values to accept `X-Correlation-Id`, or a configured
  gateway field such as `X-Request-Id`. A forwarding header alone proves nothing.
  Require exactly one value via [`Headers.all`](../http/src/Headers.kt), 36 characters
  in hyphenated UUID form. Reject a comma-joined list or nil UUID. On any failure
  start fresh without logging the rejected input or changing the HTTP result.
* Make publishing the local ID as `X-Request-Id` opt-in. Replace every existing
  occurrence with `without` then add one field. Document field ownership, cache replay
  and explicit [CORS exposure](36-cors.md) for browser clients. Leave the incoming
  request intact. The optional UUID in [the audit endpoint](../example/src/Api.kt)
  remains caller input with its own decoding rules. The first-value lookup and
  append in [MiddlewareTest](../http/test/MiddlewareTest.kt) only demonstrate composition.
* Opt in per [`HttpClient.with`](../http/src/Client.kt). Send only the correlation
  field to explicitly allowed origins. Check the effective scheme, host and port
  on every send, including retries and followed redirects. If middleware cannot
  resolve the destination, omit the field. Strip a previously injected field on
  a change to an unapproved origin. Never adopt a downstream reply as the current ID.

## How does a handler get the value?

Try an immutable `RequestIds(request: RequestId, correlation: CorrelationId)` in a
coroutine context element, with a nullable suspend lookup outside an exchange.
Compare that with a handler adapter such as `endpoint.server(identified { ids, input -> … })`.
The adapter makes the dependency visible but needs a defined outcome when the outer
middleware is absent. [`given`](../http/src/Given.kt) already describes an actual
wire input. Adding it to every endpoint would also change typed clients.

Capture the value for stream completion before the handler returns. Clear it for
detached jobs. Decide whether the [engine contract](../docs/engines.md) needs a hook
for exception reporting and generated 500 replies. Middleware alone cannot decorate
a response created after it unwinds. Keep IDs out of [metric labels](33-metrics.md).

## Tracing

Leave `traceparent` and `tracestate` to a tracing adapter. A trace ID groups spans,
and the parent ID describes their relationship. Do not derive either from a support
ID. Decide independently where to restart traces and clear state under
[W3C Trace Context §3.4](https://www.w3.org/TR/trace-context/#mutating-the-traceparent-field).
Follow [OpenTelemetry's retry examples](https://opentelemetry.io/docs/specs/semconv/http/http-spans/#http-request-retries-and-redirects)
for distinct attempt spans and `http.request.resend_count`. Reuse the concurrent
request scenario in [the observation experiment](../experiments/app-observation/README.md)
without coupling common code to its JVM adapter.

## Acceptance

1. Reproduce the table with in-memory clients on JVM, Wasm/JS and macOS. Interleave
   two checkouts across suspension. Assert isolation, restoration after cancellation,
   and no inherited ID on a later standalone call.
2. Exercise public and trusted ingress with valid, missing, mixed-case duplicate,
   combined, oversized and malformed fields. Check exact response field counts,
   no marker secret in logs, and no propagation to a third party after a redirect.
3. In engine tests cover a miss, early denial, handler exception, cancelled stream
   and failure after headers. Assert one completion with the original ID, one report
   per unhandled failure and no attempt to rewrite committed headers.
