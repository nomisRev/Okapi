# 67. Unexpected failures

**Open.** Should an application be able to replace the engine's empty 500? What
can it promise a typed client when the code that writes that replacement can
itself fail?

A payment service records a charge. Its handler then fails to encode the receipt.
The caller might receive a 500, half a 200, or nothing. None tells it whether the
charge went through. Keep retries out of exception handling. On a lost reply,
look up the payment by its operation ID or use a service that deduplicates
submissions before repeating the POST. See
[RFC 9110 §9.2.2](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.2).

## What the caller can rely on

Keep [S9–S13](../docs/engines.md) as the default. A handler that calls
`raise(CardDeclined)` has answered the request. The endpoint already knows how
to encode it, as it does a failure of request decoding covered by `malformed`.
Neither should trigger an exception report. Translate a known exception from a
payment SDK into a declared case where the application knows what it means.
Catching every `IllegalArgumentException` as a 400 would blame the caller for
a bug building the receipt.

An unhandled exception before the final head gets an empty
[500](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.6.1). A wire client
receives a response. A typed client whose endpoint omits 500 gets
[`UnexpectedStatus`](../http/src/Output.kt). If it declares a JSON body for
500, an empty 500 from the engine or a proxy instead reaches that body's decoder
and can fail there. Never manufacture a domain value for either outcome.
Document the difference beside the client example. Leave OpenAPI generation
driven by declared cases.

## Try one application policy

Start with a recipe in common Kotlin around the whole router. Try a second
installation on a group of routes sharing an error output. These names are
proposals. The reporter receives the cause privately. Only an opaque reference
reaches the response builder.

```kotlin
val checkout = paymentRoutes.around { operation ->
    unexpected(
        reference = { newIncidentId() },
        report = { id, cause -> incidents.record(id, operation, cause) },
    ) { reference, accept ->
        paymentErrors.response(InternalFailure(reference), accept)
    }
}
```

Use [Output.response](../http/src/Middleware.kt) with the request's `Accept`.
Keep the fallback small and buffered. A service using
[Problem Details](https://www.rfc-editor.org/rfc/rfc9457.html#section-5) could
put the reference in `instance` as a URI. Exclude exception text, stack traces,
input values and upstream bodies. Can the [request ID](59-request-ids.md)
serve as the reference when generated locally? Avoid requiring a remote
incident service to answer before the client gets its 500.

[Ktor's StatusPages](https://github.com/ktorio/ktor/blob/5adf9f793b2c5a0ad0907e21847d5bfabdc23c65/ktor-server/ktor-server-plugins/ktor-server-status-pages/common/src/io/ktor/server/plugins/statuspages/StatusPages.kt#L90-L106)
looks up a handler by exception type and marks the call to prevent recursion.
[Tapir's ExceptionInterceptor](https://github.com/softwaremill/tapir/blob/fea785d5fc5a67e98091bb57b8621d8e755cc9be/server/core/src/main/scala/sttp/tapir/server/interceptor/exception/ExceptionInterceptor.scala#L18-L50)
gives the handler the endpoint and request and lets it decline. Try the latter
choice with `around`. A global registry saves repetition but loses the
connection to the route's output. Even `around` sees only an operation. Should
the endpoint instead bind the fallback to its own output so a route cannot
accidentally send another endpoint's 500?

## Who owns the failure?

* Catch only nonfatal exceptions outside the typed handler's `Raise` scope.
  Rethrow cancellation through middleware. At the engine, check the exchange
  job. Disconnect and shutdown need no reply or incident. A handler's own
  timeout while the exchange is active still follows S11, including its
  wrapped cause, unless handled by [its deadline owner](62-request-deadlines.md).
* Generate the reference and build the replacement before reporting the failure. If building
  it fails, rethrow the original with the secondary failure suppressed. Let
  the engine send its empty 500 and report once. Keep the reporter synchronous
  and local. Define what happens if it throws after recording. Can a single
  engine observer avoid duplicate reports more reliably?
* Middleware ends when the handler returns. Only the engine knows whether it
  accepted the response headers or started writing them. Keep invalid headers
  and failures collecting the body there. Compare [Netty](../http-netty/src/Server.kt),
  [Fetch](../http-fetch/src/Fetch.kt) and [WASI](../http-wasi/src/WasiHandler.kt).
  WASI prints failures today. Decide whether to offer the same reporting hook
  there as on servers with a coroutine exception handler.
* Once committed, leave the status alone. Close an incomplete HTTP/1.1 response
  without a final chunk ([RFC 9112 §8](https://www.rfc-editor.org/rfc/rfc9112.html#section-8)).
  Reset just the affected HTTP/2 stream where possible
  ([RFC 9113 §5.4.2](https://www.rfc-editor.org/rfc/rfc9113.html#section-5.4.2)).
  Record the sent status and failed transfer separately in the
  [access log](61-access-logging.md). Never append JSON to an SSE stream.

## Tests before deciding

1. In common tests, raise a declared error, throw during encoding and fail
   again building the fallback. Assert the decoded case or exception, report
   count and original cause. Put a secret in the exception and check every
   response header and byte. Exercise an undeclared and a declared 500.
2. Extend `http-engine-tests` with a producer that waits until the client
   reads one chunk, then throws. Assert 200 followed by `ConnectionFailed`,
   one report and a healthy sibling exchange. Verify the reset on Netty and
   document what each host exposes.
3. Cancel a blocked handler by disconnect and by shutdown, then repeat with
   an inner timeout. Assert cleanup in all three cases and only one reported
   timeout. Verify a failed receipt never triggers a second payment call.
