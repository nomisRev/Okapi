# Scoped response decoding

**Integrated into the library**, including `given` adapters and FIR overlap checks.
This directory preserves the frozen prototype and its original validation evidence.
See the [library documentation](../../../../docs/endpoint-as-a-value.md#recovering-a-streamed-error)
for the current API.

Prototype requested by Simon after reviewing the streamed-error restriction in
`e872df5`. The runner takes committed library sources into a disposable checkout
at `e872df5` and appends adapters beside the existing private decoders. No library API or
resource implementation in the working tree is changed by the runner.

## The API being reviewed

```kotlin
val bearer = Security.bearer()
val validate = Endpoint.secured(bearer).errors(Status.Unauthorized)
    .post { "documents" / int("id") / "validate" }
    .errors(Status.NotFound, case(Status.UnprocessableContent, json.lines<ValidationProblem>()))
    .returns(Status.NoContent)

context(_: Raise<Status.Unauthorized>, _: Raise<Status.NotFound>)
suspend fun validateDocument(http: HttpClient, id: Int): Boolean =
    validate.exchange(http.with(bearer) { "token" }, id) { response ->
        recover({
            response.decode()
            true
        }) { problems: Flow<ValidationProblem> ->
            problems.collect { println(it) }
            false
        }
    }
```

Authentication and NotFound remain required by this function's caller. Its one
local recovery consumes the validation error stream before leaving the exchange.
All three errors can instead be recovered inside the same callback. Nothing is
combined into an `Either` or an application error hierarchy.

The compiled [example](ScopedExample.kt) includes authentication, a real route,
and the reporting callback. Credentials still come from `HttpClient.with`.
Authentication is checked by the existing server adapter before business input.

The response handle in this example is:

```kotlin
ScopedResponse3<Status.Unauthorized, Status.NotFound, Flow<ValidationProblem>, Status.NoContent>
```

Its method has this signature:

```kotlin
context(
    _: Raise<Status.Unauthorized>,
    _: Raise<Status.NotFound>,
    _: Raise<Flow<ValidationProblem>>,
)
suspend fun decode(): Status.NoContent
```

`exchange` itself needs no error contexts: it sends one request and lends the
callback a typed response. Decoding selects the success codec or raises the
corresponding error. The callback runs for error responses too. It may also leave
the response unread, in which case exchange cleanup discards it.

Public and secured adapters cover zero through nine business errors, plus
authentication. Literal paths with no parameters use `exchange(http)`. Explicit
Unit input uses `exchange(http, Unit)`. The internal numbered response classes
count all error slots; the maximum secured shape is `ScopedResponse10`.

## Ownership

```text
HttpClient.exchange owns the response
  callback receives the typed handle
    recover installs a handler
      response.decode raises the lazy error stream
    handler collects that stream
  callback and its children finish
exchange cleans up any remaining body and returns
```

The prototype adds no job, dispatcher hop, resource registry or Flow wrapper.
It uses the existing `HttpClient.exchange`, credential sender, private decoder
and step-up handling. A fully consumed body may release its transport at EOF,
before the callback returns; unread and partial bodies are cleaned up on exit.

Recovering a streamed error **outside** this callback exits its owning exchange
before recovery runs. Returning the stream or the typed handle does not extend
the body lifetime either. Those negative controls fail on late collection through
the existing runtime stream guard. Kotlin does not statically prevent these escapes.

The current value-returning and success-callback clients still refuse streamed
error codecs. This prototype provides a different recovery location; it does not
remove that guard or buffer error bodies implicitly. A caller can explicitly
collect to a list inside the callback and return that ordinary value.

## Tests and reproduction

```sh
# 15 lifetime/behavior tests plus a 40-case arity matrix, on the module's platforms.
python3 -B experiments/night-tide/handlers/scoped/run.py

# Include the real engines and four compiler fixtures in the complete root suite.
python3 -B experiments/night-tide/handlers/scoped/run.py --all

# Retain a named checkout for inspection or a targeted tack invocation.
python3 -B experiments/night-tide/handlers/scoped/run.py \
  --project /tmp/scoped-response-review --prepare-only
```

The project path and log are printed and retained. `--project` must be empty.
`-p jvm`, `-p wasmJs` or `-p macosArm64` can select a platform.

The lifetime tests use a transport probe that increments a held-resource count
when opening the body and decrements it on EOF or cancellation. They assert the
resource remains held while each error record is collected, including genuine
suspension, and is released on full, partial, unread, throwing and cancelled paths.
They also cover a child awaited by the exchange, a collector in a longer-lived
scope, late recovery, escaped streams and handles, streamed authentication errors,
streamed successes, transport failures, and explicit Unit versus omitted input.

The matrix runs scoped decoding beside the existing direct call for every arity,
every error slot, public/secured and input/no-input. The shared engine fixture
reads two error records while the server deliberately withholds EOF; this would
hang if the client buffered the complete error body before exposing it.

Compiler fixtures verify partial recovery, missing stream and authentication
contexts, and intentionally unread responses. On the JVM, coroutine debug stack
recovery can copy exceptions; tests verify the original exception remains in the
cause chain. The initial identity assertions also passed with coroutine debug
mode disabled.

Validation on 2026-12-30: the full `./kotlin test` suite passed in the disposable
checkout, covering the configured JVM, JS, Wasm and macOS targets. The core JVM
suite passed 479 tests (424 existing plus 15 scoped-response tests and 40 scoped
arity cases). All four compiler fixtures passed. The shared streaming-error test
passed over Netty and the in-memory engine; the whole project suite also exercised
the other engine modules. The 15 lifetime tests passed with JVM coroutine debug
mode disabled as well. This is correctness evidence; no performance claim is made.

## Library integration

Simon approved `endpoint.exchange(http, input) { response -> ... }` and
`response.decode()`. The core generator now owns the response classes and endpoint
and `given` adapters. FIR checks overlap at exchange bindings, generic factory
results and member decode calls, leaving payload generics and unrelated methods
alone. The runtime guards still reject collection after a live response closes.
KSP bound clients remain E3. The runner above continues to use `e872df5` as its
baseline; use the root suites to validate current library changes.
